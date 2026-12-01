/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 可变字段标记注解。
 *
 * ```kotlin
 * @JvmField @Shadow("actual") @Mutable var alias = 0
 * ```
 * 上例位于 [AsmMixin] 普通 class 内，只移除目标声明的 final，不复制初始值。
 * 与 [Final] 同时标注最终保留 final；接口字段必须保留 JVM 要求的 final。
 * 行为测试：`MemberMappingContractTest.reusedAddedFieldAppliesMutableBeforeWriting`、
 * `AnnotationUsageDifferencesTest.mutableDoesNotInvalidateFieldsOnTargetInterface`、`finalWinsWhenCombinedWithMutable`。
 *
 * 标记字段或 [Accessor] setter 为可变。
 *
 * 用于移除目标类自身字段的 `final` 修饰符。该注解可用于 [AddField]、[Shadow] 字段，也可用于写入 final
 * 字段的 [Accessor] setter；继承字段和接口字段不会被改写修饰符。
 * [AddField] 按其实际目标名处理，包括复用已有同名字段；与 [Final] 同时使用时最终保留 `final`。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FIELD, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Mutable
