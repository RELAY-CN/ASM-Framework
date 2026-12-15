/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.injector.impl

import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.injector.util.ClassFileVerifier
import kim.der.relaycn.asm.utils.transformer.ClassHierarchy
import kim.der.relaycn.asm.utils.transformer.InstructionUtil.localVariableAt
import kim.der.relaycn.asm.utils.transformer.InstructionUtil.nextRealInstruction
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.AnalyzerException
import org.objectweb.asm.tree.analysis.BasicInterpreter
import org.objectweb.asm.tree.analysis.SourceInterpreter
import org.objectweb.asm.tree.analysis.SourceValue

/** 同一轮注入共用改写前的帧。仅引用类型需要分析，按原始指令下标查询，避免插入指令后下标漂移。 */
internal class LocalValueTypes(
    private val method: MethodNode,
    private val hierarchy: ClassHierarchy,
    info: AsmInfo,
) {
    private val owner by lazy(LazyThreadSafetyMode.NONE) { analysisOwner(method, hierarchy, info) }

    private val frames by lazy(LazyThreadSafetyMode.NONE) {
        try {
            Analyzer(ClassFileVerifier(hierarchy)).analyzeAndComputeMaxs(owner, method)
        } catch (failure: AnalyzerException) {
            val cause = failure.cause
            if (cause is RuntimeException) throw cause
            throw IllegalArgumentException("Cannot analyze local values in $owner.${method.name}${method.desc}", failure)
        }
    }

    private val uses by lazy(LazyThreadSafetyMode.NONE) { referenceUses() }

    fun isRead(store: VarInsnNode): Boolean = store in uses.readStores

    /** LOAD 取当前槽，STORE 取栈顶。不能借用同槽位另一段生命周期的类型，也不能把调用参数当成 receiver。 */
    fun resolve(index: Int, insn: VarInsnNode, handlerType: Type): Type? {
        if (insn.opcode != Opcodes.ALOAD && insn.opcode != Opcodes.ASTORE) return handlerType
        val frame = frames[index] ?: return null
        val store = insn.opcode == Opcodes.ASTORE
        val value = if (store) frame.getStack(frame.stackSize - 1) else frame.getLocal(insn.`var`)
        val actual = value.type ?: return null
        // 声明类型可比生产值宽，例如 Object 变量接收 String。失效的调试记录不能覆盖帧中的真实类型。
        val anchor = if (store) nextRealInstruction(insn) ?: insn else insn
        val declared = localVariableAt(method, anchor, insn.`var`)?.desc?.let(Type::getType)
        if (declared != null && hierarchy.isAssignableFrom(declared, actual)) return declared
        if (actual != BasicInterpreter.NULL_TYPE) return actual

        // 写入 null 会丢失引用类型。无调试表时优先使用入口参数的声明，避免泛型返回值退化成 Object。
        val entryType = frames[0].getLocal(insn.`var`).type
        if (entryType != null && hierarchy.isAssignableFrom(entryType, actual)) return entryType
        val required = uses.requiredTypes[insn] ?: return handlerType
        // 一个空值可能同时用作 Object 实参和 String 接收者。照顾全部用途，避免依赖指令顺序。
        return required.firstOrNull { type -> required.all { hierarchy.isAssignableFrom(it, type) } }
            ?: throw IllegalArgumentException("Conflicting local types in ${method.name}${method.desc} at $index: $required")
    }

    /** 只在泛型写回或空值缺少声明时追踪来源。分支合流后一次读取可能关联多处写入。 */
    private fun referenceUses(): ReferenceUses {
        val sources = Analyzer(SourceInterpreter()).analyzeAndComputeMaxs(owner, method)
        val readStores = mutableSetOf<AbstractInsnNode>()
        val requiredTypes = mutableMapOf<AbstractInsnNode, MutableSet<Type>>()

        fun expect(value: SourceValue, type: Type) {
            if (type.sort != Type.OBJECT && type.sort != Type.ARRAY) return
            for (load in value.insns) {
                if (load.opcode != Opcodes.ALOAD) continue
                val beforeLoad = sources[method.instructions.indexOf(load)]
                for (store in beforeLoad.getLocal((load as VarInsnNode).`var`).insns) {
                    requiredTypes.getOrPut(store) { mutableSetOf() }.add(type)
                }
            }
        }

        for ((index, insn) in method.instructions.withIndex()) {
            val frame = sources[index] ?: continue
            val top = frame.stackSize - 1
            when {
                insn.opcode == Opcodes.ARETURN -> expect(frame.getStack(top), Type.getReturnType(method.desc))
                insn is MethodInsnNode || insn is InvokeDynamicInsnNode -> {
                    val desc = if (insn is MethodInsnNode) insn.desc else (insn as InvokeDynamicInsnNode).desc
                    val args = Type.getArgumentTypes(desc)
                    // ASM 帧按值计数，long 和 double 各占一个元素。只有实例调用在参数前有接收者。
                    val first = frame.stackSize - args.size
                    for (i in args.indices) expect(frame.getStack(first + i), args[i])
                    if (insn is MethodInsnNode && insn.opcode != Opcodes.INVOKESTATIC) {
                        expect(frame.getStack(first - 1), Type.getObjectType(insn.owner))
                    }
                }
                insn is FieldInsnNode -> when (insn.opcode) {
                    Opcodes.GETFIELD -> expect(frame.getStack(top), Type.getObjectType(insn.owner))
                    Opcodes.PUTFIELD -> {
                        expect(frame.getStack(top - 1), Type.getObjectType(insn.owner))
                        expect(frame.getStack(top), Type.getType(insn.desc))
                    }
                    Opcodes.PUTSTATIC -> expect(frame.getStack(top), Type.getType(insn.desc))
                }
            }
        }

        // @ModifyVariable 在 LOAD 前写回原槽。该值还会被其他 LOAD 使用，需合并同一写入的全部类型约束。
        for ((index, insn) in method.instructions.withIndex()) {
            if (insn.opcode != Opcodes.ALOAD) continue
            val frame = sources[index] ?: continue
            val stores = frame.getLocal((insn as VarInsnNode).`var`).insns
            readStores.addAll(stores)
            for (store in stores) {
                val types = requiredTypes[store] ?: continue
                requiredTypes.getOrPut(insn) { mutableSetOf() }.addAll(types)
            }
        }
        return ReferenceUses(readStores, requiredTypes)
    }

    private class ReferenceUses(
        val readStores: Set<AbstractInsnNode>,
        val requiredTypes: Map<AbstractInsnNode, Set<Type>>,
    )
}

/** 静态方法没有 this 槽，Analyzer 不使用 owner。实例方法必须知道真实的接收者类型。 */
internal fun analysisOwner(method: MethodNode, hierarchy: ClassHierarchy, info: AsmInfo): String {
    val owner = hierarchy.currentClassName ?: info.targetClassName ?: info.targets.singleOrNull()
    if (owner != null) return owner.replace('.', '/')
    require(method.access and Opcodes.ACC_STATIC != 0) { "Cannot determine owner of ${method.name}${method.desc}" }
    return "java/lang/Object"
}
