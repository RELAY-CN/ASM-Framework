/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.injector.util

import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.IincInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode

/**
 * 查找临时槽起点，同时考虑原方法和此前尚未写回 maxLocals 的注入指令。
 *
 * @author Codex
 * @date 2026-12-06
 */
internal object LocalSlots {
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
        for (instruction in target.instructions) {
            when (instruction) {
                is VarInsnNode -> {
                    val width = when (instruction.opcode) {
                        Opcodes.LLOAD, Opcodes.LSTORE, Opcodes.DLOAD, Opcodes.DSTORE -> 2
                        else -> 1
                    }
                    end = maxOf(end, instruction.`var` + width)
                }
                is IincInsnNode -> end = maxOf(end, instruction.`var` + 1)
            }
        }
        return end
    }
}
