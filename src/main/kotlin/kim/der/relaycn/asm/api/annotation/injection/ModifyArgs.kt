/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 修改调用参数组注解。
 *
 * ```kotlin
 * @ModifyArgs(method = "run()Ljava/lang/String;",
 *     at = At(InjectionPoint.INVOKE, target = "join(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"))
 * fun change(args: Args) { args.set(0, "changed"); args.set(1, "both") }
 * ```
 * 位于 [AsmMixin] handler 中；[Args] 包含调用实参，不包含 receiver。与 [Redirect] 不同，原调用仍会执行。
 * 行为测试：`AnnotationUsageDifferencesTest.callAnnotationsHaveDifferentSideEffects`。
 *
 * 用于修改目标方法内某次方法调用、构造器调用或 `invokedynamic` 调用的整组参数（语义参考 Mixin 的 `@ModifyArgs`）。当需要同时改写
 * 同一个调用点的多个参数时，优先使用该注解，而不是叠加多个 [ModifyArg]。
 * 可省略 [method]，框架会按 handler 方法名、[At.target] 匹配的调用点、[Args] handler 签名和后续目标方法参数前缀，
 * 在目标类中推断唯一同名方法；若存在多个兼容重载，需要显式声明 [method]。
 * INVOKE 模式下 [At.target] 可省略，框架会扫描普通方法调用、构造器调用和 `invokedynamic` 调用；
 * 多个兼容候选可用 [ordinal]、[slice] 或命中数约束收窄。
 * 显式 [At.target] 可写 `owner.name(desc)`、`owner/name(desc)` 或 `name(desc)`；省略 owner 时只按方法名与描述符匹配，
 * 缺少方法描述符的显式目标会在转换阶段失败。
 * 可在 [At.args] 中声明唯一的 `ldc=<string>` 或 `string=<string>`，只匹配调用参数直接来自该
 * `LDC String` 的调用点；局部变量、拼接字符串、方法返回值和 receiver 来源不会命中。
 *
 * ASM 方法要求：
 *
 * - 第一个参数必须是 [Args]，用于读取和写回匹配调用点的参数
 * - 构造器调用使用 `<init>` 目标，`Args` 只包含构造器参数，不包含未初始化 receiver
 * - `invokedynamic` 调用没有 receiver，且 [Args] 只包含调用点描述符中的参数
 * - handler 必须返回 `void`
 * - 后续参数可按顺序接收目标方法参数前缀
 * - [At.value] 必须为 [InjectionPoint.INVOKE]；[At.target] 可指定要匹配的方法调用、构造器调用或 `invokedynamic` 调用，也可省略并按兼容调用点推断
 * - `invokedynamic` 目标按 bootstrap owner、动态调用名或 bootstrap 名，以及动态调用点描述符匹配
 * - [require] / [allow] 可约束实际参数组修改数量，目标字节码漂移时会在转换阶段失败
 * - [expect] 用于调试期望参数组修改数量，不一致时只输出警告，不阻断转换
 *
 * @param method 目标方法签名；可省略并按 handler 名称、调用点、handler 签名和实际兼容调用点推断唯一兼容目标
 * @param at 调用点定位；当前仅支持 [InjectionPoint.INVOKE]，可匹配普通方法调用、构造器调用或 `invokedynamic` 调用，
 * [At.target] 为空时按兼容调用点推断；显式目标可写 `owner.name(desc)`、`owner/name(desc)` 或 `name(desc)`，
 * 但必须包含方法描述符，缺失时会在转换阶段失败；可用 [At.args] 中唯一的 `ldc=<string>` 或 `string=<string>` 过滤直接字符串实参调用点
 * @param ordinal 匹配调用点序号；`-1` 表示修改全部匹配调用点，`0` 及以上表示只修改第 N 个匹配调用点
 * @param slice 切片范围；当前 INVOKE 调用点参数组修改支持用 [Slice.from] / [Slice.to] 的
 * [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界缩小查找范围
 * @param require 最小命中数；大于 0 时实际参数组修改数必须不少于该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param allow 最大命中数；大于等于 0 时实际参数组修改数不能超过该值
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class ModifyArgs(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称、调用点、[Args] 首参和后续目标方法参数前缀推断唯一目标方法。
     */
    val method: String = "",

    /**
     * 参数组修改调用点。
     *
     * 当前仅支持 [InjectionPoint.INVOKE]，可匹配普通方法调用、构造器调用或 `invokedynamic` 调用。
     */
    val at: At = At(value = InjectionPoint.INVOKE),

    /**
     * 匹配调用点序号过滤。
     *
     * `-1` 表示修改所有匹配调用点；`0` 及以上表示只修改第 N 个匹配调用点。
     */
    val ordinal: Int = -1,

    /**
     * 调用点查找切片。
     *
     * 候选调用会限制在 [Slice.from] 之后、[Slice.to] 之前，边界本身不参与匹配。
     */
    val slice: Slice = Slice(),

    /**
     * 最小参数组修改数。
     *
     * 大于 0 时实际修改数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 期望参数组修改数。
     *
     * 非默认值且实际修改数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 最大参数组修改数。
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
