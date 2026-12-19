/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.injector.impl

import kim.der.relaycn.asm.api.annotation.Slice
import kim.der.relaycn.asm.data.MixinMethod
import kim.der.relaycn.asm.injector.util.SliceBoundaryResolver
import kim.der.relaycn.asm.utils.transformer.BytecodeUtil
import kim.der.relaycn.asm.utils.transformer.ClassHierarchy
import kim.der.relaycn.asm.utils.transformer.InstructionUtil.needsReturnAdaptation
import kim.der.relaycn.asm.utils.transformer.InstructionUtil.nextRealInstruction
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.MethodNode

/**
 * 同一文本可对应多种 JVM 类型。只在切片中按 handler 兼容的常量计数。
 * [condition] 表示 handler 返回开关，替换值来自原值类型的默认值。
 * [validate] 按实际入参类型和原常量类型校验，返回追加的目标参数数量，返回 null 表示类型不参与匹配。
 * [reportMismatch] 控制仅有不兼容候选时是否保留签名错误，序号越界仍按零命中处理。
 * [build] 接收原值类型、替换后的栈类型和追加参数数量。为空时只探测，不生成或插入指令。
 */
internal fun MethodNode.injectConstants(
    requested: String?,
    ordinal: Int,
    slice: Slice,
    context: String,
    handler: MixinMethod,
    hierarchy: ClassHierarchy,
    condition: Boolean = false,
    reportMismatch: Boolean = requested != null,
    validate: (parameter: Type, original: Type) -> Int?,
    build: ((parameter: Type, result: Type, count: Int) -> InsnList)?,
): Int {
    val insns = instructions.toArray()
    val (start, end) = SliceBoundaryResolver.resolveRange(insns, slice, context, SliceBoundaryResolver.GENERAL_BOUNDARIES)
    val first = handler.parameterTypes.firstOrNull()
    val nullType = first?.takeIf { it.sort == Type.OBJECT || it.sort == Type.ARRAY }
    val inferBoolean = condition && first == Type.BOOLEAN_TYPE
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
        // 同一方法的 null 可能有不同消费点，不能缓存到签名中，也不能在重载探测或计数后再筛选。
        val resultType = if (key == null) {
            constantResultType(insn, type, if (condition) type else handler.returnType, hierarchy) ?: continue
        } else type
        val current = matched++
        if (ordinal >= 0 && current != ordinal) continue
        if (build == null) return 1
        instructions.insert(insn, build(type, resultType, targetParamCount))
        injected++
        if (ordinal >= 0) break
    }
    if (reportMismatch && matched == 0) {
        signatures.values.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
    }
    return injected
}

/** 只有直接返回的 null 能借用方法描述符。宽返回值需要收窄，无关的返回类型排除该候选。 */
internal fun MethodNode.constantResultType(
    insn: AbstractInsnNode,
    original: Type,
    replacement: Type,
    hierarchy: ClassHierarchy,
): Type? {
    if (insn.opcode != Opcodes.ACONST_NULL || nextRealInstruction(insn)?.opcode != Opcodes.ARETURN) return original
    val expected = Type.getReturnType(desc)
    return when {
        !needsReturnAdaptation(replacement, expected, hierarchy) -> replacement
        replacement.internalName == "java/lang/Object" || hierarchy.isAssignableFrom(replacement, expected) -> expected
        else -> null
    }
}
