/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 全方法重定向注解。
 *
 * ```kotlin
 * @AsmMixin("example/Target")
 * @RedirectAllMethods
 * object TrimMixin {
 *     @Redirect(at = At(InjectionPoint.INVOKE, target = "java/lang/String.trim()Ljava/lang/String;"))
 *     fun trim(value: String) = value
 * }
 * ```
 * 保留外围方法体，只替换其中的匹配调用；[ReplaceAllMethods] 则替换整个方法体。
 * 行为测试：`FrameworkReliabilityTest.redirectAllMethodsDoesNotRequireExplicitMethodTarget`。
 *
 * 用于将目标类所有普通方法（跳过 `<init>` / `<clinit>`）中的指定调用统一重定向到 [Redirect] 标注的方法。
 * 在该模式下，[Redirect.method] 不用于筛选目标方法；转换器会把每个 `@Redirect` 处理器应用到目标类的全部普通方法。
 *
 * ## 使用边界
 *
 * - 仅遍历普通方法，不处理构造器和类初始化方法。
 * - [Redirect.require] / [Redirect.allow] / [Redirect.expect] 按整个目标类的总命中数校验。
 * - [Redirect.ordinal] 与 [Redirect.slice] 仍按单个目标方法生效。
 *
 * 与普通 `@Redirect` 的区别：
 *
 * - 普通 `@Redirect` 需要在注解中指定 `method` 参数，仅影响特定方法
 * - `@RedirectAllMethods` 会让 `@Redirect` 应用到目标类的所有普通方法，无需指定 `method`
 *
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class RedirectAllMethods(
    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)
