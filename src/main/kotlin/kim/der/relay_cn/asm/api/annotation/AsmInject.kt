/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relay_cn.asm.api.annotation

/**
 * 方法注入注解。
 *
 * ```kotlin
 * @AsmInject(method = "run()Ljava/lang/String;", target = InjectionPoint.RETURN, cancellable = true)
 * fun change(callback: CallbackInfo) { callback.setReturnValue("changed") }
 * ```
 * 位于 [AsmMixin] handler 中。普通 RETURN handler 返回值会被丢弃；在此改目标返回值需使用 CallbackInfo，
 * 或改用直接消费 handler 返回值的 [ModifyReturnValue]。inline 模式复制方法体，普通模式调用 Mixin。
 * 行为测试：`AnnotationUsageDifferencesTest.callAnnotationsHaveDifferentSideEffects`、
 * `MemberMappingContractTest.ordinaryHandlerRetainsMixinState`。
 *
 * 用于标记某个 ASM 方法需要在目标方法的指定位置执行（或将其字节码内联到目标方法中）。
 * 该注解的语义参考 Mixin 的 `@Inject`，但具体支持范围以当前转换器实现为准。
 *
 * ## 取消与返回值
 *
 * - 当 HEAD、TAIL 或普通 INVOKE/INVOKE_ASSIGN 的 BEFORE/AFTER 注入声明 [cancellable] 为 `true`，
 *   且第一个参数为 [CallbackInfo] 时，可在注入方法内通过 [CallbackInfo.cancel] 标记取消并提前返回。
 *   对非 `void` 目标方法，也可调用 [CallbackInfo.setReturnValue] 设置返回值并自动标记取消。
 * - 未声明可取消的回调调用 [CallbackInfo.cancel] 会抛出 [IllegalStateException]，用于尽早发现错误配置。
 * - RETURN 与非 `void` TAIL 注入会在 handler 调用前把原始返回值预置到 [CallbackInfo]，
 *   handler 修改后的回调返回值会写回当前返回点。
 *
 * ## Handler 参数
 *
 * - 普通 `@AsmInject`（HEAD / TAIL / RETURN 与多数指令点观察注入）的参数顺序为：
 *   可选的 [CallbackInfo] → 可选的目标类 `this` → 目标方法参数前缀。
 *   `CallbackInfo` 必须位于第一位；把它放在末尾会导致参数映射失败或拿到错误值。
 *   支持局部捕获的注入点允许 [Local] 参数穿插在目标参数前缀之前或之间；Local 不消耗目标参数的位置，
 *   其后的未标注参数继续依次匹配目标方法参数。具体示例见 [Local]。
 * - HEAD、TAIL、RETURN 与普通指令点注入可在 [CallbackInfo] 后按顺序接收目标方法参数前缀。
 * - [InjectionPoint.TAIL]、[InjectionPoint.RETURN] 与普通指令点注入可在 [CallbackInfo] 后用 [Local]
 *   标记 handler 参数，只读捕获当前注入锚点可见的 LocalVariableTable 局部变量；
 *   缺少匹配局部变量、类型不兼容或名称不唯一时会在转换阶段失败。
 * - INVOKE 的 BEFORE/AFTER 与 INVOKE_ASSIGN 注入会先接收匹配普通方法调用、构造器调用或 `invokedynamic`
 *   调用点的方法参数前缀，再继续接收目标方法参数前缀；引用或数组参数
 *   可用原值类型的父类、接口、`Any` 或 `Object` 接收，基础类型仍需精确匹配。实例调用的 receiver 会被框架保存和恢复，
 *   但不会作为普通 handler 参数传入；`invokedynamic` 没有 receiver。INVOKE_ASSIGN 默认在调用完成后插入；
 *   需要调用前注入时使用 INVOKE。
 * - INVOKE 的 REPLACE 注入按替换原调用处理，handler 参数对应原调用参数，返回值需要与原调用返回类型兼容；
 *   `invokedynamic` 调用点按动态调用点描述符中的参数与返回值处理。
 * - 普通 CONSTANT 的 REPLACE 注入会用 handler 返回值替换原常量加载；其他普通指令点注入不会替换原始指令。
 * - HEAD、TAIL、RETURN、INVOKE BEFORE/AFTER、INVOKE_ASSIGN 与普通非替换指令点注入的 handler 返回值不参与目标方法结果，会在调用后丢弃。
 *
 * ## 命中数契约
 *
 * - 默认要求至少命中 1 个注入点，以便目标方法或指令点漂移时快速失败。
 * - [require] 大于 0 时作为最小命中数；实际命中数不足会在转换阶段失败。
 * - [allow] 大于等于 0 时作为最大命中数；实际命中数超出会在转换阶段失败。
 * - [expect] 设置为非默认值时作为期望命中数；不一致时输出警告，但不阻断转换。
 *
 * [method] 为空时，框架会按 handler 名称、注入点和 handler 签名兼容规则匹配唯一同名目标方法。
 * 多个兼容重载需要显式指定 [method]。
 *
 * @param method 目标方法签名，格式：`方法名(参数类型)返回类型`，例如 `"methodName(Ljava/lang/String;)V"`；为空时按 handler 名称和注入点兼容性推断唯一同名目标方法
 * @param target 注入点类型；普通注入支持 HEAD/TAIL/RETURN/INVOKE/INVOKE_ASSIGN/INVOKE_STRING/FIELD/FIELD_ASSIGN/LOAD/STORE/NEW/CAST/INSTANCEOF/JUMP/SWITCH/CONSTANT/THROW/ARRAY_LENGTH
 * @param cancellable 是否声明该注入点允许取消；当前 HEAD、TAIL 与普通 INVOKE/INVOKE_ASSIGN 的 BEFORE/AFTER
 * 注入会据此允许 [CallbackInfo.cancel] 或 [CallbackInfo.setReturnValue] 触发提前返回分支
 * @param require 最小命中数；大于 0 时实际命中数必须不少于该值
 * @param at 当 [target] 为 INVOKE/INVOKE_ASSIGN/INVOKE_STRING/FIELD/FIELD_ASSIGN/LOAD/STORE/NEW/CAST/INSTANCEOF/JUMP/SWITCH/CONSTANT/ARRAY_LENGTH/THROW 时用于描述具体指令点；
 * 核心字段为 [At.target] 与 [At.shift]；普通 LOAD/STORE 可通过 [At.args] 中的 `index=N`
 * 或 `var=N` 按 JVM 局部变量槽位过滤，也可用 `name=localName` 按 LocalVariableTable 中的变量名过滤；
 * 普通 INVOKE_STRING 需要在 [At.target] 写 `owner.name(desc)` 或 `owner/name(desc)`，
 * 并通过 [At.args] 中的 `ldc=<string>` 或 `string=<string>` 过滤直接字符串常量实参
 * @param ordinal 匹配点序号；-1 表示处理全部匹配点，0 及以上表示只处理第 N 个匹配点（当前对 RETURN/INVOKE/INVOKE_ASSIGN 与指令点注入生效）
 * @param slice 切片范围；当前普通 [InjectionPoint.INVOKE] / [InjectionPoint.INVOKE_ASSIGN] 注入、普通 [InjectionPoint.FIELD] /
 * [InjectionPoint.FIELD_ASSIGN] 字段读写指令点注入、普通 [InjectionPoint.INVOKE_STRING] 字符串实参调用点注入、普通 [InjectionPoint.LOAD] /
 * [InjectionPoint.STORE] 局部变量读写指令点注入，以及普通 [InjectionPoint.NEW] /
 * [InjectionPoint.CAST] / [InjectionPoint.INSTANCEOF] / [InjectionPoint.JUMP] / [InjectionPoint.SWITCH] /
 * [InjectionPoint.CONSTANT] / [InjectionPoint.ARRAY_LENGTH] / [InjectionPoint.THROW] 对象创建、类型转换、类型判断、跳转、switch、常量、裸数组长度与抛异常指令点注入支持用 [Slice.from] / [Slice.to] 的
 * [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界缩小查找范围
 * @param allow 最大命中数；大于等于 0 时实际命中数不能超过该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param inline 是否内联代码；为 true 时将直接把 ASM 方法的字节码插入到目标方法中，而不是生成方法调用；
 * 普通 try/catch 异常表会随 handler 方法体一起复制，异常范围只覆盖内联的 handler 指令；
 * [AddField] / [Shadow] 的直接成员引用会绑定到目标类，具体字段和 Kotlin 属性边界见 [AddField]
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class AsmInject(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称、注入点类型与签名兼容性推断唯一同名目标方法。
     */
    val method: String = "",

    /**
     * 普通注入使用的目标注入点。
     *
     * HEAD、TAIL 与 RETURN 不需要 [at]；其他指令点需要通过 [at] 描述更具体的匹配条件。
     */
    val target: InjectionPoint = InjectionPoint.HEAD,

    /**
     * 是否允许 handler 通过 [CallbackInfo] 取消后续执行。
     *
     * 当前取消语义由 HEAD、TAIL 与普通 INVOKE/INVOKE_ASSIGN 的 BEFORE/AFTER 注入消费；
     * 未声明可取消时调用 [CallbackInfo.cancel] 会失败。
     */
    val cancellable: Boolean = false,

    /**
     * 最小命中数。
     *
     * 大于 0 时覆盖默认的至少一次命中要求，实际命中数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 指令级定位信息。
     *
     * 当 [target] 不是 HEAD、TAIL 或 RETURN 时，用于描述目标指令、插入位置和附加过滤参数。
     */
    val at: At = At(),

    /**
     * 匹配点序号过滤。
     *
     * `-1` 表示处理所有匹配点；`0` 及以上表示只处理切片内重新计数后的第 N 个匹配点。
     */
    val ordinal: Int = -1,

    /**
     * 指令查找切片。
     *
     * 只在支持切片的注入点上生效，候选点会限制在 [Slice.from] 之后、[Slice.to] 之前。
     */
    val slice: Slice = Slice(),

    /**
     * 最大命中数。
     *
     * 大于等于 0 时实际命中数不能超过该值，适合防止目标字节码新增重复候选点后误注入。
     */
    val allow: Int = -1,

    /**
     * 期望命中数。
     *
     * 非默认值且实际命中数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 是否内联 handler 字节码。
     *
     * 开启后转换器复制 handler 方法体到目标方法，而不是生成一次普通方法调用。
     * handler 内部的普通 try/catch 会同步复制；异常处理范围只覆盖内联 handler 自身指令。
     * [AddField] / [Shadow] 字段的直接读写指令及 [Shadow] / [Copy] 方法调用会绑定到目标成员。
     * 普通 class 的实例 handler 内联到实例目标时，直接字段访问使用目标 this；关闭内联时
     * handler 的 this 仍是 Mixin 实例。字段初始值不会复制，Kotlin 属性访问边界见 [AddField]。
     * 例如普通 class 中声明 `@JvmField @Shadow var count = 0`，在无参 HEAD handler 中执行 `count++`：
     * `inline = true` 才会让直接字段指令修改目标 count；普通 handler 仍修改 Mixin 自己的 count。
     * 接收目标 this 参数不会改变 handler 自身的 this，也不会自动改写 Kotlin 属性访问器或反射调用。
     * 示例与精确状态断言见 `TestMixin.testAccessorShadowCombined`；测试应检查实际字段变化，不能只断言返回非空。
     */
    val inline: Boolean = false,
)

