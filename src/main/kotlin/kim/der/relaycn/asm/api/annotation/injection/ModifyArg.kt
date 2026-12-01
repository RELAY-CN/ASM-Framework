/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 修改参数注解。
 *
 * ```kotlin
 * @ModifyArg(method = "run()Ljava/lang/String;", index = 0,
 *     at = At(InjectionPoint.INVOKE, target = "join(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"))
 * fun change(value: String) = "changed"
 * ```
 * 位于 [AsmMixin] handler 中；这里只改 `join` 第一个实参，第二个实参及 receiver 保持原值。
 * 同时改多个实参用 [ModifyArgs]，只换接收对象用 [ModifyReceiver]。
 * 行为测试：`AnnotationUsageDifferencesTest.callAnnotationsHaveDifferentSideEffects`。
 *
 * 用于修改目标方法参数，或目标方法内某次方法调用/构造器调用的参数值（语义参考 Mixin 的 `@ModifyArg`）。
 * 默认在目标方法入口直接写回参数槽位；当 [at] 指向 [InjectionPoint.INVOKE] 时，会改写匹配调用点的指定参数。
 * 入口参数模式下可省略 [method]，框架会按 handler 方法名、[index]、首个参数类型、返回类型和后续目标方法参数前缀，
 * 在目标类中推断唯一同名方法；[index] 为负数时会在入口参数中推断唯一兼容参数。若存在多个兼容重载或多个兼容参数，
 * 需要显式声明 [method] 或 [index]。
 * INVOKE 模式下 [index] 为负数时会在调用参数中推断唯一兼容参数；[At.target] 可省略，框架会按
 * [index] 指向或推断出的调用参数类型、handler 首参、返回类型和后续目标方法参数前缀筛选兼容调用点；
 * 不兼容候选不会计入 [ordinal] 或实际命中数。
 * 显式 [At.target] 可写 `owner.name(desc)`、`owner/name(desc)` 或 `name(desc)`；省略 owner 时只按方法名与描述符匹配，
 * 缺少方法描述符的显式目标会在转换阶段失败。
 * INVOKE 模式可在 [At.args] 中声明唯一的 `ldc=<string>` 或 `string=<string>`，只匹配调用参数直接来自该
 * `LDC String` 的调用点；局部变量、拼接字符串、方法返回值和 receiver 来源不会命中。
 *
 * ASM 方法要求：
 *
 * - 接收原始参数值并返回同类型的新值
 * - 第一个参数必须是被修改的原参数；后续参数可按顺序接收目标方法参数前缀
 * - 被修改参数或目标方法参数为对象/数组类型时，对应 handler 参数可声明为原值类型的父类、接口、`Any` 或 `Object`；返回类型对基础类型仍需精确匹配，对象/数组类型可返回可赋值给原参数类型的子类型，也可用 `Any` / `Object` 作为泛型引用返回类型
 * - 后续目标方法参数可用原值类型的父类、接口、`Any` 或 `Object` 接收
 * - INVOKE 模式只把 [index] 选中或推断出的调用参数作为第一个参数，不会自动传入目标调用的其他参数；构造器调用不暴露未初始化 receiver
 * - [require] / [allow] 可约束实际参数修改数量，目标字节码漂移时会在转换阶段失败
 * - [expect] 用于调试期望参数修改数量，不一致时只输出警告，不阻断转换
 *
 * @param method 目标方法签名；可省略并按 handler 名称、参数类型和实际兼容调用点推断唯一兼容目标
 * @param index 要修改的参数索引（从 0 开始）；入口模式下为目标方法参数索引，负数表示按 handler 首参和返回类型推断唯一兼容参数；
 * INVOKE 模式下为目标调用参数索引，负数同样表示按调用参数兼容性推断唯一参数
 * @param at 注入位置；默认 HEAD 改写入口参数，`INVOKE` 时用 [At.target] 匹配目标方法调用、构造器调用或
 * `invokedynamic` 调用，为空则按 handler 签名推断兼容调用点；显式目标可写 `owner.name(desc)`、`owner/name(desc)` 或
 * `name(desc)`，但必须包含方法描述符，缺失时会在转换阶段失败；`invokedynamic` 目标按 bootstrap owner、动态调用名或 bootstrap 名，
 * 以及动态调用点描述符匹配；可用 [At.args] 中唯一的 `ldc=<string>` 或 `string=<string>` 过滤直接字符串实参调用点
 * @param ordinal 匹配调用点序号；`-1` 表示修改全部匹配调用点，当前仅在 INVOKE 模式下生效
 * @param slice 切片范围；当前 INVOKE 调用点参数修改支持用 [Slice.from] / [Slice.to] 的
 * [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界缩小查找范围
 * @param require 最小命中数；大于 0 时实际参数修改数必须不少于该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param allow 最大命中数；大于等于 0 时实际参数修改数不能超过该值
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class ModifyArg(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称、参数索引、handler 签名和实际兼容调用点推断唯一目标方法。
     */
    val method: String = "",

    /**
     * 要修改的参数索引。
     *
     * 入口模式下表示目标方法参数索引；INVOKE 模式下表示目标调用参数索引；负数表示按兼容性推断唯一参数。
     */
    val index: Int = -1,

    /**
     * 参数修改位置。
     *
     * 默认 HEAD 修改目标方法入口参数；[InjectionPoint.INVOKE] 修改匹配方法、构造器或 `invokedynamic` 调用参数。
     */
    val at: At = At(),

    /**
     * 匹配调用点序号过滤。
     *
     * 仅在 INVOKE 模式下生效；`-1` 表示修改所有匹配点，`0` 及以上表示只修改第 N 个匹配点。
     */
    val ordinal: Int = -1,

    /**
     * 调用点查找切片。
     *
     * 仅在 INVOKE 模式下生效，候选调用会限制在 [Slice.from] 之后、[Slice.to] 之前。
     */
    val slice: Slice = Slice(),

    /**
     * 最小参数修改数。
     *
     * 大于 0 时实际修改数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 期望参数修改数。
     *
     * 非默认值且实际修改数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 最大参数修改数。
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
