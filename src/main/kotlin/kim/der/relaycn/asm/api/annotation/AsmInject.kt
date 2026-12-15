/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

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
 * - 非内联调用可用 [Argument]、[This]、[AllArguments] 显式读取目标方法参数或实例；它们不消耗未标注参数位置。
 *   [Origin] 将外围目标方法签名作为字符串传入，适合多目标共用日志，亦不消耗未标注参数位置。
 *   [FieldValue] 读取目标类自身声明的字段当前值，适合迁移仅用于观察字段的 Shadow + inline handler。
 *   INVOKE BEFORE/AFTER 中显式绑定读取外围方法参数，未标注参数继续先匹配调用参数，再匹配目标方法参数。
 *   INVOKE REPLACE、inline 与专用 Modify/Redirect/Wrap handler 不支持这些绑定。
 * - HEAD、TAIL、RETURN 与普通指令点注入可在 [CallbackInfo] 后按顺序接收目标方法参数前缀。
 * - [InjectionPoint.TAIL]、[InjectionPoint.RETURN] 与普通指令点注入可在 [CallbackInfo] 后用 [Local]
 *   标记 handler 参数，只读捕获当前注入锚点可见的 LocalVariableTable 局部变量；
 *   省略名称与槽位时按精确 JVM 类型捕获唯一变量，同类型候选可用 [Local.ordinal] 选择；
 *   缺少匹配局部变量、类型不兼容或候选不唯一时会在转换阶段失败。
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
 * 显式绑定同时校验候选的实际读取槽位；不兼容候选被跳过，绑定声明本身的错误仍会报出。
 * 多个兼容重载需要显式指定 [method]。
 *
 * ## 异常出口
 *
 * [InjectionPoint.EXCEPTION_EXIT] 在原 catch/finally 执行后观察逸出异常，包含被调用方法与 JVM 隐式异常。
 * 使用 [Thrown] 接收 Throwable，handler 结束后重抛原对象；内部已处理的异常不触发。
 * 参数和 this 读取方法入口保存的值，避免异常合流读取被复用的局部槽。每个目标方法计作一次命中。
 * 不支持构造方法、inline、cancellable、非默认 at/slice/ordinal 或 [Local]，错误配置在转换时失败。
 * 回调失败正常传播；多个出口按应用顺序嵌套，后应用的出口也能观察之前回调的失败。
 * 每个异常出口包裹该 Mixin 应用至此的当前方法体。后应用的 HEAD 位于先前出口的快照和保护区之前，
 * 其中抛出的异常不由先前出口观察，入口参数改写也先于该出口采样。
 *
 * @param method 目标方法签名，格式：`方法名(参数类型)返回类型`，例如 `"methodName(Ljava/lang/String;)V"`；为空时按 handler 名称和注入点兼容性推断唯一同名目标方法
 * @param target 注入点类型；支持 HEAD/TAIL/RETURN/EXCEPTION_EXIT，以及 INVOKE/INVOKE_ASSIGN/INVOKE_STRING、
 * FIELD/FIELD_ASSIGN/LOAD/STORE/NEW/CAST/INSTANCEOF/JUMP/SWITCH/CONSTANT/THROW/ARRAY_LENGTH 指令点
 * @param cancellable 是否声明该注入点允许取消；当前 HEAD、TAIL 与普通 INVOKE/INVOKE_ASSIGN 的 BEFORE/AFTER
 * 注入会据此允许 [CallbackInfo.cancel] 或 [CallbackInfo.setReturnValue] 触发提前返回分支
 * @param require 最小命中数；大于 0 时实际命中数必须不少于该值
 * @param at 当 [target] 为 INVOKE/INVOKE_ASSIGN/INVOKE_STRING/FIELD/FIELD_ASSIGN/LOAD/STORE/NEW/CAST/INSTANCEOF/JUMP/SWITCH/CONSTANT/ARRAY_LENGTH/THROW 时用于描述具体指令点；
 * 核心字段为 [At.target] 与 [At.shift]；普通 LOAD/STORE 可通过 [At.args] 中的 `index=N`
 * 或 `var=N` 按 JVM 局部变量槽位过滤，也可用 `name=localName` 按 LocalVariableTable 中的变量名过滤；
 * 普通 INVOKE_STRING 需要在 [At.target] 写 `owner.name(desc)` 或 `owner/name(desc)`，
 * 并通过 [At.args] 中的 `ldc=<string>` 或 `string=<string>` 过滤直接字符串常量实参；EXCEPTION_EXIT 要求保持默认值
 * @param ordinal 匹配点序号；-1 表示处理全部匹配点，0 及以上表示只处理第 N 个匹配点（当前对 RETURN，包括 inline RETURN，以及普通 INVOKE/INVOKE_ASSIGN 与指令点注入生效）
 * @param slice 切片范围；当前普通 [InjectionPoint.INVOKE] / [InjectionPoint.INVOKE_ASSIGN] 注入、普通 [InjectionPoint.FIELD] /
 * [InjectionPoint.FIELD_ASSIGN] 字段读写指令点注入、普通 [InjectionPoint.INVOKE_STRING] 字符串实参调用点注入、普通 [InjectionPoint.LOAD] /
 * [InjectionPoint.STORE] 局部变量读写指令点注入，以及普通 [InjectionPoint.NEW] /
 * [InjectionPoint.CAST] / [InjectionPoint.INSTANCEOF] / [InjectionPoint.JUMP] / [InjectionPoint.SWITCH] /
 * [InjectionPoint.CONSTANT] / [InjectionPoint.ARRAY_LENGTH] / [InjectionPoint.THROW] 对象创建、类型转换、类型判断、跳转、switch、常量、裸数组长度与抛异常指令点注入支持用 [Slice.from] / [Slice.to] 的
 * [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界缩小查找范围
 * @param allow 最大命中数；大于等于 0 时实际命中数不能超过该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param inline 是否内联代码；为 true 时将直接把 ASM 方法的字节码插入到目标方法中，而不是生成方法调用；
 * 仅支持 HEAD/TAIL/RETURN，其他注入点会在转换阶段失败；inline RETURN 支持 [ordinal] 筛选并按实际插入点校验命中数；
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
     * HEAD、TAIL 与 RETURN 不需要 [at]；EXCEPTION_EXIT 要求保持默认值，其他指令点可用它描述匹配条件。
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
     * 指令点用它描述目标指令、插入位置和附加过滤参数；EXCEPTION_EXIT 要求保持默认值。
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
     * 仅支持 HEAD、TAIL、RETURN；其他注入点在目标推断与类改写之前失败，不会退回 HEAD。
     * RETURN 按字节码返回指令顺序应用 [ordinal]（从 0 开始），不按运行时执行次数计数；
     * 越界视为零命中；显式指定 [method] 时交给 [require]、[allow] 与 [Group] 校验，
     * 省略 [method] 时自动推断会排除零命中候选。
     * handler 实际访问的形参按序号与目标形参共享槽位。基本类型必须相同，引用只读时可用父类或接口接收。
     * 写回形参（包括自增）要求两端声明类型相同，目标代码会看到修改后的值。
     * RETURN 和 TAIL 读取当前值，若选中出口的槽位已被复用为不兼容类型，转换会失败。
     * 静态目标没有实例，只有具备公开静态同类型 `INSTANCE` 的单例 handler 才能在其中读取自身 `this`。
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
