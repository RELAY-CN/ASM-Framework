/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

/**
 * ASM 扫描失败条目。
 *
 * @param className 失败的类名、包名或 JAR 路径，取决于失败发生的位置
 * @param reason 失败原因摘要，优先使用异常消息，缺失时使用异常类名
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
data class AsmScanFailure(
    /**
     * 失败的类名、包名或 JAR 路径。
     *
     * 具体取值取决于失败发生在 classfile 解析、包资源枚举还是 JAR 扫描阶段。
     */
    val className: String,

    /**
     * 失败原因摘要。
     *
     * 优先使用异常消息；异常没有消息时使用异常类名。
     */
    val reason: String,
)
