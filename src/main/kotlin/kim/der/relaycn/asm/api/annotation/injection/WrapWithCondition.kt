/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 条件包裹注解。
 *
 * ```kotlin
 * @WrapWithCondition(method = "run()Ljava/lang/String;",
 *     at = At(InjectionPoint.INVOKE_ASSIGN, target = "join(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"))
 * fun keep(result: String) = false
 * ```
 * 位于 [AsmMixin] handler 中。INVOKE_ASSIGN 的 false 丢弃结果，但原调用副作用已经发生；
 * INVOKE 的 false 才会跳过调用。该例的 String 默认结果为 `""`，不是 `null`。
 * 与 [WrapOperation] 不同，本注解不提供反复执行原操作的句柄。
 * 行为测试：`AnnotationUsageDifferencesTest.callAnnotationsHaveDifferentSideEffects`。
 *
 * 用于在目标方法内匹配普通方法调用、`invokedynamic` 调用、调用返回值、字段读取、字段写入、简单数组元素读取、
 * 数组元素写入、数组长度读取、裸数组长度读取、对象构造结果、局部变量读取/写入、`CHECKCAST` 类型转换、`INSTANCEOF` 类型判断、常量加载、条件跳转、switch selector 或抛异常点插入条件判断（语义参考
 * Mixin Extras 的 `@WrapWithCondition`）。handler 返回 `true` 时继续执行原操作、保留表达式结果、按原分支结果跳转或继续原抛出；
 * 返回 `false` 时，调用前、写入、跳转或抛出类控制点会跳过原操作，调用返回值、字段读取、数组元素读取、
 * 数组长度读取、裸数组长度读取、局部变量读取、类型判断、常量加载和 switch selector 会留下对应类型的默认值；对象构造结果与类型转换会留下 `null`。
 * 相比 [Redirect]，该注解不替换原逻辑，只决定原操作、表达式结果、原跳转或原抛出是否保留，更适合“按条件跳过副作用调用、写入、分支跳转或异常抛出”的场景。
 *
 * [InjectionPoint.INVOKE] 模式支持普通方法调用和 `invokedynamic` 调用。
 * 省略 [At.target] 时会按 handler 参数和 boolean 返回类型筛选兼容的普通调用或 `invokedynamic` 调用；
 * 构造器和 handler 不兼容的调用不会计入 [ordinal] 或命中数。
 * [InjectionPoint.INVOKE] 可通过 [At.args] 中唯一的 `ldc=<string>` 或 `string=<string>`
 * 过滤调用参数直接来自该 `LDC String` 的候选，过滤后再计算 [ordinal] 与命中数。
 * 构造器 `<init>` 不能作为 [InjectionPoint.INVOKE] 条件包裹目标；跳过构造器会留下未初始化对象并生成不可验证字节码，转换阶段会失败。
 * 如需按构造完成后的对象决定是否保留表达式，可使用 [InjectionPoint.NEW]；如需替换或多次调用构造过程，应使用 [Redirect] 或 [WrapOperation]。
 * `invokedynamic` 目标按 bootstrap owner、动态调用名或 bootstrap 方法名，以及动态调用点描述符匹配。
 * [InjectionPoint.INVOKE_ASSIGN] 模式匹配普通方法调用或 `invokedynamic` 调用完成后的非 `void` 返回值。
 * handler 先接收调用返回值；返回 `true` 时保留该返回值，返回 `false` 时把本次返回表达式替换为返回类型默认值。
 * 省略 [At.target] 时会按 handler 首参和 `Boolean` 返回类型筛选兼容调用返回值，`void` 或不兼容候选不计入 [ordinal] 或命中数。
 * [InjectionPoint.INVOKE_ASSIGN] 可复用同样的 [At.args] 直接字符串实参过滤，过滤后再计算 [ordinal] 与命中数。
 * [InjectionPoint.FIELD] 模式匹配 `GETFIELD` / `GETSTATIC` 字段读取，字段目标格式支持
 * `owner.field:desc`、`field:desc` 与 `field`，字段名必填。handler 首参接收读取出的字段值，不接收 receiver；
 * 返回 `true` 时保留原字段值，返回 `false` 时用字段类型默认值替换本次读取结果。省略 [At.target] 时会按 handler
 * 首参和 `Boolean` 返回类型筛选兼容的字段读取，不兼容候选不计入 [ordinal] 或命中数。
 * 数组元素读取使用 [InjectionPoint.FIELD]、数组字段 [At.target] 与 [At.args] 中的 `array=get` 指定，
 * handler 首参接收已经读取出的数组元素值，不接收数组引用或索引；
 * 返回 `false` 时用元素类型默认值替换本次读取结果。
 * 数组长度读取使用 [InjectionPoint.FIELD]、数组字段 [At.target] 与 [At.args] 中的 `array=length` 指定，
 * handler 首参接收 `Int` 长度值，不接收数组引用；返回 `false` 时用 `0` 替换本次数组长度结果。
 * [InjectionPoint.ARRAY_LENGTH] 直接匹配任意裸 `ARRAYLENGTH` 产生的 `Int` 长度结果，不使用 [At.target] 或 [At.args]；
 * handler 首参同样接收 `Int` 长度值，返回 `false` 时用 `0` 替换本次数组长度结果。
 * [InjectionPoint.FIELD_ASSIGN] 模式匹配
 * `PUTFIELD` / `PUTSTATIC` 字段写入，字段目标格式支持 `owner.field:desc`、`field:desc` 与 `field`，字段名必填。
 * 省略 [At.target] 时会按 handler 字段 owner 参数、待写入值和 boolean 返回类型筛选兼容的字段写入，
 * 不兼容候选不计入 [ordinal] 或命中数。
 * 显式字段 target 字段名必填；只有省略整个 [At.target] 才进入兼容候选推断。
 * 数组元素写入使用 [InjectionPoint.FIELD_ASSIGN]、数组字段 [At.target] 与 [At.args] 中的 `array=set` 指定，
 * 当前匹配由最近的目标数组字段读取产生数组引用的 `xASTORE` 指令。
 * [InjectionPoint.LOAD] 模式匹配局部变量读取，不使用 [At.target]；可通过 [At.args] 中的 `index=N`、`var=N`
 * 或 `name=localName` 按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤。handler 先接收 `xLOAD` 读取出的值；
 * 返回 `true` 时保留原读取值，返回 `false` 时用该值类型的默认值替换本次读取结果，不回写原槽位。
 * [InjectionPoint.STORE] 模式匹配局部变量写入，不使用 [At.target]；可通过同样的槽位或名称过滤指定候选。
 * handler 先接收 `xSTORE` 消费前的待写入值；返回 `true` 时执行原写入，返回 `false` 时丢弃该值并跳过原写入。
 * [InjectionPoint.NEW] 模式匹配对象构造完成后的表达式结果，类型目标支持 internal name 或 binary name。
 * handler 先接收构造完成后的对象引用；返回 `true` 时保留该对象，返回 `false` 时把本次构造表达式替换为 `null`。
 * 省略 [At.target] 时会按 handler 首参匹配切片内全部兼容构造点，不兼容候选不计入 [ordinal] 或命中数。
 * [InjectionPoint.CAST] 模式匹配类型转换，类型目标支持 internal name 或 binary name。
 * handler 先接收 `CHECKCAST` 完成后的引用；返回 `true` 时保留该引用，返回 `false` 时把本次转换结果替换为 `null`。
 * 省略 [At.target] 时会按 handler 首参匹配切片内全部兼容类型转换，不兼容候选不计入 [ordinal] 或命中数。
 * [InjectionPoint.INSTANCEOF] 模式匹配类型判断，类型目标支持 internal name 或 binary name。
 * handler 先接收原始 `Boolean` 判断结果；返回 `true` 时保留原判断结果，返回 `false` 时把本次判断替换为 `false`。
 * 省略 [At.target] 时会按 handler 签名匹配切片内全部兼容类型判断，不兼容候选不计入 [ordinal] 或命中数。
 * [InjectionPoint.JUMP] 模式匹配条件跳转，[At.target] 可写条件跳转操作码名或数字；
 * 省略 [At.target] 时匹配切片内全部条件跳转，handler 先接收原始分支结果 `Boolean`，
 * 返回 `true` 时保留原分支结果，返回 `false` 时跳过原跳转；`GOTO` 与 `JSR` 不支持条件包裹。
 * [InjectionPoint.SWITCH] 模式匹配 `tableswitch` / `lookupswitch` 消费前的 `Int` selector，不支持 [At.target]。
 * handler 先接收原始 selector；返回 `true` 时保留原 selector，返回 `false` 时把本次 selector 替换为 `0`。
 * [InjectionPoint.CONSTANT] 模式匹配常量加载指令。转换会保留原常量加载，并在其后插入 LOAD 风格条件包裹；
 * handler 首参接收原常量值，返回 `true` 时保留原值，返回 `false` 时压入同类型默认值。
 * 指定 [At.target] 时按常量文本过滤；省略 [At.target] 时按 handler 首参与 `Boolean` 返回类型筛选兼容常量，
 * 不兼容候选不计入 [ordinal] 或命中数。
 * [InjectionPoint.THROW] 模式匹配 `ATHROW` 前即将抛出的 [Throwable]，handler 先接收该异常对象，
 * 返回 `true` 时恢复原异常并继续原 `ATHROW`，返回 `false` 时跳过原抛出；指定 [At.target] 时只匹配直接构造后抛出的同类型异常。
 * 跳过选中的 `ATHROW` 后必须有可继续执行的指令。若执行会越过方法末尾，或合流后的栈高度、引用类型不兼容，转换会失败。
 * [InjectionPoint.INVOKE]、[InjectionPoint.INVOKE_ASSIGN]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN]、[InjectionPoint.LOAD]、
 * [InjectionPoint.STORE]、[InjectionPoint.NEW]、[InjectionPoint.CAST]、[InjectionPoint.INSTANCEOF]、[InjectionPoint.JUMP]、[InjectionPoint.SWITCH]、[InjectionPoint.CONSTANT]、[InjectionPoint.ARRAY_LENGTH] 与 [InjectionPoint.THROW]
 * 模式可使用 [slice] 把候选调用、调用返回值、字段读取、字段写入、数组元素读取、数组元素写入、数组长度读取、
 * 局部变量读取、局部变量写入、对象构造、类型转换、类型判断、条件跳转、switch selector、常量加载或抛异常点
 * 限制在一段 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界之间，边界本身不参与匹配。
 *
 * ASM 方法要求：
 *
 * - handler 必须返回 `Boolean`
 * - 非静态目标调用的 handler 参数先接收 receiver，再接收原调用参数
 * - 静态目标调用的 handler 参数接收原调用参数
 * - `invokedynamic` 目标调用没有 receiver，handler 参数接收动态调用点描述符中的参数
 * - 调用返回值的 handler 先接收非 `void` 调用完成后的返回值
 * - 字段读取的 handler 先接收 `GETFIELD` / `GETSTATIC` 读取出的字段值，不接收 receiver
 * - 实例字段写入的 handler 参数先接收字段 owner，再接收待写入值
 * - 静态字段写入的 handler 参数接收待写入值
 * - 数组元素读取的 handler 参数先接收已经读取出的元素值，不接收数组引用或索引
 * - 数组元素写入的 handler 参数先接收数组引用、`Int` 索引，再接收待写入元素值
 * - 数组长度读取的 handler 参数先接收 `Int` 长度值，不接收数组引用
 * - 局部变量读取的 handler 先接收 `xLOAD` 读取出的栈顶表达式值
 * - 局部变量写入的 handler 先接收 `xSTORE` 消费前的待写入值
 * - 对象构造的 handler 先接收构造完成后的引用
 * - 类型转换的 handler 先接收 `CHECKCAST` 完成后的引用
 * - 类型判断的 handler 先接收原始 `Boolean` 判断结果
 * - 常量加载的 handler 先接收原常量值
 * - 条件跳转的 handler 先接收原始分支结果 `Boolean`
 * - switch selector 的 handler 先接收原始 `Int` selector
 * - 抛异常点的 handler 先接收即将抛出的 [Throwable]
 * - 后续参数可按顺序接收目标方法参数前缀
 * - 引用类型参数可声明为精确类型、可赋值父类型或 `Any` / `Object`
 * - [At.target] 可指定要匹配的方法调用、动态调用、字段签名、类型、跳转操作码、常量文本或异常类型；[InjectionPoint.INVOKE]、
 *   [InjectionPoint.INVOKE_ASSIGN]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN]、[InjectionPoint.NEW]、[InjectionPoint.CAST]、[InjectionPoint.INSTANCEOF]、[InjectionPoint.JUMP]、[InjectionPoint.CONSTANT]
 *   与 [InjectionPoint.THROW] 可省略 [At.target]，按 handler 签名筛选兼容候选；
 *   [InjectionPoint.LOAD] / [InjectionPoint.STORE] 不使用 [At.target]，通过 [At.args] 过滤局部变量读写候选；
 *   [InjectionPoint.SWITCH] 不支持 [At.target]，[InjectionPoint.ARRAY_LENGTH] 不使用 [At.target] 或 [At.args]
 * - [method] 为空时会按 handler 名称、条件包裹操作点和 handler 签名兼容规则匹配唯一同名目标方法；多个兼容重载需要显式指定 [method]
 *
 * @param method 目标方法签名；为空时按 handler 名称、条件包裹操作点和签名兼容规则推断唯一同名目标方法
 * @param at 调用点定位；当前支持 [InjectionPoint.INVOKE]、[InjectionPoint.INVOKE_ASSIGN]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN]、
 * [InjectionPoint.LOAD]、[InjectionPoint.STORE]、[InjectionPoint.NEW]、[InjectionPoint.CAST]、[InjectionPoint.INSTANCEOF]、[InjectionPoint.JUMP]、[InjectionPoint.SWITCH]、[InjectionPoint.CONSTANT]、[InjectionPoint.ARRAY_LENGTH] 与 [InjectionPoint.THROW]
 * @param ordinal 匹配点序号；`-1` 表示包裹全部匹配点，`0` 及以上表示只包裹第 N 个匹配点
 * @param slice 切片范围；当前 [InjectionPoint.INVOKE]、[InjectionPoint.INVOKE_ASSIGN]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN]、
 * [InjectionPoint.LOAD]、[InjectionPoint.STORE]、[InjectionPoint.NEW]、[InjectionPoint.CAST]、[InjectionPoint.INSTANCEOF]、[InjectionPoint.JUMP]、[InjectionPoint.SWITCH]、[InjectionPoint.CONSTANT]、[InjectionPoint.ARRAY_LENGTH] 与 [InjectionPoint.THROW]
 * 模式支持 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界切片
 * @param require 最小命中数；大于 0 时实际条件包裹数必须不少于该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param allow 最大命中数；大于等于 0 时实际条件包裹数不能超过该值
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class WrapWithCondition(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称、条件包裹点和 boolean handler 签名兼容性推断唯一目标方法。
     */
    val method: String = "",

    /**
     * 条件包裹操作点定位。
     *
     * 支持普通方法调用、调用返回值、字段读取、字段写入、数组元素读取、数组元素写入、数组长度读取、裸数组长度读取、对象构造结果、局部变量读取/写入、类型转换、类型判断、条件跳转、switch selector、常量加载和抛异常点。
     */
    val at: At = At(value = InjectionPoint.INVOKE),

    /**
     * 匹配条件包裹点序号过滤。
     *
     * `-1` 表示包裹所有匹配点；`0` 及以上表示只包裹第 N 个匹配点。
     */
    val ordinal: Int = -1,

    /**
     * 条件包裹点查找切片。
     *
     * 候选点会限制在 [Slice.from] 之后、[Slice.to] 之前，边界本身不参与匹配。
     */
    val slice: Slice = Slice(),

    /**
     * 最小条件包裹数。
     *
     * 大于 0 时实际包裹数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 期望条件包裹数。
     *
     * 非默认值且实际包裹数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 最大条件包裹数。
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
