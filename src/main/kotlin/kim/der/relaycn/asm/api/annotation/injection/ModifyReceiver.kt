/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 修改调用 receiver 注解。
 *
 * ```kotlin
 * @ModifyReceiver(method = "run()Ljava/lang/String;",
 *     at = At(InjectionPoint.INVOKE, target = "join(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"))
 * fun change(receiver: Receiver): Receiver = replacement
 * ```
 * 上例中 `Receiver` 为目标调用的接收类型，`replacement` 为 Mixin 持有的同类型对象。
 * 与 [ModifyArg] / [ModifyArgs] 改实参不同，原实参不变，操作在新对象上执行。
 * 行为测试：`AnnotationUsageDifferencesTest.callAnnotationsHaveDifferentSideEffects`。
 *
 * 用于修改目标方法内某次实例方法调用、实例字段读取或实例字段写入的 receiver（语义参考 Mixin Extras 的 `@ModifyReceiver`）。
 * handler 接收原 receiver 并返回新的 receiver；原调用参数或字段写入值会保持原顺序继续传给目标操作。
 * 可省略 [method]，框架会按 handler 方法名、receiver 操作点、handler 签名和后续目标方法参数前缀，
 * 在目标类中推断唯一同名方法；[At.target] 为空时会使用实际可兼容的 receiver 候选参与推断，
 * 若存在多个兼容重载，需要显式声明 [method]。
 *
 * ASM 方法要求：
 *
 * - 第一个参数必须接收原 receiver；对象或数组 receiver 可用原 receiver 类型的父类、接口、`Any` 或 `Object` 接收
 * - 返回类型对基础类型仍需精确匹配；对象或数组类型可返回可赋值给原 receiver 类型的子类型，`Any` / `Object` 也可作为泛型引用返回类型
 * - 后续参数可按顺序接收目标方法参数前缀
 * - [At.value] 为 [InjectionPoint.INVOKE] 时，可通过 [At.target] 指定要匹配的实例方法调用；省略时按 handler 首参与返回类型筛选兼容 receiver；
 *   静态调用、构造器调用和 handler 不兼容的实例调用不计入 [ordinal] 或命中数
 *   可在 [At.args] 中声明唯一的 `ldc=<string>` 或 `string=<string>` 直接字符串实参过滤；
 *   该过滤只检查调用参数来源，不匹配 receiver，过滤后再计算 [ordinal] 与命中数
 * - [At.value] 为 [InjectionPoint.FIELD] 时可省略 [At.target]，按 handler 首参与返回类型筛选兼容的实例字段读取 receiver；
 *   静态字段和 handler 不兼容的字段读取不计入 [ordinal] 或命中数；携带 [At.args] 会在转换阶段失败
 * - [At.value] 为 [InjectionPoint.FIELD_ASSIGN] 时可省略 [At.target]，按 handler 首参与返回类型筛选兼容的实例字段写入 receiver；
 *   静态字段和 handler 不兼容的字段写入不计入 [ordinal] 或命中数；携带 [At.args] 会在转换阶段失败
 * - 显式 [InjectionPoint.FIELD] / [InjectionPoint.FIELD_ASSIGN] target 可写 `owner.field:desc`、`field:desc` 或 `field`，
 *   字段名必填；只有省略整个 [At.target] 才进入兼容候选推断
 * - [InjectionPoint.INVOKE]、[InjectionPoint.FIELD] 与 [InjectionPoint.FIELD_ASSIGN] 模式可使用 [slice]
 *   把候选 receiver 改写限制在一段 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界之间，边界本身不参与匹配
 * - [At.value] 为 [InjectionPoint.FIELD] 时匹配实例字段读取，为 [InjectionPoint.FIELD_ASSIGN] 时匹配实例字段写入
 * - [require] / [allow] 可约束实际 receiver 修改数量，目标字节码漂移时会在转换阶段失败
 * - [expect] 用于调试期望 receiver 修改数量，不一致时只输出警告，不阻断转换
 *
 * @param method 目标方法签名；可省略并按 handler 名称、receiver 操作点、handler 签名和实际兼容候选推断唯一兼容目标
 * @param at 调用点定位；当前支持 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD] 与 [InjectionPoint.FIELD_ASSIGN]
 * @param ordinal 匹配点序号；`-1` 表示修改全部匹配点，`0` 及以上表示只修改第 N 个匹配点
 * @param slice 切片范围；当前 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD] 与 [InjectionPoint.FIELD_ASSIGN]
 * receiver 改写支持用 [Slice.from] / [Slice.to] 的 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT]
 * 边界缩小查找范围
 * @param require 最小命中数；大于 0 时实际 receiver 修改数必须不少于该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param allow 最大命中数；大于等于 0 时实际 receiver 修改数不能超过该值
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class ModifyReceiver(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称、receiver 操作点和签名兼容性推断唯一目标方法。
     */
    val method: String = "",

    /**
     * receiver 改写位置。
     *
     * 支持实例方法调用、实例字段读取和实例字段写入，不支持静态调用、构造器或静态字段。
     */
    val at: At = At(value = InjectionPoint.INVOKE),

    /**
     * 匹配 receiver 操作点序号过滤。
     *
     * `-1` 表示修改所有匹配点；`0` 及以上表示只修改第 N 个匹配点。
     */
    val ordinal: Int = -1,

    /**
     * receiver 操作点查找切片。
     *
     * 候选操作会限制在 [Slice.from] 之后、[Slice.to] 之前，边界本身不参与匹配。
     */
    val slice: Slice = Slice(),

    /**
     * 最小 receiver 修改数。
     *
     * 大于 0 时实际修改数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 期望 receiver 修改数。
     *
     * 非默认值且实际修改数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 最大 receiver 修改数。
     *
     * 大于等于 0 时实际修改数不能超过该值。
     */
    val allow: Int = -1,

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)
