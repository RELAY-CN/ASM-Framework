/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 移除字段注解。
 *
 * ```kotlin
 * @RemoveField("legacy")
 * fun removeLegacy() = Unit
 * ```
 * 位于 [AsmMixin] 类内。与 [AsmDelete] 的最终阶段删除不同，本注解在处理该字段或方法声明时执行，
 * 不提供 AsmDelete 的统一冲突预检。只删除声明，不修复剩余引用，仅适用于初次定义前或离线转换。
 * 推断时仅小写首字母，例如 `removeURL` 得到 `uRL`，不同于 [Accessor] 保留 acronym 的规则；可显式指定名称。
 * 行为测试：`FrameworkReliabilityTest.removeFieldInfersTargetFieldFromAccessorStyleMethodNames`、
 * `AnnotationUsageDifferencesTest.removeFieldAndAccessorInferAcronymsDifferently`。
 *
 * 用于在 ASM 类中标记需要从目标类移除的字段。该注解可标在函数上作为声明式删除入口，
 * 也可标在字段上直接使用字段名作为目标名称。
 *
 * ## 使用边界
 *
 * - 当 [field] 为空且注解标在字段上时，使用 ASM 字段名作为目标字段名。
 * - 当 [field] 为空且注解标在函数上时，会从 `removeXxx`、`getXxx`、`setXxx`、`isXxx` 方法名推断目标字段名。
 * - 目标字段不存在时转换会失败，避免静默遗漏预期的字节码修改。
 * - 同一 Mixin 的 [FieldValue] 绑定引用待删字段时预检失败，避免 RETURN/TAIL 注入后留下悬空读取。
 *
 * @param field 目标字段名；为空时按被标注成员名称推断
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FIELD, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class RemoveField(
    /**
     * 目标字段名。
     *
     * 为空时按被标注字段名或访问器风格函数名推断。
     */
    val field: String = "",

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)
