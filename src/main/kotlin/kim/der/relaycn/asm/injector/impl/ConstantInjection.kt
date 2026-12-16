/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.injector.impl

import kim.der.relaycn.asm.api.annotation.Slice
import kim.der.relaycn.asm.injector.util.SliceBoundaryResolver
import kim.der.relaycn.asm.utils.transformer.BytecodeUtil
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.MethodNode

/**
 * 同一文本可对应多种 JVM 类型。只在切片中按 handler 兼容的常量计数。
 * [validate] 按实际入参类型和原常量类型校验，返回追加的目标参数数量，返回 null 表示类型不参与匹配。
 * [reportMismatch] 控制仅有不兼容候选时是否保留签名错误，序号越界仍按零命中处理。
 * [build] 为空时只探测是否命中，找到第一个符合序号的常量就返回，不生成或插入指令。
 */
internal fun MethodNode.injectConstants(
    requested: String?,
    ordinal: Int,
    slice: Slice,
    context: String,
    nullType: Type? = null,
    inferBoolean: Boolean = false,
    reportMismatch: Boolean = requested != null,
    validate: (parameter: Type, original: Type) -> Int?,
    build: ((Type, Int) -> InsnList)?,
): Int {
    val insns = instructions.toArray()
    val (start, end) = SliceBoundaryResolver.resolveRange(insns, slice, context, SliceBoundaryResolver.GENERAL_BOUNDARIES)
    var matched = 0
    var injected = 0
    // null 单独缓存，避免与相同描述符的动态常量共享校验结果。保留首次出现的顺序供错误诊断。
    val signatures = linkedMapOf<Type?, Result<Int?>>()
    for (index in start until end) {
        val insn = insns[index]
        val raw = BytecodeUtil.matchedConstantType(insn, requested, inferBoolean) ?: continue
        val key = if (insn.opcode == Opcodes.ACONST_NULL) null else raw
        val type = key ?: nullType ?: raw
        val signature = signatures.getOrPut(key) {
            try {
                Result.success(validate(type, raw))
            } catch (error: IllegalArgumentException) {
                Result.failure(error)
            } catch (error: RedirectSignatureException) {
                Result.failure(error)
            }
        }
        val targetParamCount = signature.getOrNull() ?: continue
        val current = matched++
        if (ordinal >= 0 && current != ordinal) continue
        if (build == null) return 1
        instructions.insert(insn, build(type, targetParamCount))
        injected++
        if (ordinal >= 0) break
    }
    if (reportMismatch && matched == 0) {
        signatures.values.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
    }
    return injected
}
