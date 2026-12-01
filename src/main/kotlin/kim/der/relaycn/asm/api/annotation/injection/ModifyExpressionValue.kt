/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 修改表达式值注解。
 *
 * ```kotlin
 * @ModifyExpressionValue(method = "twice(Ljava/lang/String;)Ljava/lang/String;",
 *     at = At(InjectionPoint.LOAD, args = ["index=1"]), ordinal = 0)
 * fun change(value: String) = "$value!"
 * ```
 * 位于 [AsmMixin] handler 中；只改第一次读取的栈值，后续读取仍得到原槽位值，
 * [ModifyVariable] 则会写回槽位。INVOKE 模式保留原调用副作用，[Redirect] 则替换调用。
 * 行为测试：`AnnotationUsageDifferencesTest.localAnnotationsDifferInSlotWriteback`、`storeAnnotationsObserveDifferentSlotTiming`。
 *
 * 用于修改目标方法内某个表达式产生的值（语义参考 Mixin Extras 的 `@ModifyExpressionValue`）。
 * 当前实现支持 [InjectionPoint.INVOKE]、[InjectionPoint.INVOKE_ASSIGN]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN]、
 * [InjectionPoint.NEW]、[InjectionPoint.CAST]、[InjectionPoint.INSTANCEOF]、[InjectionPoint.LOAD]、[InjectionPoint.STORE]、[InjectionPoint.JUMP]、[InjectionPoint.SWITCH]、[InjectionPoint.CONSTANT]、[InjectionPoint.ARRAY_LENGTH] 与 [InjectionPoint.THROW]，可修改匹配普通方法调用或
 * `invokedynamic` 调用完成后的非 `void` 返回值、字段读取值、字段写入值、数组元素读取值、数组元素待写入值、数组长度值、对象构造完成后的实例、
 * `CHECKCAST` 完成后的类型转换结果、`INSTANCEOF` 判断后的 boolean 结果、局部变量读取表达式值、局部变量待写入表达式值、条件跳转的分支结果、`tableswitch` / `lookupswitch` 的 `Int` selector 或常量表达式值，也可在 `ATHROW` 前改写即将抛出的异常对象。
 * 相比 [Redirect]，该注解不替换原调用、字段读取、字段写入、数组读取、数组写入、构造器调用、类型转换、类型判断、局部变量读取、局部变量写入、条件跳转、switch selector、常量加载或抛异常指令，只在表达式产生值后
 * 把原值交给 handler 改写。
 * [InjectionPoint.INVOKE] / [InjectionPoint.INVOKE_ASSIGN] 调用返回、[InjectionPoint.FIELD] 字段读取、[InjectionPoint.FIELD_ASSIGN] 字段写入值、
 * 数组元素读取、数组元素写入值、数组长度、裸数组长度、
 * [InjectionPoint.NEW]、[InjectionPoint.CAST]、[InjectionPoint.INSTANCEOF]、[InjectionPoint.LOAD]、[InjectionPoint.STORE]、[InjectionPoint.JUMP]、[InjectionPoint.SWITCH]、[InjectionPoint.CONSTANT] 与 [InjectionPoint.THROW] 表达式可使用 [slice] 把候选点限制在
 * 一段 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界内，边界本身不参与匹配。
 *
 * ASM 方法要求：
 *
 * - 第一个参数必须接收匹配表达式的原始值；对象或数组表达式可用原值类型的父类、接口、`Any` 或 `Object` 接收
 * - primitive 返回类型必须与匹配表达式的值类型一致；引用类型表达式可返回匹配类型的子类型，也可用 `Any` / `Object` 作为泛型引用返回类型；[InjectionPoint.THROW] 可返回 `Throwable` 或其子类
 * - 后续参数可按顺序接收目标方法参数前缀
 * - 方法调用目标的 [At.target] 可指定调用签名；省略时按 handler 首参与返回类型筛选兼容的非 `void` 调用返回；`invokedynamic` 目标按 bootstrap owner、动态调用名或 bootstrap 名，
 *   以及动态调用点描述符匹配，例如 `java/lang/invoke/StringConcatFactory.makeConcatWithConstants(Ljava/lang/String;)Ljava/lang/String;`
 * - [InjectionPoint.INVOKE] / [InjectionPoint.INVOKE_ASSIGN] 可通过 [At.args] 中唯一的 `ldc=<string>` 或
 *   `string=<string>` 过滤调用参数直接来自该 `LDC String` 的候选，过滤后再计算 [ordinal] 与命中数
 * - 字段读取目标可指定 `owner.field:desc`、`field:desc` 或 `field`，字段名必填；省略时按 handler 首参与返回类型筛选兼容的 `GETFIELD` / `GETSTATIC`
 * - 字段写入目标通过 [InjectionPoint.FIELD_ASSIGN] 指定，显式 target 同样必须包含字段名；handler 接收 `PUTFIELD` / `PUTSTATIC` 消费前的待写入值，返回的新值交给原字段写入继续执行
 * - 显式字段 target 字段名必填；只有省略整个 [At.target] 才进入兼容候选推断
 * - 数组元素读取目标通过 [At.value] = [InjectionPoint.FIELD]、数组字段 [At.target] 与 [At.args] 中的 `array=get` 指定
 * - 数组元素写入值目标通过 [At.value] = [InjectionPoint.FIELD_ASSIGN]、数组字段 [At.target] 与 [At.args] 中的 `array=set` 指定；handler 接收 `xASTORE` 消费前的待写入元素值，不接收数组引用或索引，返回的新值交给原数组写入继续执行
 * - 数组长度目标通过 [At.value] = [InjectionPoint.FIELD]、数组字段 [At.target] 与 [At.args] 中的 `array=length` 指定
 * - [InjectionPoint.ARRAY_LENGTH] 直接匹配任意裸 `ARRAYLENGTH` 产生的 `Int` 长度结果，不使用 [At.target] 或 [At.args]
 * - [InjectionPoint.NEW] 的 [At.target] 为类型 internal name 或 binary name；handler 接收已初始化对象；省略 [At.target] 时按 handler 首参与返回类型筛选兼容 `NEW`
 * - [InjectionPoint.CAST] 的 [At.target] 为类型 internal name 或 binary name；handler 接收转换完成后的同类型对象；省略 [At.target] 时按 handler 首参与返回类型筛选兼容 `CHECKCAST`
 * - [InjectionPoint.CONSTANT] 的 [At.target] 为常量文本；省略时按 handler 首参与返回类型筛选兼容常量表达式，不兼容候选不计入 [ordinal] 或命中数
 * - [InjectionPoint.LOAD] 通过 [At.args] 中的 `index=N`、`var=N` 或 `name=localName`
 *   按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤；handler 接收 `xLOAD` 读取出的栈顶表达式值，返回值只替换这一次读取结果，不写回原槽位
 * - [InjectionPoint.STORE] 通过 [At.args] 中的 `index=N`、`var=N` 或 `name=localName`
 *   按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤；handler 接收 `xSTORE` 消费前的待写入栈顶值，返回值交给原 `xSTORE` 继续写入槽位
 * - 未指定调用、字段读取、字段写入、数组写入、[InjectionPoint.NEW]、[InjectionPoint.CAST] 或 [InjectionPoint.CONSTANT] 目标时，不兼容候选不计入 [ordinal] 或命中数
 * - [InjectionPoint.INSTANCEOF] 的 [At.target] 为类型 internal name 或 binary name；handler 接收 `Boolean` 判断结果
 * - [InjectionPoint.JUMP] 的 [At.target] 为条件跳转操作码名或数字；省略 [At.target] 时匹配切片内全部条件跳转；handler 接收原始分支结果 `Boolean`，返回新的分支结果；`GOTO` 与 `JSR` 不支持表达式改写
 * - [InjectionPoint.SWITCH] 不支持 [At.target]；handler 接收 `tableswitch` 或 `lookupswitch` 消费前的 `Int` selector，返回新的 `Int` selector
 * - [InjectionPoint.THROW] 的 [At.target] 可省略；handler 接收即将抛出的 `Throwable` 并返回新的 `Throwable` 或具体异常子类，后续参数仍可接收目标方法参数前缀；指定类型目标时，只匹配 `ATHROW` 前直接构造出的同类型异常
 * - [method] 为空时会按 handler 名称、表达式定位、表达式值类型、返回类型和追加目标参数兼容规则匹配唯一同名目标方法；多个兼容重载需要显式指定 [method]
 * - [require] / [allow] 可约束实际表达式值修改数量，目标字节码漂移时会在转换阶段失败
 * - [expect] 用于调试期望表达式值修改数量，不一致时只输出警告，不阻断转换
 *
 * @param method 目标方法签名；为空时按 handler 名称、表达式定位和签名兼容规则推断唯一同名目标方法
 * @param at 表达式定位；当前支持 [InjectionPoint.INVOKE]、[InjectionPoint.INVOKE_ASSIGN]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN]、
 * [InjectionPoint.NEW]、[InjectionPoint.CAST]、[InjectionPoint.INSTANCEOF]、[InjectionPoint.LOAD]、[InjectionPoint.STORE]、[InjectionPoint.JUMP]、[InjectionPoint.SWITCH]、[InjectionPoint.CONSTANT]、[InjectionPoint.ARRAY_LENGTH] 与 [InjectionPoint.THROW]
 * @param ordinal 匹配表达式序号；`-1` 表示修改全部匹配表达式，`0` 及以上表示只修改第 N 个匹配表达式
 * @param slice 切片范围；当前 [InjectionPoint.INVOKE] / [InjectionPoint.INVOKE_ASSIGN] 调用返回、
 * [InjectionPoint.FIELD] 字段读取、[InjectionPoint.FIELD_ASSIGN] 字段写入值、数组元素读取、数组元素写入值、数组长度、[InjectionPoint.ARRAY_LENGTH] 裸数组长度、[InjectionPoint.NEW]、[InjectionPoint.CAST]、
 * [InjectionPoint.INSTANCEOF]、[InjectionPoint.LOAD]、[InjectionPoint.STORE]、[InjectionPoint.JUMP]、[InjectionPoint.SWITCH]、[InjectionPoint.CONSTANT] 与 [InjectionPoint.THROW] 表达式支持用 [Slice.from] / [Slice.to] 的
 * [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界缩小查找范围
 * @param require 最小命中数；大于 0 时实际表达式值修改数必须不少于该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param allow 最大命中数；大于等于 0 时实际表达式值修改数不能超过该值
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class ModifyExpressionValue(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称、表达式定位和签名兼容性推断唯一目标方法。
     */
    val method: String = "",

    /**
     * 要改写的表达式定位。
     *
     * 支持调用返回、字段值、数组值、构造结果、类型判断、局部变量表达式、跳转、switch、常量和抛异常点。
     */
    val at: At = At(value = InjectionPoint.INVOKE),

    /**
     * 匹配表达式序号过滤。
     *
     * `-1` 表示修改所有匹配表达式；`0` 及以上表示只修改第 N 个匹配表达式。
     */
    val ordinal: Int = -1,

    /**
     * 表达式查找切片。
     *
     * 候选表达式会限制在 [Slice.from] 之后、[Slice.to] 之前，边界本身不参与匹配。
     */
    val slice: Slice = Slice(),

    /**
     * 最小表达式修改数。
     *
     * 大于 0 时实际修改数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 期望表达式修改数。
     *
     * 非默认值且实际修改数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 最大表达式修改数。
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
