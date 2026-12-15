/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector.util

import kim.der.relaycn.asm.utils.transformer.ClassHierarchy
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.IincInsnNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.AnalyzerException
import org.objectweb.asm.tree.analysis.BasicValue
import org.objectweb.asm.tree.analysis.Frame
import org.objectweb.asm.tree.analysis.SourceInterpreter
import org.objectweb.asm.tree.analysis.SourceValue

/**
 * 在实际插入位置验证显式绑定和内联参数读取，防止目标方法复用形参槽后生成无效指令。
 *
 * 标记直接附在生成的 load 节点上，因而 BEFORE/AFTER 和临时槽无需另维护一套锚点。
 * 分析只在存在新绑定时运行；普通参数重新赋值只要类型兼容仍可读取当前值。
 * 所有分析状态仅属于本次调用；与 frame 写入共用 classfile 类型解析规则，不加载目标类。
 *
 * @author Codex
 * @date 2026-12-03
 */
internal object ParameterBindingValidator {
    /** 一个内联 handler 可以复制到多个出口，每份副本都必须保留独立的读取标记。 */
    private interface Read {
        val slot: Int
        val expectedType: Type
        val receiver: Boolean
    }

    /**
     * 绑定来源随指令一起保存，不改变最终 classfile 中的 load 编码。
     *
     * @property receiver 是否还需验证该值来自入口 this
     * @param type 目标方法声明的参数类型或 receiver 类型
     * @param slot 注入点读取的槽位，异常出口可指向保存的入口快照
     * @author Codex
     * @date 2026-12-03
     */
    class Load(type: Type, slot: Int, override val receiver: Boolean = false) :
        VarInsnNode(type.getOpcode(Opcodes.ILOAD), slot), Read {
        override val slot get() = `var`
        /** 槽位必须仍能按此类型读取，不接受已失效的 TOP。 */
        override val expectedType: Type = type

        override fun clone(labels: MutableMap<LabelNode, LabelNode>): AbstractInsnNode =
            Load(expectedType, slot, receiver).cloneAnnotations(this)
    }

    /** IINC 在同一条指令中完成读取和写回，不能只检查显式的 ILOAD。 */
    class Increment(slot: Int, amount: Int) : IincInsnNode(slot, amount), Read {
        override val slot get() = `var`
        override val expectedType: Type get() = Type.INT_TYPE
        override val receiver: Boolean get() = false

        override fun clone(labels: MutableMap<LabelNode, LabelNode>): AbstractInsnNode =
            Increment(slot, incr).cloneAnnotations(this)
    }

    /**
     * 使用当前类的继承信息验证字节码；@This 和实例 @FieldValue 必须保持入口 receiver 的身份。
     *
     * 根据当前指令重算 maxs，兼容前置 Mixin 尚未写回的临时槽和栈增长。
     *
     * @param method 已插入绑定 load 的目标方法
     * @param owner 当前目标类节点，包含已应用的继承关系改写
     * @param hierarchy 本次转换的 classfile 类型解析上下文
     * @throws IllegalStateException 绑定槽不兼容、receiver 已改变或数据流分析失败
     * @author Codex
     * @date 2026-12-03
     */
    fun validate(method: MethodNode, owner: ClassNode, hierarchy: ClassHierarchy) {
        if (method.instructions.none { it is Read }) return
        val verifier = BindingVerifier(hierarchy)
        val frames = try {
            Analyzer(verifier).analyzeAndComputeMaxs(owner.name, method)
        } catch (failure: AnalyzerException) {
            // Analyzer 也会包装读取 classfile 时的运行时异常，不能把依赖错误当成重载不匹配。
            val cause = failure.cause
            if (cause is RuntimeException) throw cause
            throw ParameterBindingException(
                "Invalid parameter slot in ${owner.name}.${method.name}${method.desc}: ${failure.message}",
                failure,
            )
        }
        val receiverOrigin = InsnNode(Opcodes.NOP)
        val sources = if (method.instructions.any { it is Read && it.receiver }) {
            Analyzer(ReceiverInterpreter(receiverOrigin)).analyzeAndComputeMaxs(owner.name, method)
        } else {
            null
        }
        for ((index, load) in method.instructions.withIndex()) {
            if (load !is Read) continue
            // 不可达指令不执行绑定；COMPUTE_FRAMES 会按 ASM 规则重写不可达块。
            val frame = frames[index] ?: continue
            if (!verifier.accepts(frame.getLocal(load.slot), load.expectedType)) {
                throw ParameterBindingException(
                    "Invalid parameter slot ${load.slot} in ${method.name}${method.desc}: " +
                        "expected ${load.expectedType}, found ${frame.getLocal(load.slot)}",
                )
            }
            if (load.receiver && !isOriginalReceiver(sources?.get(index), load.slot, receiverOrigin)) {
                throw ParameterBindingException(
                    "@This/@FieldValue parameter slot no longer holds the original receiver in ${method.name}${method.desc}",
                )
            }
        }
    }

