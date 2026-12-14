/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.injector.util

import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.LocalVariableAnnotationNode
import org.objectweb.asm.tree.MethodNode

/**
 * 接管 MixinClass.copyMethodNode 返回的独立副本。指令、异常表及作用域共用副本中的标签，
 * 保留 ASM 已复制的类型注解。调用方继续适配指令中的槽号并重算 maxLocals。
 */
internal fun installMethodBody(source: MethodNode, target: MethodNode) {
    target.instructions = source.instructions
    target.tryCatchBlocks = source.tryCatchBlocks
    target.maxStack = source.maxStack
    target.localVariables = source.localVariables ?: mutableListOf()
    target.visibleLocalVariableAnnotations = source.visibleLocalVariableAnnotations
    target.invisibleLocalVariableAnnotations = source.invisibleLocalVariableAnnotations

    val sourceInstance = source.access and Opcodes.ACC_STATIC == 0
    val targetInstance = target.access and Opcodes.ACC_STATIC == 0
    if (source.desc == target.desc && sourceInstance == targetInstance) {
        // Mixin 的 this 类型不属于目标类的局部变量表。
        if (sourceInstance) target.localVariables.removeAll { it.index == 0 }
        return
    }
    val sourceTypes = Type.getArgumentTypes(source.desc)
    val targetTypes = Type.getArgumentTypes(target.desc)
    val slots = LocalSlots.parameterMap(source, target, sourceTypes, targetTypes)
    val sourceEnd = sourceTypes.sumOf { it.size } + if (sourceInstance) 1 else 0
    val targetEnd = targetTypes.sumOf { it.size } + if (targetInstance) 1 else 0

    fun mapped(index: Int): Int? =
        if (index < sourceEnd) slots[index] else index + targetEnd - sourceEnd

    target.localVariables.removeAll { local ->
        val slot = mapped(local.index)
        if (slot == null || (sourceInstance && local.index == 0)) return@removeAll true
        local.index = slot
        false
    }
    fun remapRanges(annotation: LocalVariableAnnotationNode): Boolean {
        // 一条注解可以覆盖多个不连续的范围，删去缺失的参数时三张表必须同步。
        for (i in annotation.index.indices.reversed()) {
            val slot = mapped(annotation.index[i])
            if (slot == null) {
                annotation.index.removeAt(i)
                annotation.start.removeAt(i)
                annotation.end.removeAt(i)
            } else {
                annotation.index[i] = slot
            }
        }
        return annotation.index.isEmpty()
    }
    target.visibleLocalVariableAnnotations?.removeAll(::remapRanges)
    target.invisibleLocalVariableAnnotations?.removeAll(::remapRanges)
}
