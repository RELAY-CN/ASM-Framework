/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 重定向方法调用、`invokedynamic` 调用、构造器调用、NEW 构造表达式、字段访问、局部变量读取或待写入值、类型转换、类型判断、条件跳转、switch selector、常量加载或抛异常点注解。
 *
 * ```kotlin
 * @Redirect(method = "run()Ljava/lang/String;",
 *     at = At(InjectionPoint.INVOKE, target = "join(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"))
 * fun replace(receiver: Receiver, left: String, right: String) = "redirected"
 * ```
 * 位于 [AsmMixin] 中，`Receiver` 为调用接收类型。原 join 调用及副作用被替换；
 * [ModifyExpressionValue] 保留原调用，[WrapOperation] 则让 handler 选择调用次数。
 * 行为测试：`AnnotationUsageDifferencesTest.callAnnotationsHaveDifferentSideEffects`。
 *
 * 用于将目标方法中的某个方法调用、`invokedynamic` 调用、构造器调用、NEW 构造表达式、字段读取、字段写入、简单数组元素访问、数组长度读取、裸数组长度读取、
 * 局部变量读取或待写入值、`CHECKCAST` 类型转换、`INSTANCEOF` 类型判断、条件跳转、`tableswitch` / `lookupswitch` selector、常量加载或即将抛出的异常重定向到当前 ASM 方法（语义参考 Mixin 的 `@Redirect`）。
 * 当前实现会在字节码中查找匹配的调用指令、动态调用指令、构造器调用指令、字段访问指令、数组元素访问指令、数组长度指令或
 * 局部变量读写指令、类型转换/类型判断/条件跳转/switch/常量/抛异常指令，并用重定向处理器调用替换或改写原指令消费的值。
 *
 * [InjectionPoint.INVOKE] 可匹配普通方法调用、构造器调用或 `invokedynamic` 调用；方法调用目标 owner 可使用 JVM internal name 或 Java binary name。
 * `invokedynamic` 目标会按 bootstrap owner、动态调用名或 bootstrap 方法名，以及动态调用点描述符匹配。
 * [At.target] 为空时会按 handler 栈参数、返回类型与可选目标方法参数前缀筛选兼容的普通方法调用、构造器调用或 `invokedynamic` 调用，
 * 不兼容候选不计入 [ordinal] 或命中数。
 * [InjectionPoint.INVOKE] 可通过 [At.args] 中唯一的 `ldc=<string>` 或 `string=<string>`
 * 过滤调用参数直接来自该 `LDC String` 的候选，过滤后再计算 [ordinal] 与命中数。
 * 字段读取重定向通过 [At.value] 指定 [InjectionPoint.FIELD]，并通过 [At.target] 指定
 * `owner.field:desc`、`field:desc` 或 `field`，字段名必填；字段写入重定向通过 [At.value] 指定
 * [InjectionPoint.FIELD_ASSIGN]，目标格式相同。数组元素读取与数组长度重定向通过 [InjectionPoint.FIELD] 与
 * `array=get` / `array=length` 指定，数组元素写入重定向通过 [InjectionPoint.FIELD_ASSIGN] 与 `array=set`
 * 指定；[At.target] 指向产生数组引用的字段。[InjectionPoint.ARRAY_LENGTH] 可直接重定向任意裸 `ARRAYLENGTH`，不使用 [At.target] 或 [At.args]。
 * 显式字段 target 字段名必填；只有省略整个 [At.target] 才进入兼容候选推断。
 * 局部变量读取重定向通过 [At.value] 指定 [InjectionPoint.LOAD]，不使用 [At.target]；可通过 [At.args] 中的
 * `index=N`、`var=N` 或 `name=localName` 按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤。
 * handler 返回值只替换这一次 `xLOAD` 读取结果，不写回原槽位。
 * 局部变量写入重定向通过 [At.value] 指定 [InjectionPoint.STORE]，不使用 [At.target]；可通过同样的槽位或名称过滤指定候选。
 * handler 返回值会交给原 `xSTORE` 继续写入槽位。
 * 构造器重定向可通过 [At.value] 指定 [InjectionPoint.INVOKE] 并使用 `<init>` 目标匹配，也可通过
 * [InjectionPoint.NEW] 与构造类型目标匹配，当前支持常见 `NEW/DUP/args/<init>` 构造表达式。
 * 类型转换重定向通过 [At.value] 指定 [InjectionPoint.CAST]，并通过 [At.target] 指定要替换的类型
 * internal name 或 binary name；[At.target] 为空时会按 handler 返回类型筛选兼容的 `CHECKCAST`，不兼容类型不计入 [ordinal] 或命中数。
 * 类型判断重定向通过 [At.value] 指定 [InjectionPoint.INSTANCEOF]，并通过 [At.target] 指定要替换的类型
 * internal name 或 binary name；[At.target] 为空时会匹配切片内全部 `INSTANCEOF` 判断。
 * 条件跳转重定向通过 [At.value] 指定 [InjectionPoint.JUMP]，并通过 [At.target] 指定条件跳转操作码名或数字；
 * [At.target] 为空时会匹配切片内全部条件跳转，`GOTO` 与 `JSR` 不支持重定向。
 * switch selector 重定向通过 [At.value] 指定 [InjectionPoint.SWITCH]；该模式不使用 [At.target]，会匹配
 * `tableswitch` 与 `lookupswitch` 消费前的 `Int` selector。
 * 常量加载重定向通过 [At.value] 指定 [InjectionPoint.CONSTANT]，并通过 [At.target] 指定常量文本；
 * [At.target] 为空时会按 handler 首参与返回类型筛选兼容常量，不兼容候选不计入 [ordinal] 或命中数。
 * 抛异常重定向通过 [At.value] 指定 [InjectionPoint.THROW]，handler 接收即将抛出的 [Throwable] 并返回替换后的 [Throwable]；
 * 指定 [At.target] 时只匹配直接构造后抛出的同类型异常。返回值会交给原 `ATHROW` 继续抛出，如需跳过抛出应使用 [WrapWithCondition]。
 *
 * 重定向处理器要求：
 *
 * - 方法调用、`invokedynamic` 调用、构造器调用、NEW 构造表达式、字段读取、字段写入、数组元素访问、数组长度、局部变量读取、局部变量待写入值、类型转换、类型判断、条件跳转、switch selector、常量加载与抛异常点重定向支持静态方法、`@JvmStatic` 方法，或 Kotlin `object` 中的实例方法
 * - 方法调用重定向的参数栈形态需先与原调用保持一致（包括实例方法的 `this`），后续参数可按顺序接收目标方法的部分参数
 * - `invokedynamic` 重定向没有 receiver，handler 先接收动态调用点描述符中的参数，后续参数可按顺序接收目标方法的部分参数
 * - 方法调用与 `invokedynamic` 重定向的返回值需与原返回类型兼容；基础类型需精确匹配，引用或数组返回值可为原返回类型的可赋值子类型，也可用 `Any` / `Object` 作为泛型引用返回类型
 * - handler 参数接收引用或数组栈值时，可声明为原值类型的父类、接口、`Any` 或 `Object`；基础类型参数仍需精确匹配
 * - 构造器重定向的参数栈形态需先与原构造器参数保持一致，不接收未初始化 receiver，并返回构造器 owner 类型兼容对象；对象或数组返回值可为原 owner 类型的可赋值子类型，
 *   也可用 `Any` / `Object` 作为泛型引用返回类型
 * - 实例字段读取重定向的第一个参数为字段所属实例；静态字段读取重定向不需要接收者参数，后续参数可按顺序接收目标方法的部分参数
 * - 字段读取重定向的返回值类型需与字段类型兼容；基础类型需精确匹配，引用或数组返回值可为原返回类型的可赋值子类型，也可用 `Any` / `Object` 作为泛型引用返回类型
 * - 实例字段写入重定向参数为字段所属实例与原写入值；静态字段写入重定向参数为原写入值，后续参数可按顺序接收目标方法的部分参数
 * - 字段写入重定向必须返回 `void`
 * - 数组读取重定向参数为数组引用与 `Int` 索引，返回元素值；数组写入重定向参数为数组引用、`Int` 索引与原元素值，返回 `void`
 * - 数组长度重定向参数为数组引用，返回 `Int`
 * - 局部变量读取重定向参数为 `xLOAD` 读取出的栈顶表达式值，返回替换值，只替换本次读取结果，不写回槽位
 * - 局部变量写入重定向参数为 `xSTORE` 消费前的待写入栈顶值，返回替换值，返回值交给原 `xSTORE` 继续写入槽位
 * - 类型转换重定向参数为原待转换对象，返回目标类型兼容对象，后续参数可按顺序接收目标方法的部分参数
 * - 类型判断重定向参数为原被判断对象，返回 `Boolean`，后续参数可按顺序接收目标方法的部分参数
 * - 条件跳转重定向参数为原始分支结果 `Boolean`，返回新的分支结果，后续参数可按顺序接收目标方法的部分参数
 * - switch selector 重定向参数为原始 `Int` selector，返回新的 `Int` selector，后续参数可按顺序接收目标方法的部分参数
 * - 常量加载重定向参数为原常量值，返回替换值，后续参数可按顺序接收目标方法的部分参数
 * - 抛异常点重定向参数为即将抛出的 [Throwable]，返回替换后的 [Throwable]，后续参数可按顺序接收目标方法的部分参数
 * - [method] 为空时会按 handler 名称、重定向点和 handler 签名兼容规则匹配唯一同名目标方法；多个兼容重载需要显式指定 [method]
 * - [require] / [allow] 可约束实际重定向数量，目标字节码漂移时会在转换阶段失败
 * - [expect] 用于调试期望重定向数量，不一致时只输出警告，不阻断转换
 *
 * @param method 目标方法签名；为空时按 handler 名称、重定向点和签名兼容规则推断唯一同名目标方法
 * @param target 目标调用、动态调用、构造器、字段、构造类型、类型签名、跳转操作码、常量文本或直接构造异常类型组件；会与 [At.target] 组合构建最终的匹配签名，[InjectionPoint.LOAD] / [InjectionPoint.STORE] / [InjectionPoint.SWITCH] / [InjectionPoint.ARRAY_LENGTH] 不使用该参数
 * @param at 调用点信息；[At.value] 决定重定向方法调用、`invokedynamic` 调用、构造器调用、NEW 构造表达式、字段读取、字段写入、数组元素访问、数组长度读取、裸数组长度读取、局部变量读取、局部变量待写入值、类型转换、类型判断、条件跳转、switch selector、常量加载还是抛异常点，[At.target] 用于指定匹配签名；[InjectionPoint.INVOKE] 省略时按 handler 签名筛选兼容调用点，[InjectionPoint.CONSTANT] 省略时按 handler 首参与返回类型筛选兼容常量，[InjectionPoint.THROW] 省略时按 handler 签名筛选兼容抛异常候选，[InjectionPoint.LOAD] / [InjectionPoint.STORE] 不使用 [At.target]，可通过 [At.args] 中的 `index=N`、`var=N` 或 `name=localName` 过滤 JVM 局部变量槽位或 LocalVariableTable 变量名；[InjectionPoint.SWITCH] 不使用 [At.target]，[InjectionPoint.ARRAY_LENGTH] 不使用 [At.target] 或 [At.args]
 * @param ordinal 匹配点序号；`-1` 表示重定向全部匹配点，当前在方法调用、`invokedynamic` 调用、构造器调用、NEW 构造表达式、字段读取、字段写入、数组元素访问、数组长度读取、局部变量读取、局部变量待写入值、类型转换、类型判断、条件跳转、switch selector、常量加载与抛异常点中生效
 * @param slice 切片范围；当前方法调用、`invokedynamic` 调用、构造器调用、NEW 构造表达式、字段读取、字段写入、数组元素访问、数组长度、裸数组长度、局部变量读取、局部变量写入、类型转换、类型判断、条件跳转、switch selector、常量加载与抛异常点重定向
 * 支持用 [Slice.from] / [Slice.to] 的 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、
 * [InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界缩小查找范围
 * @param require 最小命中数；大于 0 时实际重定向数必须不少于该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param allow 最大命中数；大于等于 0 时实际重定向数不能超过该值
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Redirect(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称、重定向点和签名兼容性推断唯一目标方法。
     * 当所属 Mixin 类标注 [RedirectAllMethods] 时，该字段不参与目标方法筛选。
     */
    val method: String = "",

    /**
     * 兼容早期 `@Redirect(target = "...")` 注解参数写法的重定向目标组件。
     *
     * 会与 [at] 中的定位信息组合；LOAD、STORE、SWITCH 和 ARRAY_LENGTH 模式不应设置该字段，非空会在转换阶段失败。
     */
    val target: String = "",

    /**
     * 重定向点定位。
     *
     * [At.value] 决定重定向调用、字段、数组、构造、局部变量、类型、跳转、switch、常量或抛异常点。
     */
    val at: At = At(),

    /**
     * 匹配重定向点序号过滤。
     *
     * `-1` 表示重定向所有匹配点；`0` 及以上表示只重定向第 N 个匹配点。
     */
    val ordinal: Int = -1,

    /**
     * 重定向点查找切片。
     *
     * 候选点会限制在 [Slice.from] 之后、[Slice.to] 之前，边界本身不参与匹配。
     */
    val slice: Slice = Slice(),

    /**
     * 最小重定向数。
     *
     * 大于 0 时实际重定向数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 期望重定向数。
     *
     * 非默认值且实际重定向数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 最大重定向数。
     *
     * 大于等于 0 时实际重定向数不能超过该值。
     */
    val allow: Int = -1,

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)
