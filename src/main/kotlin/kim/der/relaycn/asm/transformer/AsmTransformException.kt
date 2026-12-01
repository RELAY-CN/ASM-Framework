/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.transformer

/**
 * ASM 转换失败。
 *
 * 该异常会在某个 ASM 应用失败时立即抛出，用于保留目标类、失败 ASM 类和原始异常。
 * 抛出该异常后，本次转换不会继续写出部分改写后的字节码。
 *
 * @param className 正在转换的目标类 internal name
 * @param asmClassName 失败的 ASM 类名
 * @param cause 原始失败原因
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
class AsmTransformException(
    /**
     * 正在转换的目标类 internal name。
     */
    val className: String,

    /**
     * 失败的 ASM 类名。
     */
    val asmClassName: String,
    cause: Throwable,
) : RuntimeException("Failed to apply asm $asmClassName to $className", cause)
