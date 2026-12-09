/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.agent

/**
 * [AsmBootstrap.retransformLoaded] 的执行结果。
 *
 * @property retransformed 成功 retransform 的类，按处理顺序排列
 * @property failures 失败的类及原因，包括匹配阶段与 retransform 阶段的失败
 * @author Codex
 * @date 2026-12-09
 */
class RetransformResult internal constructor(
    val retransformed: List<Class<*>>,
    val failures: Map<Class<*>, Throwable>,
)
