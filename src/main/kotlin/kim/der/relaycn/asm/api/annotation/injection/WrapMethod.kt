/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 包裹目标方法注解。
 *
 * ```kotlin
 * @WrapMethod(method = "run()Ljava/lang/String;")
 * fun wrap(original: Operation<String>) = "skipped"
 * ```
 * 位于 [AsmMixin] handler 中；没有调用 `original.call()`，整个原方法及其副作用都会跳过。
 * 与 [WrapOperation] 不同，这里的 Operation 已绑定目标 this，调用时不传 receiver。
 * 行为测试：`AnnotationUsageDifferencesTest.callAnnotationsHaveDifferentSideEffects`，
 * 原方法重复调用的行为见 `FrameworkReliabilityTest.wrapMethodOperationCallReusesBoundReceiverAndDoesNotReenterWrapper`。
 *
 * 用于把整个目标方法体替换为 handler 调用（语义参考 Mixin Extras 的 `@WrapMethod`）。
 * handler 会接收目标方法参数与 [Operation]，可选择调用原方法、跳过原方法或多次调用原方法。
 * 转换时，原方法体会被迁移到 private synthetic 方法，原方法名与原描述符会保留给新的 wrapper。
 * wrapper 会保留原目标方法的 `static`、`final`、`synchronized`、`strictfp` 与 `varargs` 等 JVM 方法契约；
 * 迁移后的原方法仅作为 [Operation] 调用目标，不额外暴露公共 API。
 *
 * ASM 方法要求：
 *
 * - handler 参数先按目标方法声明顺序接收原方法参数
 * - 对象/数组类型的目标方法参数可用其父类、接口、`Any` 或 `Object` 接收，基础类型仍需精确匹配
 * - 下一参数必须是 [Operation]，用于执行被包裹的原目标方法
 * - 实例目标方法不会把 `this` 作为 handler 参数；[Operation] 已绑定当前 receiver，[Operation.call] 只传目标方法参数
 * - handler 返回类型必须兼容目标方法返回类型；目标方法为 `void` 时 handler 必须返回 `Unit` / `void`
 * - [method] 为空时先按 handler 名称与精确描述符推断目标方法；若 handler 使用父类型参数或泛型引用返回导致精确描述符不一致，
 *   会继续按参数/返回兼容规则匹配唯一同名目标方法，多个兼容重载需要显式指定 [method]
 * - 不支持构造器 `<init>`、类初始化器 `<clinit>`、`abstract` 方法或 `native` 方法
 * - 带 [Group] 的显式 [method] 候选在当前版本缺失时按 0 命中累计；未分组处理器仍会直接失败
 * - [require] / [allow] 可约束实际整方法包裹数量，目标方法漂移时会在转换阶段失败
 * - [expect] 用于调试期望整方法包裹数量，不一致时只输出警告，不阻断转换
 *
 * @param method 目标方法签名
 * @param require 最小命中数；大于 0 时实际整方法包裹数必须不少于该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param allow 最大命中数；大于等于 0 时实际整方法包裹数不能超过该值
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class WrapMethod(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称与目标方法签名兼容性推断唯一目标方法。
     */
    val method: String = "",

    /**
     * 最小整方法包裹数。
     *
     * 大于 0 时实际包裹数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 期望整方法包裹数。
     *
     * 非默认值且实际包裹数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 最大整方法包裹数。
     *
     * 大于等于 0 时实际包裹数不能超过该值。
     */
    val allow: Int = -1,

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)
