/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.transformer

/**
 * [AsmProcessor.audit] 的检查结果，每个目标只出现在一个分类中。
 *
 * @property transformed 至少一个 Mixin 实际改写的目标
 * @property unchanged 有 Mixin 匹配但都没有产生改写的目标
 * @property unmatched 当前注册表中没有任何 Mixin 匹配的目标（例如显式传入的名称）
 * @property missing 来源中找不到 classfile 的目标
 * @property failures 读取、匹配或改写失败的目标及原因
 * @author Codex
 * @date 2026-12-09
 */
class AsmAuditReport internal constructor(
    val transformed: List<String>,
    val unchanged: List<String>,
    val unmatched: List<String>,
    val missing: List<String>,
    val failures: Map<String, Throwable>,
) {
    /** 没有缺失、失败和未改写的目标时返回 `true`。 */
    val isClean: Boolean
        get() = unchanged.isEmpty() && missing.isEmpty() && failures.isEmpty()

    override fun toString(): String =
        "AsmAuditReport(transformed=${transformed.size}, unchanged=$unchanged, unmatched=$unmatched, " +
            "missing=$missing, failures=${failures.mapValues { it.value.toString() }})"
}
