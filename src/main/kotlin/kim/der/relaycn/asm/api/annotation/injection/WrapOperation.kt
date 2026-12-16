/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 包裹原始操作注解。
 *
 * ```kotlin
 * @WrapOperation(method = "run()Ljava/lang/String;",
 *     at = At(InjectionPoint.INVOKE, target = "join(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"))
 * fun wrap(receiver: Receiver, left: String, right: String, original: Operation<String>): String =
 *     original.call(receiver, left, right)
 * ```
 * 位于 [AsmMixin] 中，`Receiver` 为目标调用类型。这里跳过 `original.call` 只跳过匹配操作，
 * 外围方法继续执行；[WrapMethod] 跳过原方法则连外围副作用一起跳过。
 * 行为测试：`AnnotationUsageDifferencesTest.callAnnotationsHaveDifferentSideEffects`。
 *
 * 用于把目标方法内匹配的方法调用、`invokedynamic` 调用、构造器调用、字段读取、字段写入、数组元素读写、数组长度读取、类型转换、类型判断、局部变量读写、条件跳转、switch selector、常量读取或即将抛出的异常替换为 handler 调用（语义参考
 * Mixin Extras 的 `@WrapOperation`）。handler 会接收原操作的 receiver（实例调用、实例字段读取与
 * 实例字段写入）、原调用参数、动态调用点参数、构造器参数、字段写入值、数组访问参数、类型检查输入值、局部变量读取值、局部变量待写入值、原条件跳转分支结果、switch selector、原常量值或即将抛出的异常与 [Operation]，
 * 可选择调用、跳过或多次调用原始操作。
 *
 * 当前实现支持 [InjectionPoint.INVOKE] 方法调用、`invokedynamic` 调用、构造器调用、[InjectionPoint.NEW] 构造表达式、
 * [InjectionPoint.FIELD] 字段读取、[InjectionPoint.FIELD_ASSIGN] 字段写入、[InjectionPoint.CAST] 类型转换、
 * [InjectionPoint.INSTANCEOF] 类型判断、[InjectionPoint.LOAD] 局部变量读取、[InjectionPoint.STORE] 局部变量写入、
 * [InjectionPoint.JUMP] 条件跳转、[InjectionPoint.SWITCH] switch selector、[InjectionPoint.CONSTANT] 常量读取与
 * [InjectionPoint.ARRAY_LENGTH] 裸数组长度读取、[InjectionPoint.THROW] 抛异常操作；[InjectionPoint.FIELD] 可通过 `args = ["array=get"]`
 * 包裹数组元素读取，通过 `args = ["array=length"]` 包裹数组长度读取；[InjectionPoint.FIELD_ASSIGN] 可通过
 * `args = ["array=set"]` 包裹数组元素写入；[InjectionPoint.ARRAY_LENGTH] 可直接包裹任意 `ARRAYLENGTH`，不要求数组来自字段读取。
 * [InjectionPoint.INVOKE] 省略 [At.target] 时会按 handler 栈参数、[Operation] 位置与返回类型筛选兼容的
 * 普通调用、`invokedynamic` 调用或构造器调用，不兼容候选不计入 [ordinal] 或命中数。
 * [InjectionPoint.INVOKE] 可通过 [At.args] 中唯一的 `ldc=<string>` 或 `string=<string>`
 * 过滤调用参数直接来自该 `LDC String` 的候选，过滤后再计算 [ordinal] 与命中数。
 * [InjectionPoint.FIELD] 省略 [At.target] 时会按 handler 字段 owner 参数、[Operation] 位置与返回类型筛选兼容的
 * 字段读取，不兼容候选不计入 [ordinal] 或命中数。
 * [InjectionPoint.FIELD_ASSIGN] 省略 [At.target] 时会按 handler 字段 owner 参数、待写入值、[Operation] 位置与
 * `Unit` 返回类型筛选兼容的字段写入，不兼容候选不计入 [ordinal] 或命中数。
 * 显式 [InjectionPoint.FIELD] / [InjectionPoint.FIELD_ASSIGN] target 可写 `owner.field:desc`、`field:desc` 或 `field`，
 * 字段名必填；只有省略整个 [At.target] 才进入兼容候选推断。
 * 构造器调用可通过 [InjectionPoint.INVOKE] 与 `<init>` 目标指定，也可通过 [InjectionPoint.NEW]
 * 与类型目标指定，当前支持常见 `NEW/DUP/args/<init>` 形态。
 * 类型转换通过 [InjectionPoint.CAST] 与类型 internal name 或 binary name 指定；省略 [At.target] 时会按
 * handler 返回类型筛选兼容的 `CHECKCAST`，不兼容目标不计入 [ordinal] 或命中数。
 * 类型判断通过 [InjectionPoint.INSTANCEOF] 与类型 internal name 或 binary name 指定；省略 [At.target] 时会匹配
 * 切片内全部 `INSTANCEOF` 判断。
 * 局部变量读取通过 [InjectionPoint.LOAD] 指定，不使用 [At.target]；可通过 [At.args] 中的 `index=N`、`var=N`
 * 或 `name=localName` 按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤，handler 返回值只替换这一次读取结果，不写回原槽位。
 * 局部变量写入通过 [InjectionPoint.STORE] 指定，不使用 [At.target]；可通过同样的槽位或名称过滤指定候选，
 * handler 返回值交给原 `xSTORE` 继续写入槽位。
 * 条件跳转通过 [InjectionPoint.JUMP] 与跳转操作码名或数字指定；省略 [At.target] 时会匹配切片内全部条件跳转，`GOTO` 与 `JSR` 不支持包裹。
 * switch selector 通过 [InjectionPoint.SWITCH] 指定；不支持 [At.target]，会匹配 `tableswitch` 与 `lookupswitch` 消费前的 `Int` selector。
 * 常量读取通过 [InjectionPoint.CONSTANT] 指定，可用 [At.target] 过滤文本。只有与 handler 签名兼容的常量才计入 [ordinal] 和命中数。
 * 抛异常通过 [InjectionPoint.THROW] 匹配 `ATHROW` 前的异常对象；指定 [At.target] 时只匹配直接构造后抛出的同类型异常。
 *
 * ASM 方法要求：
 *
 * - 实例调用的 handler 参数先接收 receiver，再接收原调用参数
 * - 静态调用的 handler 参数接收原调用参数
 * - `invokedynamic` 调用没有 receiver，handler 参数接收动态调用点描述符中的参数
 * - 构造器调用的 handler 参数先接收构造器参数，不接收未初始化 receiver
 * - `GETFIELD` 的 handler 参数先接收字段 owner
 * - `GETSTATIC` 的 handler 不接收字段 owner
 * - `PUTFIELD` 的 handler 参数先接收字段 owner，再接收待写入值
 * - `PUTSTATIC` 的 handler 参数接收待写入值
 * - 数组读取 handler 参数先接收数组引用与 `Int` 索引
 * - 数组写入 handler 参数先接收数组引用、`Int` 索引与待写入元素值
 * - 数组长度 handler 参数先接收数组引用
 * - 类型转换 handler 参数先接收待转换对象；`Operation.call(value)` 会执行原始 `CHECKCAST` 语义
 * - 类型判断 handler 参数先接收被判断对象；`Operation.call(value)` 会执行原始 `INSTANCEOF` 语义并返回 `Boolean`
 * - 局部变量读取 handler 参数先接收 `xLOAD` 读取出的栈顶表达式值；`Operation.call(value)` 会返回传入的原读取值
 * - 局部变量写入 handler 参数先接收 `xSTORE` 消费前的待写入栈顶值；`Operation.call(value)` 会返回传入的待写入值
 * - 条件跳转 handler 参数先接收原始分支结果；`Operation.call(original)` 会返回原始分支结果
 * - switch handler 参数先接收原始 `Int` selector；`Operation.call(selector)` 会返回原始 selector
 * - 常量 handler 首参与 `Operation.call()` 共用同一次加载的值，后续 Mixin 只会看到一条原常量加载指令
 * - 抛异常 handler 参数先接收即将抛出的 [Throwable]；`Operation.call(throwable)` 会返回原异常对象
 * - 下一参数必须是 [Operation]，用于执行原始调用、`invokedynamic` 调用、构造器调用、字段读取、字段写入、数组元素读写、数组长度读取、类型转换、类型判断、局部变量读取、局部变量待写入值透传、条件跳转、switch selector、常量读取或原抛异常操作
 * - handler 参数接收引用或数组栈值、目标方法参数时，可声明为原值类型的父类、接口、`Any` 或 `Object`
 * - handler 返回类型必须兼容原操作返回类型；基础类型需精确匹配，引用或数组返回值可为原返回类型的可赋值子类型，也可用 `Any` / `Object` 作为泛型引用返回类型
 * - 原调用为 `void` 时 handler 必须返回 `void`，构造器调用必须返回 owner 类型兼容对象
 * - 后续参数可按顺序接收目标方法参数前缀
 * - [At.value] 必须为 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN]、
 *   [InjectionPoint.NEW]、[InjectionPoint.CAST]、[InjectionPoint.INSTANCEOF]、[InjectionPoint.LOAD]、[InjectionPoint.STORE]、[InjectionPoint.JUMP]、[InjectionPoint.SWITCH]、[InjectionPoint.CONSTANT]、[InjectionPoint.ARRAY_LENGTH] 或 [InjectionPoint.THROW]，并通过 [At.target]
 *   指定要匹配的方法调用、`invokedynamic` 调用、字段读取、字段写入、产生数组引用的字段、构造类型、类型目标、跳转操作码、常量或异常类型；[InjectionPoint.SWITCH] 不使用 [At.target]，[InjectionPoint.ARRAY_LENGTH] 不使用 [At.target] 或 [At.args]
 *   [InjectionPoint.INVOKE] 可省略 [At.target]，按 handler 签名筛选兼容调用或构造器候选；
 *   [InjectionPoint.FIELD] 可省略 [At.target]，按 handler 签名筛选兼容字段读取候选；
 *   [InjectionPoint.FIELD_ASSIGN] 可省略 [At.target]，按 handler 签名筛选兼容字段写入候选；
 *   [InjectionPoint.CAST] 可省略 [At.target]，按 handler 返回类型筛选兼容 `CHECKCAST`；
 *   [InjectionPoint.INSTANCEOF] 可省略 [At.target]，匹配切片内全部类型判断；
 *   [InjectionPoint.LOAD] 不使用 [At.target]，可通过 [At.args] 中的 `index=N`、`var=N` 或 `name=localName`
 *   过滤 JVM 局部变量槽位或 LocalVariableTable 变量名；
 *   [InjectionPoint.STORE] 不使用 [At.target]，可通过同样的槽位或名称过滤局部变量；
 *   [InjectionPoint.JUMP] 可省略 [At.target]，匹配切片内全部条件跳转；
 *   [InjectionPoint.SWITCH] 不支持 [At.target]，匹配切片内全部 `tableswitch` / `lookupswitch`；
 *   [InjectionPoint.CONSTANT] 可省略 [At.target]，按 handler 常量参数与返回类型筛选兼容常量；
 *   [InjectionPoint.THROW] 可省略 [At.target]，按 handler 签名筛选兼容抛异常候选
 * - [method] 为空时会按 handler 名称、操作点和 [Operation] handler 签名兼容规则匹配唯一同名目标方法；多个兼容重载需要显式指定 [method]
 *
 * @param method 目标方法签名；为空时按 handler 名称、操作点和 [Operation] 签名兼容规则推断唯一同名目标方法
 * @param at 操作点定位；当前支持 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN]、
 * [InjectionPoint.NEW]、[InjectionPoint.CAST]、[InjectionPoint.INSTANCEOF]、[InjectionPoint.LOAD]、[InjectionPoint.STORE]、[InjectionPoint.JUMP]、[InjectionPoint.SWITCH]、[InjectionPoint.CONSTANT]、[InjectionPoint.ARRAY_LENGTH] 与 [InjectionPoint.THROW]
 * @param ordinal 匹配操作点序号；`-1` 表示包裹全部匹配操作点，`0` 及以上表示只包裹第 N 个匹配操作点
 * @param slice 切片范围；当前 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、
 * [InjectionPoint.FIELD_ASSIGN]、[InjectionPoint.NEW]、[InjectionPoint.CAST] /
 * [InjectionPoint.INSTANCEOF]、[InjectionPoint.LOAD]、[InjectionPoint.STORE]、[InjectionPoint.JUMP]、[InjectionPoint.SWITCH]、[InjectionPoint.CONSTANT]、[InjectionPoint.ARRAY_LENGTH]、[InjectionPoint.THROW] 操作包裹支持用 [Slice.from] / [Slice.to] 的
 * [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界缩小查找范围
 * @param require 最小命中数；大于 0 时实际操作包裹数必须不少于该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param allow 最大命中数；大于等于 0 时实际操作包裹数不能超过该值
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class WrapOperation(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称、操作点和 [Operation] 签名兼容性推断唯一目标方法。
     */
    val method: String = "",

    /**
     * 要包裹的原始操作定位。
     *
     * 支持调用、字段、数组、构造、类型、局部变量、跳转、switch、常量与抛异常等操作点。
     */
    val at: At = At(value = InjectionPoint.INVOKE),

    /**
     * 匹配操作点序号过滤。
     *
     * `-1` 表示包裹所有匹配点；`0` 及以上表示只包裹第 N 个匹配点。
     */
    val ordinal: Int = -1,

    /**
     * 操作点查找切片。
     *
     * 候选操作会限制在 [Slice.from] 之后、[Slice.to] 之前，边界本身不参与匹配。
     */
    val slice: Slice = Slice(),

    /**
     * 最小操作包裹数。
     *
     * 大于 0 时实际包裹数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 期望操作包裹数。
     *
     * 非默认值且实际包裹数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 最大操作包裹数。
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
