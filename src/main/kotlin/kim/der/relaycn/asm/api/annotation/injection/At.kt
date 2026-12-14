/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 调用点定位信息。
 *
 * ```kotlin
 * @ModifyArg(method = "run()Ljava/lang/String;", index = 0,
 *     at = At(InjectionPoint.INVOKE, target = "join(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", args = ["ldc=a"]))
 * fun change(value: String) = "changed"
 * ```
 * 位于 [AsmMixin] 类内；At 筛选单个候选操作，[Slice] 则限定搜索区间，之后 ordinal 再筛选匹配序号。
 * 字段的消费方式由外层注解决定，不能把普通指令点的 by 能力套用到调用参数修改器。
 * 行为测试：`FrameworkReliabilityTest.modifyArgAtInvokeArgsLdcFiltersDirectStringCallArgument`、
 * `AnnotationUsageDifferencesTest.unsupportedAtOffsetsFailDuringTransform`。
 *
 * 当前用于精确描述 [InjectionPoint.INVOKE]、[InjectionPoint.INVOKE_ASSIGN]、[InjectionPoint.INVOKE_STRING]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN]、
 * [InjectionPoint.NEW]、[InjectionPoint.CAST]、[InjectionPoint.INSTANCEOF]、[InjectionPoint.JUMP]、[InjectionPoint.SWITCH]、[InjectionPoint.CONSTANT]、[InjectionPoint.ARRAY_LENGTH] 与 [InjectionPoint.THROW] 的匹配目标，
 * 并通过 [shift] 指定在匹配指令前/后插入 handler。普通 [AsmInject] 的
 * [InjectionPoint.FIELD] / [InjectionPoint.FIELD_ASSIGN] / [InjectionPoint.LOAD] /
 * [InjectionPoint.STORE] / [InjectionPoint.CAST] / [InjectionPoint.INSTANCEOF] / [InjectionPoint.JUMP] /
 * [InjectionPoint.SWITCH] / [InjectionPoint.CONSTANT] / [InjectionPoint.ARRAY_LENGTH] / [InjectionPoint.THROW] 还可用 [by]
 * 按真实字节码指令数移动锚点，偏移过程会跳过 label、frame 与 line number 等伪指令。
 *
 * 注意：
 *
 * - INVOKE 目标要求包含方法、构造器或 `invokedynamic` 调用点描述符；owner 可使用 JVM internal name 或 Java binary name，也可省略，省略时只按方法名与描述符匹配。
 *   `invokedynamic` 目标会按 bootstrap owner、动态调用名或 bootstrap 方法名，以及动态调用点描述符匹配。
 * - INVOKE_STRING 目标要求包含 owner 的普通方法调用描述符 `owner.name(desc)` 或 `owner/name(desc)`，
 *   并通过 [args] 中的 `ldc=<string>` 或 `string=<string>`
 *   指定直接字符串常量实参。它只观察调用点，不接收或替换该字符串，不匹配局部变量、拼接字符串、`invokedynamic` 或方法返回值。
 * - [ModifyArg] / [ModifyArgs] / [ModifyReceiver] 的 INVOKE 模式，以及 [Redirect]、[WrapOperation]、[WrapWithCondition] 与
 *   [ModifyExpressionValue] 的调用路径，也可通过 [args] 中唯一的 `ldc=<string>` 或 `string=<string>`
 *   只匹配调用参数直接来自该 `LDC String` 的调用点；该过滤会先于 `ordinal` 与命中数契约生效。
 * - `ldc=` / `string=` 前缀后的文本按业务字面量精确保留，前后空格也参与匹配。
 *   至少一个实参必须在所有可达路径上都直接加载该常量。分支或异常处理合流后同一实参可能取其他值时，该实参不匹配。
 * - FIELD/FIELD_ASSIGN 目标格式为 `Owner.field:Desc`，字段名必填，owner 与 desc 均可省略。
 * - NEW 目标为类型 internal name 或 binary name，例如 `java/lang/StringBuilder` 或 `java.lang.StringBuilder`。
 * - NEW 支持 Slice 缩小候选范围，不支持 AFTER 与 by；REPLACE 仍按匹配前观察插入处理。AFTER 或 by 偏移可能在未初始化对象仍位于栈顶时插入调用，
 *   当前实现会拒绝该配置。
 * - CAST 目标为 `CHECKCAST` 的类型 internal name 或 binary name，例如 `java/lang/String` 或 `java.lang.String`。
 * - INSTANCEOF 目标为 `INSTANCEOF` 的类型 internal name 或 binary name，例如 `java/lang/String` 或 `java.lang.String`。
 * - 普通 JUMP 目标可省略；指定时为跳转操作码名或数字操作码，例如 `IFEQ`、`IF_ICMPGT` 或 `153`。
 *   [ModifyExpressionValue] 的 JUMP 只支持条件跳转，handler 接收并返回 `Boolean` 分支结果；
 *   [WrapWithCondition] 的 JUMP 接收原始 `Boolean` 分支结果，handler 返回 `true` 保留原跳转，返回 `false` 跳过原跳转。
 * - SWITCH 不支持 [target]；普通指令点注入只观察 `tableswitch` / `lookupswitch` 指令位置，
 *   [Redirect] 可直接替换 switch selector，[ModifyExpressionValue] 可保留原指令并改写 selector，
 *   [WrapOperation] 可保留可调用原 selector 的操作句柄；三者都在 switch 前接收并返回 `Int` selector。
 * - ARRAY_LENGTH 不使用 [target] 或 [args]；普通指令点注入只观察裸 `ARRAYLENGTH` 指令位置，
 *   需要读取数组引用、长度值或改写长度结果时应使用 [Redirect]、[WrapOperation]、[WrapWithCondition] 或 [ModifyExpressionValue]。
 * - 普通 CONSTANT 目标可省略；指定时为常量文本。`LDC` 类字面量可写 internal name 或 binary name，方法类型常量写 JVM 方法描述符。
 *   当 [shift] 为 [Shift.REPLACE] 时，handler 返回值会替换原常量加载，handler 不接收原常量值。
 *   [Redirect] 的 CONSTANT 接收原常量值并返回替换值，省略 [target] 时按 handler 首参与返回类型筛选兼容常量。
 * - 普通 THROW 目标可省略；指定时为异常类型 internal name 或 binary name，只匹配 `ATHROW` 前直接构造出的同类型异常。
 *   [Redirect] 的 THROW 接收即将抛出的 [Throwable] 并返回替换后的 [Throwable]，原 `ATHROW` 仍会继续抛出；
 *   [WrapWithCondition] 的 THROW 接收即将抛出的 [Throwable]，handler 返回 `true` 保留原抛出，返回 `false` 跳过原抛出。
 * - 除普通 CONSTANT 外，REPLACE 对指令点注入当前按 BEFORE 处理，不删除原始指令。
 * - [Redirect] 可通过 [InjectionPoint.FIELD] 与 `array=get` / `array=length`
 *   把数组字段目标解释为数组元素读取或数组长度读取，通过 [InjectionPoint.FIELD_ASSIGN] 与 `array=set`
 *   把数组字段目标解释为数组元素写入；
 *   也可通过 [InjectionPoint.ARRAY_LENGTH] 直接替换任意裸 `ARRAYLENGTH`，handler 首参按 `Any` / `Object` 接收数组引用；
 *   也可通过 [InjectionPoint.LOAD] / [InjectionPoint.STORE] 与 `index=N`、`var=N`
 *   或 `name=localName` 重定向指定 JVM 局部变量槽位或 LocalVariableTable 变量名的本次读取值或待写入值。
 * - [WrapOperation] 可通过 [args] 中的 `array=get`、`array=set` 或 `array=length`，
 *   把 [InjectionPoint.FIELD] / [InjectionPoint.FIELD_ASSIGN] 目标解释为数组元素读取、写入或数组长度读取。
 *   也可通过 [InjectionPoint.ARRAY_LENGTH] 直接包裹任意裸 `ARRAYLENGTH`，handler 接收 `Any` / `Object` 数组引用与 [Operation]；
 *   也可通过 [InjectionPoint.LOAD] 与 `index=N`、`var=N` 或 `name=localName`
 *   包裹指定 JVM 局部变量槽位或 LocalVariableTable 变量名的本次读取值，
 *   handler 返回值只替换这一次读取结果，不写回槽位；通过 [InjectionPoint.STORE] 与同样的槽位或名称过滤包裹本次待写入值，
 *   handler 返回值会交给原 `xSTORE` 继续写入槽位。
 * - [WrapWithCondition] 可通过 [InjectionPoint.INVOKE_ASSIGN] 在调用完成后条件保留返回值；
 *   通过 [args] 中的 `array=get` 或 `array=length`，把 [InjectionPoint.FIELD] 目标解释为数组元素读取或数组长度读取；
 *   通过 [InjectionPoint.FIELD_ASSIGN] 与 `array=set` 把数组字段目标解释为数组元素写入；
 *   也可通过 [InjectionPoint.ARRAY_LENGTH] 直接条件保留任意裸 `ARRAYLENGTH` 产生的 `Int` 长度结果；
 *   也可通过 [InjectionPoint.LOAD] / [InjectionPoint.STORE] 与 `index=N`、`var=N` 或 `name=localName`
 *   按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤本次局部变量读取或写入；
 *   [InjectionPoint.NEW]、[InjectionPoint.CAST]、[InjectionPoint.INSTANCEOF]、[InjectionPoint.SWITCH]
 *   分别表示构造结果、类型转换结果、类型判断结果与 switch selector 的条件保留。
 * - [kim.der.relaycn.asm.api.annotation.ModifyExpressionValue] 可通过 [InjectionPoint.FIELD_ASSIGN] 改写字段待写入值；
 *   也可通过 [args] 中的 `array=get` 或 `array=length`，把 [InjectionPoint.FIELD] 目标解释为数组元素读取表达式或数组字段长度表达式，
 *   通过 [InjectionPoint.FIELD_ASSIGN] 与 `array=set` 把数组字段目标解释为数组元素写入前的待写入元素值；
 *   也可通过 [InjectionPoint.ARRAY_LENGTH] 直接改写任意 `ARRAYLENGTH` 指令产生的 `Int` 结果，且不要求数组来自字段读取；
 *   通过 [InjectionPoint.LOAD] 与 `index=N`、`var=N` 或 `name=localName` 改写指定 JVM 局部变量槽位
 *   或 LocalVariableTable 变量名的本次读取表达式值，不写回槽位；
 *   通过 [InjectionPoint.STORE] 与 `index=N`、`var=N` 或 `name=localName` 改写指定 JVM 局部变量槽位
 *   或 LocalVariableTable 变量名的本次待写入表达式值，返回值交给原 `xSTORE` 继续写入。
 * - 普通 [AsmInject] 的 [InjectionPoint.ARRAY_LENGTH] 可观察裸 `ARRAYLENGTH` 指令，不使用 [target] 或 [args]。
 * - 普通 [AsmInject] 的 [InjectionPoint.LOAD] / [InjectionPoint.STORE] 可通过 [args] 中的
 *   `index=N` 或 `var=N` 只匹配指定 JVM 局部变量槽位的读写指令，也可用 `name=localName`
 *   只匹配 LocalVariableTable 作用域内同名变量；缺少调试变量表时名称过滤不会命中。
 *
 * @param value 注入点类型；用于描述当前 [target] 的匹配语义；在 [Slice] 边界中支持 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 与 [InjectionPoint.CONSTANT]
 * @param target 目标方法调用、构造器调用、字符串实参调用点、字段、NEW 类型、CHECKCAST 类型、INSTANCEOF 类型、跳转操作码、常量文本或 THROW 直接构造异常类型签名；[InjectionPoint.ARRAY_LENGTH] 不使用该字段
 * @param shift 注入偏移策略
 * @param by 额外移动的真实字节码指令数；当前普通 [AsmInject] 的 [InjectionPoint.FIELD] /
 * [InjectionPoint.FIELD_ASSIGN] / [InjectionPoint.LOAD] / [InjectionPoint.STORE] /
 * [InjectionPoint.CAST] / [InjectionPoint.INSTANCEOF] / [InjectionPoint.JUMP] / [InjectionPoint.SWITCH] /
 * [InjectionPoint.CONSTANT] / [InjectionPoint.ARRAY_LENGTH] / [InjectionPoint.THROW] / [InjectionPoint.INVOKE_STRING]
 * 支持正负偏移，0 表示不移动；普通 INVOKE、HEAD/TAIL/RETURN、inline 和参数/表达式/重定向类处理器不支持非零值
 * @param args 附加定位参数；当前 [Redirect] 支持 `array=get`、`array=set`、`array=length`，以及
 * [InjectionPoint.LOAD] / [InjectionPoint.STORE] 的 `index=N`、`var=N` 与 `name=localName` 局部变量过滤，
 * [WrapOperation] 支持 `array=get`、`array=set`、`array=length`，以及 [InjectionPoint.LOAD] / [InjectionPoint.STORE] 的 `index=N`、`var=N` 与 `name=localName` 局部变量过滤，
 * [WrapWithCondition] 支持 `array=get`、`array=length`、`array=set`，以及 [InjectionPoint.LOAD] /
 * [InjectionPoint.STORE] 的 `index=N`、`var=N` 与 `name=localName` 局部变量过滤，
 * [ModifyExpressionValue] 支持 `array=get`、`array=set`、`array=length`，以及 [InjectionPoint.LOAD] /
 * [InjectionPoint.STORE] 的 `index=N`、`var=N` 与 `name=localName` 局部变量过滤，
 * 其中 `array=get` / `array=length` 需配合 [InjectionPoint.FIELD]，`array=set` 需配合
 * [InjectionPoint.FIELD_ASSIGN]；[InjectionPoint.ARRAY_LENGTH] 不需要附加参数；普通 [AsmInject] 的 ARRAY_LENGTH 不使用附加参数，
 * 普通 [AsmInject] 的 LOAD/STORE 支持 `index=N`、`var=N` 与 `name=localName`，
 * 普通 [AsmInject] 的 [InjectionPoint.INVOKE_STRING] 以及 [ModifyArg] / [ModifyArgs] / [ModifyReceiver] /
 * [Redirect] / [WrapOperation] / [WrapWithCondition] / [ModifyExpressionValue] 的调用路径支持 `ldc=<string>` 或
 * `string=<string>` 直接字符串实参过滤
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
annotation class At(
    /**
     * 当前定位对象对应的注入点类型。
     *
     * 在 [Slice] 边界中支持 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 与
     * [InjectionPoint.CONSTANT]，显式边界必须提供非空目标，字段边界还必须包含字段名。
     */
    val value: InjectionPoint = InjectionPoint.HEAD,

    /**
     * 目标指令签名或过滤文本。
     *
     * 具体格式由 [value] 决定；部分注入点允许为空并按 handler 签名或候选类型推断。
     */
    val target: String = "",

    /**
     * 相对匹配指令的插入或替换策略。
     */
    val shift: Shift = Shift.BEFORE,

    /**
     * 在 [shift] 选定锚点基础上的真实指令偏移量。
     *
     * 偏移会跳过 label、frame 与 line number 等伪指令；实际定位处理器不支持该能力时会在转换阶段拒绝。
     * [ModifyReturnValue.at] 为未消费的预留元数据；[Slice] 边界不使用本字段移动锚点。
     */
    val by: Int = 0,

    /**
     * 附加定位参数。
     *
     * 典型值包括 `array=get`、`array=set`、`array=length`、`index=N`、`var=N`、`name=localName`、
     * `ldc=<string>` 或 `string=<string>`；字符串过滤值会保留 `=` 后的完整文本。
     */
    val args: Array<String> = [],
)
