/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.injector.util

import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.IincInsnNode
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode

/**
 * 计算方法体复制时的参数槽映射，以及注入临时变量时的可用槽起点。
 *
 * @author Codex
 * @date 2026-12-06
 */
internal object LocalSlots {
    /** 复制方法体时只映射共有的参数前缀。两端都是实例方法时 this 保持在槽 0。 */
    fun parameterMap(
        source: MethodNode,
        target: MethodNode,
        sourceTypes: Array<Type>,
        targetTypes: Array<Type>,
    ): Map<Int, Int> {
        val slots = mutableMapOf<Int, Int>()
        if (source.access and Opcodes.ACC_STATIC == 0 && target.access and Opcodes.ACC_STATIC == 0) slots[0] = 0
        forEachArgument(source, target, sourceTypes, targetTypes) { _, from, to -> slots[from] = to }
        return slots
    }

    /** 参数序号只递增一次，两侧的 JVM 槽位按各自的描述符递增。 */
    inline fun forEachArgument(
        source: MethodNode,
        target: MethodNode,
        sourceTypes: Array<Type>,
        targetTypes: Array<Type>,
        action: (index: Int, from: Int, to: Int) -> Unit,
    ) {
        var from = if (source.access and Opcodes.ACC_STATIC == 0) 1 else 0
        var to = if (target.access and Opcodes.ACC_STATIC == 0) 1 else 0
        for (i in 0 until minOf(sourceTypes.size, targetTypes.size)) {
            action(i, from, to)
            from += sourceTypes[i].size
            to += targetTypes[i].size
        }
    }

    /**
     * 单次扫描参数、调试表及实际变量指令，不修改方法。
     *
     * @param target 已包含前置改写的目标方法
     * @return 首个未占用槽位；long/double 按两个槽计算
     * @author Codex
     * @date 2026-12-06
     */
    fun nextFree(target: MethodNode): Int {
        val parameterEnd = Type.getArgumentTypes(target.desc).sumOf { it.size } +
            if (target.access and Opcodes.ACC_STATIC == 0) 1 else 0
        var end = maxOf(target.maxLocals, parameterEnd)
        for (local in target.localVariables.orEmpty()) {
            end = maxOf(end, local.index + Type.getType(local.desc).size)
        }
        return nextFree(target.instructions, end)
    }

    /** 变量指令读写的槽位数，包含 IINC 的单槽读写。 */
    fun width(opcode: Int): Int = when (opcode) {
        Opcodes.LLOAD, Opcodes.LSTORE, Opcodes.DLOAD, Opcodes.DSTORE -> 2
        else -> 1
    }

    /** 在已有槽位之后继续计入尚未插入的指令，例如内联 handler 自己的临时变量。 */
    fun nextFree(instructions: InsnList, start: Int): Int {
        var end = start
        for (instruction in instructions) {
            when (instruction) {
                is VarInsnNode -> end = maxOf(end, instruction.`var` + width(instruction.opcode))
                is IincInsnNode -> end = maxOf(end, instruction.`var` + 1)
            }
        }
        return end
    }
}
