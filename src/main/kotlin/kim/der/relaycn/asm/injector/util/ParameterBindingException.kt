/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector.util

/**
 * 目标候选的签名或当前槽位无法满足 handler 绑定；自动推断可继续尝试其他重载。
 *
 * 与目标候选无关的注解配置错误不使用此类型，避免被推断过程吞掉。
 *
 * @param message 不兼容的具体原因
 * @param cause 数据流分析的原始失败，签名不兼容时为 null
 * @author Codex
 * @date 2026-12-04
 */
internal class ParameterBindingException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)