/**
 * 注入点枚举。
 *
 * 用于描述代码注入的位置。普通注入支持 [HEAD]、[TAIL]、[RETURN]、[INVOKE]、[INVOKE_ASSIGN]、[FIELD]、
 * [INVOKE_STRING]、[FIELD_ASSIGN]、[LOAD]、[STORE]、[NEW]、[CAST]、[INSTANCEOF]、[JUMP]、[SWITCH]、[CONSTANT]、[THROW] 与 [ARRAY_LENGTH]。
 * [kim.der.relay_cn.asm.api.annotation.ModifyExpressionValue] 可通过 [FIELD_ASSIGN] 改写字段待写入值，也可配合数组字段目标改写数组读取、数组写入或数组长度表达式，通过 [LOAD] 改写局部变量读取表达式值，通过 [STORE] 改写局部变量待写入表达式值，通过 [INSTANCEOF] 改写类型判断结果，通过 [JUMP] 改写条件跳转分支结果，通过 [SWITCH] 改写 `tableswitch` / `lookupswitch` selector，
 * 通过 [CONSTANT] 改写常量表达式，通过 [ARRAY_LENGTH] 直接改写任意 `ARRAYLENGTH` 产生的 `Int` 长度结果；
 * 普通 [AsmInject] 可通过 [ARRAY_LENGTH] 观察裸 `ARRAYLENGTH` 指令；[Redirect]、[WrapOperation] 与 [WrapWithCondition]
 * 也可通过 [ARRAY_LENGTH] 直接替换、包裹或条件保留裸 `ARRAYLENGTH`，
 * 也可通过 [THROW] 改写即将抛出的异常。
 * [INVOKE_STRING] 只匹配目标方法调用实参中的直接 `LDC String`，不会追踪局部变量、字符串拼接或方法返回值。
 * [ModifyArg]、[ModifyArgs]、[ModifyReceiver]、[Redirect]、[WrapOperation]、[WrapWithCondition] 与 [ModifyExpressionValue] 的调用路径也可复用
 * `ldc=<string>` 或 `string=<string>` 过滤直接字符串实参候选。
 * 其中大部分指令点注入会在匹配指令前后插入 handler，不会自动传递栈顶操作数或局部变量值；
 * [InjectionPoint.TAIL]、[InjectionPoint.RETURN] 与普通指令点注入的 handler
 * 可通过显式 [Local] 参数只读捕获当前作用域内的局部变量。
 * [CONSTANT] 搭配 [Shift.REPLACE] 时可用 handler 返回值替换原常量加载。
 * 普通 [AsmInject] 的 [STORE] 只表示 `xSTORE` 指令位置；
 * [kim.der.relay_cn.asm.api.annotation.ModifyExpressionValue]、[Redirect]、[WrapOperation] 与 [WrapWithCondition] 的 [STORE] 表示 `xSTORE` 消费前的待写入值；
 * [ModifyVariable] 的 [STORE] 表示 `xSTORE` 已写入槽位后，再读取同一槽位、调用 handler 并写回。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
enum class InjectionPoint {
    /** 方法开头 */
    HEAD,

    /** 方法结尾（所有 RETURN 之前） */
    TAIL,

    /** 返回前（每个 RETURN 之前） */
    RETURN,

    /** 方法调用前 */
    INVOKE,

    /** 方法调用后 */
    INVOKE_ASSIGN,

    /** 带直接字符串常量实参的方法调用前 */
    INVOKE_STRING,

    /** 字段访问前 */
    FIELD,

    /** 字段赋值前 */
    FIELD_ASSIGN,

    /** 局部变量读取前 */
    LOAD,

    /** 局部变量写入相关指令点 */
    STORE,

    /** NEW 操作前 */
    NEW,

    /** 类型转换后 */
    CAST,

    /** instanceof 判断指令 */
    INSTANCEOF,

    /** 跳转指令 */
    JUMP,

    /** switch 选择值 */
    SWITCH,

    /** 常量表达式 */
    CONSTANT,

    /** 抛出异常前 */
    THROW,

    /** 数组长度结果 */
    ARRAY_LENGTH,
}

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
 * - [kim.der.relay_cn.asm.api.annotation.ModifyExpressionValue] 可通过 [InjectionPoint.FIELD_ASSIGN] 改写字段待写入值；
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

/**
 * 注入偏移策略。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
enum class Shift {
    /** 在目标之前 */
    BEFORE,

    /** 在目标之后 */
    AFTER,

    /** 替换目标 */
    REPLACE,
}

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

