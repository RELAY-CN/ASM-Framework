/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 注入点切片范围。
 *
 * ```kotlin
 * @ModifyConstant(method = "value()Ljava/lang/String;", constant = "raw",
 *     slice = Slice(from = At(InjectionPoint.CONSTANT, target = "start"),
 *                   to = At(InjectionPoint.CONSTANT, target = "end")))
 * fun change(value: String) = "changed"
 * ```
 * 位于 [AsmMixin] 类内；只改两个边界之间的 raw，区间外相同常量保持不变。
 * 与单独 At 选候选不同，Slice 只收窄范围；边界自身排除，ordinal 在范围内重新计数。
 * 边界按类型和 target 匹配，不使用 At.shift / At.by / At.args 改变区间；id 也不参与选择。
 * 行为测试：`FrameworkReliabilityTest.modifyConstantSliceLimitsConstantsBetweenFromAndTo`。
 *
 * 用于描述在某段字节码范围内查找注入点的起止条件。当前普通 [AsmInject] 的
 * [InjectionPoint.INVOKE] / [InjectionPoint.INVOKE_ASSIGN] 注入、普通 [InjectionPoint.INVOKE_STRING] 字符串实参调用点注入、普通 [InjectionPoint.FIELD] / [InjectionPoint.FIELD_ASSIGN] 字段读写指令点注入、
 * 普通 [InjectionPoint.LOAD] / [InjectionPoint.STORE] 局部变量读写指令点注入、普通
 * [InjectionPoint.NEW] / [InjectionPoint.CAST] / [InjectionPoint.INSTANCEOF] / [InjectionPoint.JUMP] /
 * [InjectionPoint.SWITCH] / [InjectionPoint.CONSTANT] / [InjectionPoint.ARRAY_LENGTH] / [InjectionPoint.THROW] 对象创建、类型转换、类型判断、跳转、switch、常量、裸数组长度与抛异常指令点注入、
 * [Redirect] 的方法调用、构造器调用、NEW 构造表达式、字段读取、字段写入、数组元素访问、数组长度、局部变量读取、局部变量待写入值、类型转换、类型判断、条件跳转、switch selector、常量加载与抛异常点重定向，
 * [ModifyArg] / [ModifyArgs] 的
 * [InjectionPoint.INVOKE] 方法、构造器或 `invokedynamic` 调用点参数修改，[ModifyReceiver] 的 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD] 与
 * [InjectionPoint.FIELD_ASSIGN] receiver 改写，
 * [WrapOperation] 的 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN]、
 * [InjectionPoint.NEW]、[InjectionPoint.CAST]、[InjectionPoint.INSTANCEOF]、[InjectionPoint.LOAD]、[InjectionPoint.STORE]、[InjectionPoint.JUMP]、
 * [InjectionPoint.SWITCH]、[InjectionPoint.CONSTANT]、[InjectionPoint.ARRAY_LENGTH] 与 [InjectionPoint.THROW] 操作包裹、
 * [WrapWithCondition] 的 [InjectionPoint.INVOKE]、[InjectionPoint.INVOKE_ASSIGN]、[InjectionPoint.FIELD]、
 * [InjectionPoint.FIELD_ASSIGN]、[InjectionPoint.LOAD]、[InjectionPoint.STORE]、[InjectionPoint.NEW]、
 * [InjectionPoint.CAST]、[InjectionPoint.INSTANCEOF]、[InjectionPoint.CONSTANT]、[InjectionPoint.JUMP]、
 * [InjectionPoint.SWITCH]、[InjectionPoint.ARRAY_LENGTH] 与 [InjectionPoint.THROW] 条件包裹，
 * [ModifyExpressionValue] 的 [InjectionPoint.INVOKE] / [InjectionPoint.INVOKE_ASSIGN] 调用返回、
 * [InjectionPoint.FIELD] 字段读取、[InjectionPoint.FIELD_ASSIGN] 字段写入值、数组读取、数组写入值、数组字段长度、[InjectionPoint.ARRAY_LENGTH] 裸数组长度、[InjectionPoint.NEW]、[InjectionPoint.CAST]、
 * [InjectionPoint.INSTANCEOF]、[InjectionPoint.LOAD]、[InjectionPoint.STORE]、[InjectionPoint.JUMP]、[InjectionPoint.SWITCH]、[InjectionPoint.CONSTANT] 与 [InjectionPoint.THROW] 表达式值修改、[ModifyVariable] 的 [InjectionPoint.LOAD] /
 * [InjectionPoint.STORE] 局部变量读写改写、[ModifyReturnValue] 返回值修改，以及 [ModifyConstant] 常量修改
 * 支持 [from] / [to] 为 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或
 * [InjectionPoint.CONSTANT] 的边界；
 * 起始边界之后、结束边界之前的候选点才会参与匹配，边界指令本身不会作为候选注入点。
 * [AsmInject.ordinal] / [Redirect.ordinal] / [ModifyArg.ordinal] / [ModifyArgs.ordinal] /
 * [ModifyReceiver.ordinal] / [WrapOperation.ordinal] / [WrapWithCondition.ordinal] /
 * [ModifyExpressionValue.ordinal] / [ModifyVariable.ordinal] / [ModifyReturnValue.ordinal] /
 * [ModifyConstant.ordinal] 会在切片内重新计数。
 * [InjectionPoint.INVOKE] 边界可匹配普通方法调用、构造器调用或 `invokedynamic` 调用；`invokedynamic` 边界会按
 * bootstrap owner、动态调用名或 bootstrap 方法名，以及动态调用点描述符匹配。字段边界按字段 owner、name
 * 与 descriptor 匹配，其中字段名必填，owner 与 descriptor 可省略；常量边界按常量文本匹配。
 * 默认 [At] 表示未声明边界；一旦显式声明 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、
 * [InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界，
 * [At.target] 必须非空，否则转换阶段会按配置错误失败。
 * 指定的边界未命中时，切片按空范围处理。
 *
 * @param from 起始定位条件
 * @param to 结束定位条件
 * @param id 预留标识
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
annotation class Slice(
    /**
     * 起始边界。
     *
     * 命中该边界后的下一条真实候选指令才会参与匹配；为空时从方法开头开始。
     */
    val from: At = At(),

    /**
     * 结束边界。
     *
     * 命中该边界的指令本身不会参与匹配；为空时匹配到方法末尾。
     */
    val to: At = At(),

    /**
     * 预留切片标识。
     *
     * 当前转换器不使用该字段，保留给未来按名称复用或诊断切片配置。
     */
    val id: String = "",
)
