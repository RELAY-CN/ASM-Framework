/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 修改返回值注解。
 *
 * ```kotlin
 * @ModifyReturnValue(method = "run()Ljava/lang/String;")
 * fun change(value: String) = "changed"
 * ```
 * 位于 [AsmMixin] handler 中；目标方法副作用仍发生，handler 返回值成为目标返回值。
 * 普通 RETURN [AsmInject] 的 handler 返回值会被丢弃，后者需通过 CallbackInfo 改返回。
 * 行为测试：`AnnotationUsageDifferencesTest.callAnnotationsHaveDifferentSideEffects`。
 *
 * 用于在目标方法返回前修改返回值。
 * 当前实现会在非 void 的 RETURN 指令前注入修改逻辑，可用 [ordinal] 只修改第 N 个返回点。
 *
 * ASM 方法要求：
 *
 * - primitive 返回类型必须与目标方法返回类型一致；对象/数组返回类型可为目标类型的子类型，也可用 `Any` / `Object` 作为泛型引用返回类型
 * - 参数可选：可不声明参数直接返回新值，也可以接收原始返回值并追加目标方法的部分参数
 * - 原返回值或目标方法参数为对象/数组类型时，对应 handler 参数可声明为原值类型的父类、接口、`Any` 或 `Object`
 * - [slice] 可把候选返回点限制在 [Slice.from] / [Slice.to] 的 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界之间，
 *   边界本身不参与匹配，且 [ordinal] 会在切片内重新计数
 * - [method] 为空时会按 handler 名称、返回类型、[ordinal] 对应的真实返回点和参数兼容规则匹配唯一同名目标方法，多个兼容重载需要显式指定 [method]
 * - [require] / [allow] 可约束实际返回值修改数量，目标字节码漂移时会在转换阶段失败
 * - [expect] 用于调试期望返回值修改数量，不一致时只输出警告，不阻断转换
 *
 * @param method 目标方法签名；为空时按 handler 名称、签名兼容性与 [ordinal] 对应的真实返回点推断唯一目标方法
 * @param at 预留参数，当前实现未使用
 * @param ordinal 返回点序号；`-1` 表示修改全部非 void 返回点，`0` 及以上表示只修改第 N 个返回点
 * @param require 最小命中数；大于 0 时实际返回值修改数必须不少于该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param allow 最大命中数；大于等于 0 时实际返回值修改数不能超过该值
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @param slice 切片范围；当前返回值修改支持用 [Slice.from] / [Slice.to] 的
 * [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界缩小查找范围；
 * 位于参数列表末尾以减少对既有位置参数调用的影响
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class ModifyReturnValue(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称、返回类型和真实返回点兼容性推断唯一目标方法。
     */
    val method: String = "",

    /**
     * 预留定位参数。
     *
     * 当前实现始终修改目标方法非 void 返回点，不使用该字段改变定位方式。
     */
    val at: At = At(),

    /**
     * 返回点序号过滤。
     *
     * `-1` 表示修改所有非 void 返回点；`0` 及以上表示只修改第 N 个返回点。
     */
    val ordinal: Int = -1,

    /**
     * 最小返回值修改数。
     *
     * 大于 0 时实际修改数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 期望返回值修改数。
     *
     * 非默认值且实际修改数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 最大返回值修改数。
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

    /**
     * 返回点查找切片。
     *
     * 位于参数列表末尾以兼容既有位置参数调用；候选返回点会限制在切片边界之间。
     */
    val slice: Slice = Slice(),
)
