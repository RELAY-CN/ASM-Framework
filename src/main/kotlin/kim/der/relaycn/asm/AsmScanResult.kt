/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.AsmMixin

/**
 * ASM 扫描结果。
 *
 * 该结果用于替代静默扫描：调用方可以据此区分已注册、已扫描但不是 ASM、以及 classfile 解析失败的类。
 * 结果对象是不可变快照，多个扫描来源的结果可通过 [merge] 合并。
 *
 * @param registeredClasses 成功注册到 [AsmRegistry] 的类名，使用 Java binary name
 * @param skippedClasses classfile 解析成功但未标注 [AsmMixin] 的类名
 * @param failures 扫描或 classfile 解析失败的条目
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
data class AsmScanResult(
    /**
     * 成功注册到 [AsmRegistry] 的类名。
     *
     * 类名使用 Java binary name，例如 `com.example.MyMixin`。
     */
    val registeredClasses: List<String> = emptyList(),

    /**
     * classfile 解析成功但未标注 [AsmMixin] 的类名。
     *
     * 调用方可用该列表诊断扫描范围是否过宽。
     */
    val skippedClasses: List<String> = emptyList(),

    /**
     * 扫描或 classfile 解析失败的条目。
     *
     * 失败不会中断整批扫描，而是收集到该列表中交给调用方处理。
     */
    val failures: List<AsmScanFailure> = emptyList(),
) {
    /**
     * 合并另一个扫描结果。
     *
     * 合并操作只拼接三个结果列表，不去重，也不改变原有顺序，便于调用方保留扫描来源的先后关系。
     *
     * @param other 另一个扫描结果
     * @return 合并后的新结果
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun merge(other: AsmScanResult): AsmScanResult =
        AsmScanResult(
            registeredClasses = registeredClasses + other.registeredClasses,
            skippedClasses = skippedClasses + other.skippedClasses,
            failures = failures + other.failures,
        )
}