    private fun isOriginalReceiver(
        frame: Frame<SourceValue>?,
        slot: Int,
        origin: AbstractInsnNode,
    ): Boolean = frame?.getLocal(slot)?.insns?.let { it.size == 1 && origin in it } == true

    private class BindingVerifier(hierarchy: ClassHierarchy) : ClassFileVerifier(hierarchy) {
        override fun newValue(type: Type?): BasicValue? {
            val value = super.newValue(type) ?: return null
            return if (value.isReference) ReferenceValue(value.type, setOf(value.type)) else value
        }

        override fun merge(first: BasicValue, second: BasicValue): BasicValue {
            if (first == second) {
                return first
            }
            val merged = super.merge(first, second)
            // ASM 会把不同接口实现合流为 Object；绑定校验仍需逐一检查各分支的类型。
            return if (first is ReferenceValue && second is ReferenceValue && merged.isReference) {
                ReferenceValue(merged.type, first.types + second.types)
            } else {
                merged
            }
        }

        override fun getElementValue(value: BasicValue): BasicValue {
            val element = super.getElementValue(value)
            if (value !is ReferenceValue || !element.isReference) {
                return element
            }
            // AALOAD 后继续保留数组各分支的元素类型，避免第二次丢失接口信息。
            val types = value.types.mapTo(linkedSetOf()) {
                if (it == NULL_TYPE) it else Type.getType(it.descriptor.substring(1))
            }
            return ReferenceValue(element.type, types)
        }

        fun accepts(value: BasicValue, expected: Type): Boolean {
            if (expected.sort != Type.OBJECT && expected.sort != Type.ARRAY) {
                return isSubTypeOf(value, requireNotNull(newValue(expected)))
            }
            return value is ReferenceValue && value.types.all {
                it == NULL_TYPE || acceptsReference(expected, it)
            }
        }

        private fun acceptsReference(expected: Type, actual: Type): Boolean {
            if (expected == actual) {
                return true
            }
            if ((expected.sort != Type.OBJECT && expected.sort != Type.ARRAY) ||
                (actual.sort != Type.OBJECT && actual.sort != Type.ARRAY)
            ) {
                return false
            }
            if (expected.sort == Type.ARRAY) {
                return actual.sort == Type.ARRAY && acceptsReference(
                    Type.getType(expected.descriptor.substring(1)), Type.getType(actual.descriptor.substring(1)),
                )
            }
            return isAssignableFrom(expected, actual)
        }
    }

    /** 将分支类型纳入相等比较，使 Analyzer 在类型集合增长时继续传播，直到合流收敛。 */
    private class ReferenceValue(type: Type, val types: Set<Type>) : BasicValue(type) {
        override fun equals(other: Any?): Boolean =
            other is ReferenceValue && type == other.type && types == other.types

        override fun hashCode(): Int = 31 * type.hashCode() + types.hashCode()
    }

    private class ReceiverInterpreter(private val origin: AbstractInsnNode) : SourceInterpreter(Opcodes.ASM9) {
        override fun newParameterValue(isInstanceMethod: Boolean, local: Int, type: Type): SourceValue {
            // 所有入口参数都要有来源标记；空集合与 this 合流会丢失其他参数路径，误判为原 receiver。
            val source = if (isInstanceMethod && local == 0) origin else InsnNode(Opcodes.NOP)
            return SourceValue(type.size, source)
        }

        // load/store/dup 仅转移引用；保留其来源，才能区分 this 与后来写入槽 0 的其他对象。
        override fun copyOperation(insn: AbstractInsnNode, value: SourceValue): SourceValue = value

        // CHECKCAST 只验证类型，不创建或替换原引用。
        override fun unaryOperation(insn: AbstractInsnNode, value: SourceValue): SourceValue? =
            if (insn.opcode == Opcodes.CHECKCAST) value else super.unaryOperation(insn, value)
    }
}
