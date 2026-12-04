/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector.util

import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.AnalyzerException
import org.objectweb.asm.tree.analysis.BasicValue
import org.objectweb.asm.tree.analysis.Frame
import org.objectweb.asm.tree.analysis.SimpleVerifier
import org.objectweb.asm.tree.analysis.SourceInterpreter
import org.objectweb.asm.tree.analysis.SourceValue

/**
 * 在实际插入位置验证显式绑定，防止合法原方法复用形参槽后生成无效 load。
 *
 * 标记直接附在生成的 load 节点上，因而 BEFORE/AFTER 和临时槽无需另维护一套锚点。
 * 分析只在存在新绑定时运行；普通参数重新赋值只要类型兼容仍可读取当前值。
 * 所有分析状态仅属于本次调用；使用 handler 类加载器解析类型，不初始化目标类。
 *
 * @author Codex
 * @date 2026-12-03
 */
internal object ParameterBindingValidator {
    /**
     * 绑定来源随指令一起保存，不改变最终 classfile 中的 load 编码。
     *
     * @property receiver 是否还需验证该值来自入口 this
     * @param type 目标方法声明的参数类型或 receiver 类型
     * @param slot 注入点读取的槽位，异常出口可指向保存的入口快照
     * @author Codex
     * @date 2026-12-03
     */
    class Load(type: Type, slot: Int, val receiver: Boolean = false) :
        VarInsnNode(type.getOpcode(Opcodes.ILOAD), slot) {
        /** 槽位必须仍能按此类型读取，不接受已失效的 TOP。 */
        val expectedType: Type = type
    }

    /**
     * 使用当前类的继承信息验证字节码；@This 还必须保持入口 receiver 的身份。
     *
     * 根据当前指令重算 maxs，兼容前置 Mixin 尚未写回的临时槽和栈增长。
     *
     * @param method 已插入绑定 load 的目标方法
     * @param owner 当前目标类节点，包含已应用的继承关系改写
     * @param loader handler 所属类加载器，用于解析引用类型
     * @throws IllegalStateException 绑定槽不兼容、receiver 已改变或数据流分析失败
     * @author Codex
     * @date 2026-12-03
     */
    fun validate(method: MethodNode, owner: ClassNode, loader: ClassLoader?) {
        val loads = method.instructions.filterIsInstance<Load>()
        if (loads.isEmpty()) {
            return
        }
        val verifier = BindingVerifier(owner).apply { setClassLoader(loader) }
        val frames = try {
            Analyzer(verifier).analyzeAndComputeMaxs(owner.name, method)
        } catch (failure: AnalyzerException) {
            throw IllegalStateException(
                "Invalid explicit parameter slot in ${owner.name}.${method.name}${method.desc}: ${failure.message}",
                failure,
            )
        }
        val receiverOrigin = InsnNode(Opcodes.NOP)
        val sources = if (loads.any { it.receiver }) {
            Analyzer(ReceiverInterpreter(receiverOrigin)).analyzeAndComputeMaxs(owner.name, method)
        } else {
            null
        }
        for (load in loads) {
            val index = method.instructions.indexOf(load)
            // 不可达指令不执行绑定；COMPUTE_FRAMES 会按 ASM 规则重写不可达块。
            val frame = frames[index] ?: continue
            check(verifier.accepts(frame.getLocal(load.`var`), load.expectedType)) {
                "Invalid explicit parameter slot ${load.`var`} in ${method.name}${method.desc}: " +
                    "expected ${load.expectedType}, found ${frame.getLocal(load.`var`)}"
            }
            if (load.receiver) {
                check(isOriginalReceiver(sources?.get(index), load.`var`, receiverOrigin)) {
                    "@This parameter slot no longer holds the original receiver in ${method.name}${method.desc}"
                }
            }
        }
    }

    private fun isOriginalReceiver(
        frame: Frame<SourceValue>?,
        slot: Int,
        origin: AbstractInsnNode,
    ): Boolean = frame?.getLocal(slot)?.insns?.let { it.size == 1 && origin in it } == true

    private class BindingVerifier(owner: ClassNode) : SimpleVerifier(
        Opcodes.ASM9,
        Type.getObjectType(owner.name),
        owner.superName?.let(Type::getObjectType),
        owner.interfaces.map(Type::getObjectType),
        owner.access and Opcodes.ACC_INTERFACE != 0,
    ) {
        fun accepts(value: BasicValue, expected: Type): Boolean = isSubTypeOf(value, newValue(expected))
    }

    private class ReceiverInterpreter(private val origin: AbstractInsnNode) : SourceInterpreter(Opcodes.ASM9) {
        override fun newParameterValue(isInstanceMethod: Boolean, local: Int, type: Type): SourceValue {
            // 所有入口参数都要有来源标记；空集合与 this 合流会丢失其他参数路径，误判为原 receiver。
            val source = if (isInstanceMethod && local == 0) origin else InsnNode(Opcodes.NOP)
            return SourceValue(type.size, source)
        }

        // load/store/dup 仅转移引用；保留其来源，才能区分 this 与后来写入槽 0 的其他对象。
        override fun copyOperation(insn: AbstractInsnNode, value: SourceValue): SourceValue = value
    }
}
