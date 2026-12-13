/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.injector.util

import kim.der.relaycn.asm.data.MixinClass
import kim.der.relaycn.asm.data.MixinField
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.SourceInterpreter

/**
 * 统一 handler 接收者的字段契约，兼容 Kotlin object 与等价的 Java 单例。
 *
 * 生成的 GETSTATIC 只能访问公开、静态且描述符等于声明类的 INSTANCE；普通同名业务字段不算单例。
 * 只检查 classfile 字段元数据，不读取值或触发类加载、类初始化。
 *
 * @author Codex
 * @date 2026-12-06
 */
internal object HandlerInstances {
    /**
     * 查找可由生成字节码直接读取的单例字段，不执行 Mixin 初始化。
     *
     * @param type handler 声明类
     * @return 满足 GETSTATIC 契约的字段；普通类返回 null
     * @author Codex
     * @date 2026-12-06
     */
    fun singletonField(type: MixinClass): MixinField? = type.fields.firstOrNull { field ->
        field.name == "INSTANCE" && field.type == type.type &&
            field.modifiers and Opcodes.ACC_STATIC != 0 && field.modifiers and Opcodes.ACC_PUBLIC != 0
    }

    /** 静态源没有 this，静态目标的 this 已在调整局部变量时替换，零号槽可能是普通参数。 */
    fun needsSelfRemap(source: MethodNode, target: MethodNode, type: MixinClass): Boolean =
        source.access and Opcodes.ACC_STATIC == 0 && target.access and Opcodes.ACC_STATIC == 0 &&
            singletonField(type) != null

    /** 成员重映射后，只有仍调用单例自身方法的 this 需要改为 INSTANCE。 */
    fun remapSelfCalls(method: MethodNode, owner: String) {
        // 返回值适配可能使原方法的 maxStack 失效，应基于改写后的指令分析。
        val frames = Analyzer(SourceInterpreter()).analyzeAndComputeMaxs(owner, method)
        for ((index, insn) in method.instructions.toArray().withIndex()) {
            if (insn !is MethodInsnNode || insn.owner != owner ||
                insn.opcode == Opcodes.INVOKESTATIC || insn.name == "<init>"
            ) continue

            val frame = frames[index] ?: continue
            // Frame 的操作数栈按值计数，long 和 double 各占一个元素。
            val receiverIndex = frame.stackSize - Type.getArgumentCount(insn.desc) - 1
            val source = frame.getStack(receiverIndex).insns.singleOrNull() as? VarInsnNode ?: continue
            if (source.opcode == Opcodes.ALOAD && source.`var` == 0) {
                method.instructions[source] = FieldInsnNode(Opcodes.GETSTATIC, owner, "INSTANCE", "L$owner;")
            }
        }
    }
}
