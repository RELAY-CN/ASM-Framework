/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relay_cn.asm.api.annotation

/**
 * ASM Mixin 声明注解。
 *
 * ```kotlin
 * @AsmMixin("example/Target", priority = 2000)
 * object TargetMixin
 * ```
 * 先注册 Mixin 再转换目标类；这是规则容器，不会自行改变方法。优先级越高越先执行，
 * 后执行的 [Overwrite] 仍可能覆盖前一次结果。行为测试：
 * `FrameworkReliabilityTest.registryOrdersExactMixinsByPriorityBeforeRegistrationOrder`。
 *
 * 用于标记某个 ASM 类需要应用到一个或多个目标类上。
 * 目标类名称使用 JVM internal name（例如 `"com/example/Target"`），并由注册器用于建立“目标类 -> ASM 列表”的索引。
 * 当同一目标类匹配多个 Mixin 时，[priority] 用于控制同一匹配来源内的应用顺序。
 * Kotlin 属性标记要落在 JVM 实际消费的位置：字段注解可用 `@field:Shadow` / `@field:AddField`，
 * 复制体需要直接访问字段时用 `@JvmField`；访问器桥接则在普通函数上使用 [Accessor]。
 * `object` handler 可供运行期调用，但其字段通常是静态状态；目标实例新增状态应放在普通 Mixin class 中。
 * 完整的注解用途、运行命令与可浏览 class 产物见项目 `src/test/ANNOTATION_USAGE.md`。
 *
 * @param value 单目标类 internal name；为空时可使用 [targets]
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @param targets 多目标类 internal name 列表
 * @param priority 应用优先级；数值越高越先应用，同优先级保持注册顺序
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class AsmMixin(
    /**
     * 单个目标类 internal name。
     *
     * 为空时使用 [targets]；两者都为空时注册器会跳过该 Mixin 类。
     */
    val value: String = "",

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,

    /**
     * 多个目标类 internal name。
     *
     * 适合同一个 Mixin 需要应用到一组结构兼容目标类的场景。
     */
    val targets: Array<String> = [],

    /**
     * Mixin 应用优先级。
     *
     * 默认值与常见 Mixin 风格保持一致。同一匹配来源内数值越高越先应用；
     * 数值相同时保持注册顺序，路径匹配来源仍整体先于精确目标来源。
     */
    val priority: Int = 1000,
)

/**
 * 注入处理器分组注解。
 *
 * ```kotlin
 * @Group(name = "version", min = 1, max = 1)
 * @ModifyConstant(method = "version()Ljava/lang/String;", constant = "old")
 * fun oldVersion(value: String) = "patched"
 * @Group(name = "version", min = 1, max = 1)
 * @ModifyConstant(method = "version()Ljava/lang/String;", constant = "new")
 * fun newVersion(value: String) = "patched"
 * ```
 * 以上成员放在同一个 [AsmMixin] 中。目标 `version()` 必须存在，组允许其中一种常量候选缺失。
 * 可执行对照：`AnnotationUsageDifferencesTest.groupAcceptsMissingConstantCandidate`、
 * `groupDoesNotMakeModifyConstantTargetMethodOptional`。
 * 行为测试：`FrameworkReliabilityTest.GroupInjectionCountScenarios.groupedModifyConstantAllowsFallbackCandidate`。
 *
 * 用于把同一个 Mixin 类中的多个注入、修改或重定向处理器合并为一个命中数契约。
 * 典型场景是多版本目标字节码适配：不同游戏版本可能只有其中一个候选处理器能命中，
 * 单个处理器允许 0 命中，但整个分组必须至少命中 [min] 次。
 *
 * ## 使用边界
 *
 * - [name] 必须非空白，同一个 Mixin 类内相同名称的分组会累计实际命中数。
 * - 未分组处理器仍保持原有默认契约：普通处理器默认至少命中一次。
 * - 分组处理器默认允许单个成员 0 命中，但不普遍放宽目标方法解析；例如 [ModifyConstant] 的目标方法仍必须存在。
 *   [WrapMethod] 对显式缺失方法专门按 0 命中参与组级累计。如果处理器自身显式配置 `require`、`allow` 或 `expect`，
 *   该处理器仍会先执行自身命中数校验。
 * - 同一分组内所有处理器的 [min]、[max] 与 [expect] 必须保持一致；[min] 与 [max] 必须非负，
 *   [min] 不得大于 [max]，[expect] 不得小于 `-1`，违反时转换阶段失败。
 * - [expect] 只输出警告，不阻断转换；[min] 与 [max] 会在转换阶段失败。
 *
 * @param name 分组名称；同名处理器共享同一个命中数契约
 * @param min 分组最小命中数；实际总命中数不足时转换失败
 * @param max 分组最大命中数；实际总命中数超过时转换失败
 * @param expect 分组期望命中数；非负且不一致时只输出警告
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Group(
    /**
     * 分组名称。
     *
     * 名称用于在同一个 Mixin 类内合并多个处理器的实际命中数，不能为空白。
     */
    val name: String,

    /**
     * 分组最小命中数。
     *
     * 默认至少需要同组任一候选命中一次，适合多版本二选一补丁；该值必须非负。
     */
    val min: Int = 1,

    /**
     * 分组最大命中数。
     *
     * 默认不限制最大命中数；可设为 `1` 表示多个候选中只允许一个命中，且不得小于 [min]。
     */
    val max: Int = Int.MAX_VALUE,

    /**
     * 分组期望命中数。
     *
     * `-1` 表示不检查；非负且实际命中数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = -1,
)

/**
 * 添加接口注解。
 *
 * ```kotlin
 * @AsmMixin("example/Target")
 * @AddInterface("java/lang/Runnable")
 * object RunnableMixin // 目标类已具有 public void run()
 * ```
 * [Copy] 可补方法实现，本注解只建立接口关系；[RemoveInterface] 只移除该关系。
 * 行为测试：`AnnotationUsageDifferencesTest.interfaceDeclarationsDoNotCreateOrDeleteImplementation`。
 *
 * 用于为目标类追加一个或多个接口 internal name。该注解只修改 classfile 的接口声明列表，
 * 不会自动生成接口方法实现；调用方必须通过 [Overwrite]、[Copy] 或目标类已有方法保证接口契约可满足。
 *
 * ## 使用边界
 *
 * - [value] 与 [interfaces] 均为空时不会产生改写。
 * - 接口名会先去除首尾空白，空白接口名会在转换阶段失败。
 * - 接口名可使用 JVM internal name（如 `java/io/Closeable`）或 Java binary name（如 `java.io.Closeable`），转换时会统一为 internal name。
 * - 已存在的接口会被跳过，不会重复写入 [org.objectweb.asm.tree.ClassNode.interfaces]。
 *
 * @param value 单个接口名；为空时可使用 [interfaces]
 * @param interfaces 多个接口名
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class AddInterface(
    /**
     * 单个待添加接口名。
     *
     * 可写 JVM internal name 或 Java binary name；为空时使用 [interfaces]。
     */
    val value: String = "",

    /**
     * 多个待添加接口名。
     *
     * 已存在于目标类接口列表中的接口会被跳过。
     */
    val interfaces: Array<String> = [],

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)

/**
 * 移除接口注解。
 *
 * ```kotlin
 * @AsmMixin("example/Target")
 * @RemoveInterface("java/lang/Runnable")
 * object RemoveRunnableMixin
 * ```
 * 与 [RemoveMethod] 不同，目标的 `run()` 仍可调用，但对象不再因这条声明成为 `Runnable`。
 * 行为测试：`AnnotationUsageDifferencesTest.interfaceDeclarationsDoNotCreateOrDeleteImplementation`。
 *
 * 用于从目标类声明中移除一个或多个接口 internal name。该注解只改写 classfile 的接口声明列表，
 * 不会删除目标类中已经存在的方法实现，也不会检查外部代码是否仍按被移除接口使用该类。
 *
 * ## 使用边界
 *
 * - [value] 与 [interfaces] 均为空时不会产生改写。
 * - 接口名会先去除首尾空白，空白接口名会在转换阶段失败。
 * - 接口名可使用 JVM internal name（如 `java/lang/Runnable`）或 Java binary name（如 `java.lang.Runnable`），转换时会统一为 internal name。
 * - 目标类未声明的接口会被跳过，不会视为转换失败。
 *
 * @param value 单个接口名；为空时可使用 [interfaces]
 * @param interfaces 多个接口名
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class RemoveInterface(
    /**
     * 单个待移除接口名。
     *
     * 可写 JVM internal name 或 Java binary name；为空时使用 [interfaces]。
     */
    val value: String = "",

    /**
     * 多个待移除接口名。
     *
     * 目标类未声明的接口会被跳过，不会使转换失败。
     */
    val interfaces: Array<String> = [],

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)

/**
 * 全方法替换注解。
 *
 * ```kotlin
 * @AsmMixin("example/Target")
 * @ReplaceAllMethods
 * object DefaultsMixin
 * ```
 * 与 [Overwrite] 的单方法覆盖不同，本注解批量替换普通方法；即使只有构造器，类和字段标志修改仍会生效。
 * 行为测试：`AnnotationUsageDifferencesTest.replaceAllWritesStructuralChangesWithoutOrdinaryMethods`、
 * `FrameworkReliabilityTest.overwriteCanReplaceMethodAfterReplaceAllMethodsInSameMixin`。
 *
 * 用于将目标类的所有普通方法体替换为调用内部 `DefaultReturnValueProvider` 的兼容实现。
 * 该注解作用于类级别，并会在方法级注解处理前遍历目标类的普通方法列表逐一替换。
 * 后续同一个 Mixin 中的 [Overwrite] 仍可定点覆盖某个方法，用于在全局默认替换后恢复关键方法实现。
 *
 * ## 使用边界
 *
 * - 仅处理普通方法；不会改写构造器 `<init>` 或类初始化器 `<clinit>`。
 * - 接口的非静态 abstract 方法保留声明，只替换静态方法和已有实现的方法。
 * - 会移除目标类非接口场景下的 `abstract` 类标志，并同步自身的 InnerClasses 条目，支持嵌套类的反射构造。
 * - 会移除目标方法的 `abstract` / `native` 标志，并清空原方法体、异常处理块、局部变量表和参数信息。
 * - 非静态字段会被置为非 `final`，以便替换后的方法可按默认运行期策略构造对象状态。
 * - 基本类型、`String` 与 `CharSequence` 返回值优先写入框架默认值；其他非 void 返回值会调用内部 `DefaultReturnValueProvider.defaultValue`。
 * - `removeSync = false` 保留方法的 synchronized 标志；原同步块随整个旧方法体一起移除。
 *
 * @param removeSync 是否同时移除普通方法的 `synchronized` 语义（移除标志与相关指令）
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class ReplaceAllMethods(
    /**
     * 是否移除同步语义。
     *
     * 为 `true` 时会移除方法的 `synchronized` 标志及相关同步指令。
     */
    val removeSync: Boolean = false,

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)

/**
 * 全方法重定向注解。
 *
 * ```kotlin
 * @AsmMixin("example/Target")
 * @RedirectAllMethods
 * object TrimMixin {
 *     @Redirect(at = At(InjectionPoint.INVOKE, target = "java/lang/String.trim()Ljava/lang/String;"))
 *     fun trim(value: String) = value
 * }
 * ```
 * 保留外围方法体，只替换其中的匹配调用；[ReplaceAllMethods] 则替换整个方法体。
 * 行为测试：`FrameworkReliabilityTest.redirectAllMethodsDoesNotRequireExplicitMethodTarget`。
 *
 * 用于将目标类所有普通方法（跳过 `<init>` / `<clinit>`）中的指定调用统一重定向到 [Redirect] 标注的方法。
 * 在该模式下，[Redirect.method] 不用于筛选目标方法；转换器会把每个 `@Redirect` 处理器应用到目标类的全部普通方法。
 *
 * ## 使用边界
 *
 * - 仅遍历普通方法，不处理构造器和类初始化方法。
 * - [Redirect.require] / [Redirect.allow] / [Redirect.expect] 按整个目标类的总命中数校验。
 * - [Redirect.ordinal] 与 [Redirect.slice] 仍按单个目标方法生效。
 *
 * 与普通 `@Redirect` 的区别：
 *
 * - 普通 `@Redirect` 需要在注解中指定 `method` 参数，仅影响特定方法
 * - `@RedirectAllMethods` 会让 `@Redirect` 应用到目标类的所有普通方法，无需指定 `method`
 *
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class RedirectAllMethods(
    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)

/**
 * 覆盖方法注解。
 *
 * ```kotlin
 * @Overwrite("value()Ljava/lang/String;")
 * fun replacement() = "overwrite"
 * ```
 * 上例放在 [AsmMixin] 类内。与 [Copy] 的冲突跳过及 [Unique] 的改名保留不同，这里替换目标原实现。
 * 行为测试：`AnnotationUsageDifferencesTest.copyUniqueAndOverwriteHandleConflictsDifferently`。
 *
 * 用于完全替换目标方法的实现（类似 Mixin 的 `@Overwrite`）。
 * 该注解会复制 ASM 方法体、异常处理块和局部变量信息到目标方法，并保留目标方法的签名。
 * 若无法定位目标方法，或 ASM 方法体无法适配目标方法签名，转换会失败而不是静默跳过。
 *
 * ## 使用边界
 *
 * - 覆写会清空目标方法原有方法体，并移除目标方法的 `abstract` / `native` 标志。
 * - 目标方法签名以 [method] 指定；为空时按 ASM 方法名与描述符匹配。
 * - 方法体内对 [AddField] / [Shadow] 字段的直接指令会绑定到目标字段，支持别名；
 *   [Shadow] 方法调用同样按显式名称、`shadow_` 前缀或声明名绑定，并保留重载描述符。
 * - 字段初始化表达式不会随方法体复制，Kotlin 属性访问边界见 [AddField]。
 * - 当同一个 Mixin 同时使用 [ReplaceAllMethods] 时，类级全方法替换先执行，[Overwrite] 后执行，可覆盖全替换后的方法体。
 *
 * @param method 目标方法签名，格式：`方法名(参数类型)返回类型`，例如 `"methodName(Ljava/lang/String;)V"`
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Overwrite(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时使用被标注 ASM 方法自身的方法名与描述符定位目标方法。
     */
    val method: String = "",

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)

/**
 * 复制方法注解。
 *
 * ```kotlin
 * @Copy fun value() = "copy"
 * @Overwrite fun run() = value()
 * ```
 * 上例放在 [AsmMixin] 普通 class 内；若目标已有 `value()`，`run()` 调用现存实现。
 * 需要保留 Mixin helper 时增加 [Unique]，需要覆盖原实现时使用 [Overwrite]。
 * 行为测试：`AnnotationUsageDifferencesTest.copyUniqueAndOverwriteHandleConflictsDifferently`。
 *
 * 用于将 ASM 方法复制到目标类中作为一个新方法。
 * 与 [Overwrite] 不同，[Copy] 不会覆盖同名同签名的方法；当目标方法已存在时会跳过并输出 warning。
 * 普通复制方法会作为 `public` 方法写入目标类，同时保留 ASM 方法的 `static`、`synchronized`、`strictfp`
 * 与 `varargs` 等 JVM 调用契约。
 * 复制体内的 [AddField] / [Shadow] 字段指令及 [Shadow] / [Copy] 方法调用会改写到目标类；
 * 别名解析与 [Overwrite]、内联 [AsmInject] 一致，字段初始化和 Kotlin 属性边界见 [AddField]。
 *
 * @param method 目标方法签名；为空时使用 ASM 方法名与描述符
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Copy(
    /**
     * 复制到目标类后的方法 JVM 签名。
     *
     * 为空时使用被标注 ASM 方法自身的方法名与描述符。
     */
    val method: String = "",

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)

/**
 * 唯一成员标记注解。
 *
 * ```kotlin
 * @Unique @Copy fun value() = "copy"
 * @Overwrite fun run() = value()
 * ```
 * 上例放在 [AsmMixin] 普通 class 内；目标已有同签名 `value()` 时，保留原方法并为 helper 改名。
 * 单独标注字段或方法不会自动复制成员。行为测试：
 * `AnnotationUsageDifferencesTest.copyUniqueAndOverwriteHandleConflictsDifferently`、`uniqueWithoutConflictKeepsPublicCopy`。
 *
 * 用于标记 ASM 成员在复制到目标类时避免与目标类已有成员冲突（语义参考 Mixin 的 `@Unique`）。
 * 当前实现支持与 [Copy] 配合使用：当目标类已存在同名同描述符方法时，会把被复制方法重命名为私有 synthetic 方法，
 * 并同步改写同一个 ASM 类中 [Overwrite]、[Copy] 与 inline [AsmInject] 方法体内对该 [Copy] 方法的调用。
 * 发生冲突时 `@Unique @Copy` 才把访问级别调整为 `private synthetic`，无冲突时仍按普通 [Copy] 生成 public 方法；
 * 两种情况都保留 `static`、`synchronized` 与 `varargs` 这类 JVM 调用契约。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FIELD, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Unique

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

/**
 * 修改调用参数组注解。
 *
 * ```kotlin
 * @ModifyArgs(method = "run()Ljava/lang/String;",
 *     at = At(InjectionPoint.INVOKE, target = "join(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"))
 * fun change(args: Args) { args.set(0, "changed"); args.set(1, "both") }
 * ```
 * 位于 [AsmMixin] handler 中；[Args] 包含调用实参，不包含 receiver。与 [Redirect] 不同，原调用仍会执行。
 * 行为测试：`AnnotationUsageDifferencesTest.callAnnotationsHaveDifferentSideEffects`。
 *
 * 用于修改目标方法内某次方法调用、构造器调用或 `invokedynamic` 调用的整组参数（语义参考 Mixin 的 `@ModifyArgs`）。当需要同时改写
 * 同一个调用点的多个参数时，优先使用该注解，而不是叠加多个 [ModifyArg]。
 * 可省略 [method]，框架会按 handler 方法名、[At.target] 匹配的调用点、[Args] handler 签名和后续目标方法参数前缀，
 * 在目标类中推断唯一同名方法；若存在多个兼容重载，需要显式声明 [method]。
 * INVOKE 模式下 [At.target] 可省略，框架会扫描普通方法调用、构造器调用和 `invokedynamic` 调用；
 * 多个兼容候选可用 [ordinal]、[slice] 或命中数约束收窄。
 * 显式 [At.target] 可写 `owner.name(desc)`、`owner/name(desc)` 或 `name(desc)`；省略 owner 时只按方法名与描述符匹配，
 * 缺少方法描述符的显式目标会在转换阶段失败。
 * 可在 [At.args] 中声明唯一的 `ldc=<string>` 或 `string=<string>`，只匹配调用参数直接来自该
 * `LDC String` 的调用点；局部变量、拼接字符串、方法返回值和 receiver 来源不会命中。
 *
 * ASM 方法要求：
 *
 * - 第一个参数必须是 [Args]，用于读取和写回匹配调用点的参数
 * - 构造器调用使用 `<init>` 目标，`Args` 只包含构造器参数，不包含未初始化 receiver
 * - `invokedynamic` 调用没有 receiver，且 [Args] 只包含调用点描述符中的参数
 * - handler 必须返回 `void`
 * - 后续参数可按顺序接收目标方法参数前缀
 * - [At.value] 必须为 [InjectionPoint.INVOKE]；[At.target] 可指定要匹配的方法调用、构造器调用或 `invokedynamic` 调用，也可省略并按兼容调用点推断
 * - `invokedynamic` 目标按 bootstrap owner、动态调用名或 bootstrap 名，以及动态调用点描述符匹配
 * - [require] / [allow] 可约束实际参数组修改数量，目标字节码漂移时会在转换阶段失败
 * - [expect] 用于调试期望参数组修改数量，不一致时只输出警告，不阻断转换
 *
 * @param method 目标方法签名；可省略并按 handler 名称、调用点、handler 签名和实际兼容调用点推断唯一兼容目标
 * @param at 调用点定位；当前仅支持 [InjectionPoint.INVOKE]，可匹配普通方法调用、构造器调用或 `invokedynamic` 调用，
 * [At.target] 为空时按兼容调用点推断；显式目标可写 `owner.name(desc)`、`owner/name(desc)` 或 `name(desc)`，
 * 但必须包含方法描述符，缺失时会在转换阶段失败；可用 [At.args] 中唯一的 `ldc=<string>` 或 `string=<string>` 过滤直接字符串实参调用点
 * @param ordinal 匹配调用点序号；`-1` 表示修改全部匹配调用点，`0` 及以上表示只修改第 N 个匹配调用点
 * @param slice 切片范围；当前 INVOKE 调用点参数组修改支持用 [Slice.from] / [Slice.to] 的
 * [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界缩小查找范围
 * @param require 最小命中数；大于 0 时实际参数组修改数必须不少于该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param allow 最大命中数；大于等于 0 时实际参数组修改数不能超过该值
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class ModifyArgs(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称、调用点、[Args] 首参和后续目标方法参数前缀推断唯一目标方法。
     */
    val method: String = "",

    /**
     * 参数组修改调用点。
     *
     * 当前仅支持 [InjectionPoint.INVOKE]，可匹配普通方法调用、构造器调用或 `invokedynamic` 调用。
     */
    val at: At = At(value = InjectionPoint.INVOKE),

    /**
     * 匹配调用点序号过滤。
     *
     * `-1` 表示修改所有匹配调用点；`0` 及以上表示只修改第 N 个匹配调用点。
     */
    val ordinal: Int = -1,

    /**
     * 调用点查找切片。
     *
     * 候选调用会限制在 [Slice.from] 之后、[Slice.to] 之前，边界本身不参与匹配。
     */
    val slice: Slice = Slice(),

    /**
     * 最小参数组修改数。
     *
     * 大于 0 时实际修改数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 期望参数组修改数。
     *
     * 非默认值且实际修改数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 最大参数组修改数。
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

/**
 * 修改调用 receiver 注解。
 *
 * ```kotlin
 * @ModifyReceiver(method = "run()Ljava/lang/String;",
 *     at = At(InjectionPoint.INVOKE, target = "join(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"))
 * fun change(receiver: Receiver): Receiver = replacement
 * ```
 * 上例中 `Receiver` 为目标调用的接收类型，`replacement` 为 Mixin 持有的同类型对象。
 * 与 [ModifyArg] / [ModifyArgs] 改实参不同，原实参不变，操作在新对象上执行。
 * 行为测试：`AnnotationUsageDifferencesTest.callAnnotationsHaveDifferentSideEffects`。
 *
 * 用于修改目标方法内某次实例方法调用、实例字段读取或实例字段写入的 receiver（语义参考 Mixin Extras 的 `@ModifyReceiver`）。
 * handler 接收原 receiver 并返回新的 receiver；原调用参数或字段写入值会保持原顺序继续传给目标操作。
 * 可省略 [method]，框架会按 handler 方法名、receiver 操作点、handler 签名和后续目标方法参数前缀，
 * 在目标类中推断唯一同名方法；[At.target] 为空时会使用实际可兼容的 receiver 候选参与推断，
 * 若存在多个兼容重载，需要显式声明 [method]。
 *
 * ASM 方法要求：
 *
 * - 第一个参数必须接收原 receiver；对象或数组 receiver 可用原 receiver 类型的父类、接口、`Any` 或 `Object` 接收
 * - 返回类型对基础类型仍需精确匹配；对象或数组类型可返回可赋值给原 receiver 类型的子类型，`Any` / `Object` 也可作为泛型引用返回类型
 * - 后续参数可按顺序接收目标方法参数前缀
 * - [At.value] 为 [InjectionPoint.INVOKE] 时，可通过 [At.target] 指定要匹配的实例方法调用；省略时按 handler 首参与返回类型筛选兼容 receiver；
 *   静态调用、构造器调用和 handler 不兼容的实例调用不计入 [ordinal] 或命中数
 *   可在 [At.args] 中声明唯一的 `ldc=<string>` 或 `string=<string>` 直接字符串实参过滤；
 *   该过滤只检查调用参数来源，不匹配 receiver，过滤后再计算 [ordinal] 与命中数
 * - [At.value] 为 [InjectionPoint.FIELD] 时可省略 [At.target]，按 handler 首参与返回类型筛选兼容的实例字段读取 receiver；
 *   静态字段和 handler 不兼容的字段读取不计入 [ordinal] 或命中数；携带 [At.args] 会在转换阶段失败
 * - [At.value] 为 [InjectionPoint.FIELD_ASSIGN] 时可省略 [At.target]，按 handler 首参与返回类型筛选兼容的实例字段写入 receiver；
 *   静态字段和 handler 不兼容的字段写入不计入 [ordinal] 或命中数；携带 [At.args] 会在转换阶段失败
 * - 显式 [InjectionPoint.FIELD] / [InjectionPoint.FIELD_ASSIGN] target 可写 `owner.field:desc`、`field:desc` 或 `field`，
 *   字段名必填；只有省略整个 [At.target] 才进入兼容候选推断
 * - [InjectionPoint.INVOKE]、[InjectionPoint.FIELD] 与 [InjectionPoint.FIELD_ASSIGN] 模式可使用 [slice]
 *   把候选 receiver 改写限制在一段 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界之间，边界本身不参与匹配
 * - [At.value] 为 [InjectionPoint.FIELD] 时匹配实例字段读取，为 [InjectionPoint.FIELD_ASSIGN] 时匹配实例字段写入
 * - [require] / [allow] 可约束实际 receiver 修改数量，目标字节码漂移时会在转换阶段失败
 * - [expect] 用于调试期望 receiver 修改数量，不一致时只输出警告，不阻断转换
 *
 * @param method 目标方法签名；可省略并按 handler 名称、receiver 操作点、handler 签名和实际兼容候选推断唯一兼容目标
 * @param at 调用点定位；当前支持 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD] 与 [InjectionPoint.FIELD_ASSIGN]
 * @param ordinal 匹配点序号；`-1` 表示修改全部匹配点，`0` 及以上表示只修改第 N 个匹配点
 * @param slice 切片范围；当前 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD] 与 [InjectionPoint.FIELD_ASSIGN]
 * receiver 改写支持用 [Slice.from] / [Slice.to] 的 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT]
 * 边界缩小查找范围
 * @param require 最小命中数；大于 0 时实际 receiver 修改数必须不少于该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param allow 最大命中数；大于等于 0 时实际 receiver 修改数不能超过该值
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class ModifyReceiver(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称、receiver 操作点和签名兼容性推断唯一目标方法。
     */
    val method: String = "",

    /**
     * receiver 改写位置。
     *
     * 支持实例方法调用、实例字段读取和实例字段写入，不支持静态调用、构造器或静态字段。
     */
    val at: At = At(value = InjectionPoint.INVOKE),

    /**
     * 匹配 receiver 操作点序号过滤。
     *
     * `-1` 表示修改所有匹配点；`0` 及以上表示只修改第 N 个匹配点。
     */
    val ordinal: Int = -1,

    /**
     * receiver 操作点查找切片。
     *
     * 候选操作会限制在 [Slice.from] 之后、[Slice.to] 之前，边界本身不参与匹配。
     */
    val slice: Slice = Slice(),

    /**
     * 最小 receiver 修改数。
     *
     * 大于 0 时实际修改数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 期望 receiver 修改数。
     *
     * 非默认值且实际修改数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 最大 receiver 修改数。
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
 * 常量读取通过 [InjectionPoint.CONSTANT] 与常量文本指定；省略 [At.target] 时会按 handler 常量参数与返回类型筛选兼容常量。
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
 * - 常量 handler 参数先接收原始常量值；`Operation.call()` 会返回原始常量值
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

/**
 * 包裹目标方法注解。
 *
 * ```kotlin
 * @WrapMethod(method = "run()Ljava/lang/String;")
 * fun wrap(original: Operation<String>) = "skipped"
 * ```
 * 位于 [AsmMixin] handler 中；没有调用 `original.call()`，整个原方法及其副作用都会跳过。
 * 与 [WrapOperation] 不同，这里的 Operation 已绑定目标 this，调用时不传 receiver。
 * 行为测试：`AnnotationUsageDifferencesTest.callAnnotationsHaveDifferentSideEffects`，
 * 原方法重复调用的行为见 `FrameworkReliabilityTest.wrapMethodOperationCallReusesBoundReceiverAndDoesNotReenterWrapper`。
 *
 * 用于把整个目标方法体替换为 handler 调用（语义参考 Mixin Extras 的 `@WrapMethod`）。
 * handler 会接收目标方法参数与 [Operation]，可选择调用原方法、跳过原方法或多次调用原方法。
 * 转换时，原方法体会被迁移到 private synthetic 方法，原方法名与原描述符会保留给新的 wrapper。
 * wrapper 会保留原目标方法的 `static`、`final`、`synchronized`、`strictfp` 与 `varargs` 等 JVM 方法契约；
 * 迁移后的原方法仅作为 [Operation] 调用目标，不额外暴露公共 API。
 *
 * ASM 方法要求：
 *
 * - handler 参数先按目标方法声明顺序接收原方法参数
 * - 对象/数组类型的目标方法参数可用其父类、接口、`Any` 或 `Object` 接收，基础类型仍需精确匹配
 * - 下一参数必须是 [Operation]，用于执行被包裹的原目标方法
 * - 实例目标方法不会把 `this` 作为 handler 参数；[Operation] 已绑定当前 receiver，[Operation.call] 只传目标方法参数
 * - handler 返回类型必须兼容目标方法返回类型；目标方法为 `void` 时 handler 必须返回 `Unit` / `void`
 * - [method] 为空时先按 handler 名称与精确描述符推断目标方法；若 handler 使用父类型参数或泛型引用返回导致精确描述符不一致，
 *   会继续按参数/返回兼容规则匹配唯一同名目标方法，多个兼容重载需要显式指定 [method]
 * - 不支持构造器 `<init>`、类初始化器 `<clinit>`、`abstract` 方法或 `native` 方法
 * - 带 [Group] 的显式 [method] 候选在当前版本缺失时按 0 命中累计；未分组处理器仍会直接失败
 * - [require] / [allow] 可约束实际整方法包裹数量，目标方法漂移时会在转换阶段失败
 * - [expect] 用于调试期望整方法包裹数量，不一致时只输出警告，不阻断转换
 *
 * @param method 目标方法签名
 * @param require 最小命中数；大于 0 时实际整方法包裹数必须不少于该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param allow 最大命中数；大于等于 0 时实际整方法包裹数不能超过该值
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class WrapMethod(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称与目标方法签名兼容性推断唯一目标方法。
     */
    val method: String = "",

    /**
     * 最小整方法包裹数。
     *
     * 大于 0 时实际包裹数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 期望整方法包裹数。
     *
     * 非默认值且实际包裹数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 最大整方法包裹数。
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

/**
 * 修改局部变量注解。
 *
 * ```kotlin
 * @ModifyVariable(method = "twice(Ljava/lang/String;)Ljava/lang/String;",
 *     at = At(InjectionPoint.LOAD, args = ["index=1"]), ordinal = 0)
 * fun change(value: String) = "$value!"
 * ```
 * 位于 [AsmMixin] handler 中；第一次 LOAD 前写回槽位，后续读取也能看到新值。
 * [ModifyExpressionValue] 的 LOAD 不写回，[Local] 只读捕获。
 * STORE 模式在原 xSTORE 之后执行，表达式 STORE 在之前执行，追加目标参数可能因此读到不同值。
 * Kotlin 的函数参数不可重新赋值，`var local = argument` 会引入另一槽位，不能照搬 Java 参数覆盖示例的 index。
 * 编译器也可能生成入口空值检查等额外 LOAD；ordinal 计数字节码候选，不是源码中变量出现次数。
 * 行为测试：`AnnotationUsageDifferencesTest.localAnnotationsDifferInSlotWriteback`、`storeAnnotationsObserveDifferentSlotTiming`。
 *
 * 用于修改目标方法中的参数或局部变量（语义参考 Mixin 的 `@ModifyVariable`）。
 * 当前实现支持在方法入口（[InjectionPoint.HEAD]）修改已有参数槽位，也支持在局部变量读取前
 *（[InjectionPoint.LOAD]）或写入后（[InjectionPoint.STORE]）改写槽位值。可以通过 JVM 局部变量槽位
 * [index] 精确定位，也可以通过 [name] 依赖 LocalVariableTable 中的局部变量名筛选候选；
 * 未指定 [index] 时按 handler 参数类型与 [ordinal] 选择匹配项。
 * [InjectionPoint.HEAD] 未指定 [index] 与 [ordinal] 时，如果同类型入口参数唯一，会自动推断该参数。
 * [argsOnly] 为 `true` 时只匹配目标方法声明参数对应的槽位，可避免 [InjectionPoint.LOAD] /
 * [InjectionPoint.STORE] 模式误改方法体内部生命周期不稳定的普通局部变量。
 *
 * ASM 方法要求：
 *
 * - 第一个参数接收原始变量值并返回同类型的新值
 * - 后续参数可按目标方法声明顺序接收目标方法参数前缀
 * - [index] 使用 JVM 局部变量槽位索引；实例方法中 `this` 占用槽位 0，第一个参数从槽位 1 开始
 * - [argsOnly] 可与 [index]、[name] 和 [ordinal] 组合使用；显式 [index] 指向非参数槽位时不会命中
 * - [name] 为空时不按名称过滤；非空时只匹配 LocalVariableTable 名称在列表中的变量，目标字节码缺少调试变量表时不会命中
 * - 显式指定 [index] 时，对象/数组变量或目标方法参数对应的 handler 参数可声明为原值类型的父类、接口、`Any` 或 `Object`；框架会尽量保留真实槽位类型再写回，返回类型对基础类型仍需精确匹配，对象/数组类型可返回可赋值给原变量类型的子类型，也可用 `Any` / `Object` 作为泛型引用返回类型
 * - [InjectionPoint.HEAD] 会在目标方法体执行前写回选中的参数槽位
 * - [InjectionPoint.LOAD] 会在匹配的 xLOAD 指令前加载当前槽位值、调用 handler，并写回同一槽位
 * - [InjectionPoint.STORE] 会在匹配的 xSTORE 指令后加载新存入的值、调用 handler，并写回同一槽位
 * - [InjectionPoint.LOAD] / [InjectionPoint.STORE] 可使用 [slice] 把候选读取点或写入点限制在一段 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界之间，
 *   边界本身不参与匹配
 * - [index] 为负数时，按 handler 第一个参数类型筛选入口参数、读取点或写入点，并用 [ordinal] 选择第 N 个同类型匹配项；HEAD 模式同类型入口参数唯一时可省略 [ordinal]
 * - [method] 为空时会按 handler 名称、变量类型、返回类型、[index] / [name] / [argsOnly] / [ordinal]、
 *   [slice] 限定后的实际读取或写入候选和追加目标参数兼容规则匹配唯一同名目标方法；多个兼容重载需要显式指定 [method]
 * - [require] / [allow] 可约束实际变量修改数量，目标字节码漂移时会在转换阶段失败
 * - [expect] 用于调试期望变量修改数量，不一致时只输出警告，不阻断转换
 * - [argsOnly] 位于参数列表末尾，新增时尽量降低对既有位置参数调用的兼容影响；Kotlin 调用建议使用命名参数
 *
 * @param method 目标方法签名；为空时按 handler 名称、变量筛选条件、实际读写候选和签名兼容规则推断唯一同名目标方法
 * @param at 修改位置；当前支持 [InjectionPoint.HEAD]、[InjectionPoint.LOAD] 与 [InjectionPoint.STORE]
 * @param index 要修改的局部变量槽位索引
 * @param name 要匹配的局部变量名列表；为空时不按名称过滤，非空时依赖目标方法的 LocalVariableTable；
 * 名称会先去除首尾空白，空白名称会在转换阶段失败，不会退化为无变量名过滤
 * @param ordinal 未指定 [index] 时，同类型入口参数、读取点或写入点的序号；HEAD 模式同类型入口参数唯一时可保持默认值
 * @param slice 切片范围；当前 [InjectionPoint.LOAD] 局部变量读取改写与 [InjectionPoint.STORE] 局部变量写入改写
 * 支持用 [Slice.from] / [Slice.to] 的 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界缩小查找范围
 * @param require 最小命中数；大于 0 时实际变量修改数必须不少于该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param allow 最大命中数；大于等于 0 时实际变量修改数不能超过该值
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @param argsOnly 是否只匹配目标方法参数槽位；为 `true` 时 LOAD / STORE 不会匹配方法体内部局部变量
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class ModifyVariable(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称、变量筛选条件和签名兼容性推断唯一目标方法。
     */
    val method: String = "",

    /**
     * 变量修改位置。
     *
     * 支持入口参数、局部变量读取前和局部变量写入后；HEAD 当前不使用 [slice]。
     */
    val at: At = At(value = InjectionPoint.HEAD),

    /**
     * JVM 局部变量槽位索引。
     *
     * 负数表示按 handler 首参类型、[name] 与 [ordinal] 推断候选变量。
     */
    val index: Int = -1,

    /**
     * 局部变量名过滤列表。
     *
     * 非空时依赖目标方法的 LocalVariableTable；名称会先去除首尾空白，
     * 空白名称会在转换阶段失败，不会退化为无变量名过滤；缺少调试变量表时不会命中。
     */
    val name: Array<String> = [],

    /**
     * 同类型变量序号过滤。
     *
     * 未显式指定 [index] 时使用；HEAD 模式同类型入口参数唯一时可保持默认值。
     */
    val ordinal: Int = -1,

    /**
     * 局部变量读写点查找切片。
     *
     * 仅 LOAD / STORE 模式生效，候选读写点会限制在 [Slice.from] 之后、[Slice.to] 之前。
     */
    val slice: Slice = Slice(),

    /**
     * 最小变量修改数。
     *
     * 大于 0 时实际修改数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 期望变量修改数。
     *
     * 非默认值且实际修改数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 最大变量修改数。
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
     * 是否只匹配目标方法参数槽位。
     *
     * 为 `true` 时，HEAD 仍按入口参数解析；LOAD / STORE 会额外过滤掉非目标方法参数的局部变量槽位。
     */
    val argsOnly: Boolean = false,
)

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

/**
 * 修改常量注解。
 *
 * ```kotlin
 * @ModifyConstant(method = "value()Ljava/lang/String;", constant = "raw")
 * fun change(value: String) = "changed"
 * ```
 * 位于 [AsmMixin] handler 中；这里只选常量加载，不会截获方法计算出的同值结果。
 * [ModifyExpressionValue] 还支持调用结果等表达式；普通 AsmInject CONSTANT REPLACE 的 handler 不接收原常量。
 * 行为测试：`FrameworkReliabilityTest.modifyConstantInTestB0RewritesStaticFinalStringLiteralOnly`。
 * 需要只改局部片段时可组合 `slice = Slice(from = At(InjectionPoint.INVOKE, target = "example/Target.start()V"),
 * to = At(InjectionPoint.INVOKE, target = "example/Target.end()V"))`；两个边界调用保留，只有区间内常量参与匹配。
 * 可浏览示例：`AnnotationUsageDifferencesTest.constantSlicePreservesOutsideValuesAndBoundaryCalls`。
 *
 * 用于修改目标方法中的常量值（语义参考 Mixin 的 `@ModifyConstant`）。
 * 当前实现会遍历字节码中的常量指令，并在匹配时用 ASM 方法返回值替换原常量。
 * 支持 `LDC` 字符串、数字、类字面量（handler 使用 `Class<*>` / `java.lang.Class`）、
 * 方法类型字面量（handler 使用 `java.lang.invoke.MethodType`）
 * 与方法句柄字面量（handler 使用 `java.lang.invoke.MethodHandle`），以及动态常量、
 * `ACONST_NULL`、`ICONST_*`、`LCONST_*`、`FCONST_*`、`DCONST_*`、`BIPUSH` 与 `SIPUSH`
 * 形式的常量加载；显式 [constant] 为 `"true"` 或 `"false"` 时，会将 `ICONST_1` 或 `ICONST_0`
 * 按 boolean 常量处理；匹配 `ACONST_NULL` 时，handler 的第一个参数可声明为任意引用类型接收原始 `null`。
 *
 * ASM 方法要求：
 *
 * - 第一个参数接收原始常量值，后续参数可按顺序接收目标方法的部分参数；`ACONST_NULL` 常量可由任意引用类型接收
 * - 返回类型必须与被修改常量的类型一致；当常量类型为引用或数组时，返回值可为该常量类型的可赋值子类型，也可用 `Any` / `Object` 作为泛型引用返回类型
 * - [slice] 可把候选常量限制在 [Slice.from] / [Slice.to] 的 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、
 *   [InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界之间；边界指令本身不参与匹配，且 [ordinal] 会在切片内重新计数
 * - 默认 [At] 表示未声明边界；一旦在 [slice] 中声明上述任一边界，[At.target] 必须非空，且字段边界必须包含字段名，避免宽匹配把切片锚到错误字段
 * - [method] 为空时会按 handler 名称、常量过滤、常量类型、返回类型和追加目标参数兼容规则匹配唯一同名目标方法；多个兼容重载需要显式指定 [method]
 * - 常量文本匹配后仍会按 handler 返回类型筛选候选；同一文本对应多个 JVM 类型时，不兼容类型不会计入 [ordinal] 或命中数
 * - [require] / [allow] 可约束实际替换的常量数量，目标字节码漂移时会在转换阶段失败
 * - [expect] 用于调试期望命中数，不一致时只输出警告，不阻断转换
 *
 * @param method 目标方法签名；为空时按 handler 名称和签名兼容规则推断唯一同名目标方法
 * @param constant 常量匹配过滤；为空时不做值过滤（仅按类型匹配）；`"true"` / `"false"` 可匹配 boolean 常量；`"null"` 可匹配 `ACONST_NULL`；
 * 类字面量可使用 internal name 或 binary name，例如 `java/lang/String` 或 `java.lang.String`；
 * 方法类型常量可使用 JVM 方法描述符，例如 `(I)Ljava/lang/String;`；
 * 方法句柄常量可使用 `owner.name(desc)`，例如 `java/lang/String.valueOf(I)Ljava/lang/String;`；
 * 动态常量可使用常量名或 `name:descriptor`，例如 `dynamicText:Ljava/lang/String;`
 * @param ordinal 匹配常量序号；`-1` 表示修改全部匹配常量，`0` 及以上表示只修改第 N 个匹配常量
 * @param slice 切片范围；当前常量修改支持用 [Slice.from] / [Slice.to] 的 [InjectionPoint.INVOKE]、
 * [InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界缩小查找范围；
 * 显式声明这些边界时 [At.target] 必须非空，字段边界还必须包含字段名
 * @param require 最小命中数；大于 0 时实际命中数必须不少于该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param allow 最大命中数；大于等于 0 时实际命中数不能超过该值
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class ModifyConstant(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称、常量过滤和签名兼容性推断唯一目标方法。
     */
    val method: String = "",

    /**
     * 常量文本过滤。
     *
     * 为空时只按 handler 类型筛选；可写字符串、数字、`true` / `false`、`null`、类名、方法类型或方法句柄签名。
     */
    val constant: String = "",

    /**
     * 匹配常量序号过滤。
     *
     * `-1` 表示修改所有匹配常量；`0` 及以上表示只修改第 N 个匹配常量。
     */
    val ordinal: Int = -1,

    /**
     * 常量查找切片。
     *
     * 候选常量会限制在 [Slice.from] 之后、[Slice.to] 之前，边界指令本身不参与匹配。
     * 默认 [At] 表示未声明边界；显式声明边界时 [At.target] 必须非空，字段边界还必须包含字段名。
     */
    val slice: Slice = Slice(),

    /**
     * 最小常量修改数。
     *
     * 大于 0 时实际修改数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 期望常量修改数。
     *
     * 非默认值且实际修改数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 最大常量修改数。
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

/**
 * Shadow 字段/方法注解。
 *
 * ```kotlin
 * @JvmField @Shadow("actual") var alias = 0
 * @Shadow("actualMethod") fun source(): Int = error("占位")
 * @Overwrite("run()V") fun replace() { alias = source() }
 * ```
 * 上例位于 [AsmMixin] 普通 class 内，直接成员指令绑定到目标；占位方法不应被调用。
 * 与 [AddField] 不同，Shadow 不新增字段；普通非内联 handler 也不会借此切换 this。
 * `@Shadow("shadow_actual")` 会去前缀，空参数下声明本身名为 `shadow_actual` 则按原名查找。
 * 行为测试：`MemberMappingContractTest.copiedBodiesResolveExplicitShadowFieldAndMethodAliases`。
 *
 * 用于在 ASM 类中声明对目标类字段/方法的“引用占位”，以便在转换阶段进行校验或修饰符调整（语义参考 Mixin 的 `@Shadow`）。
 * 当前实现会基于 [method] 与 [prefix] 解析目标名称：
 *
 * - 当 [method] 为空时，默认使用字段名/方法名
 * - 当 [method] 以 [prefix] 开头时，目标名称为去掉前缀后的部分
 * - 否则将 [method] 作为显式目标字段名/方法名
 *
 * Shadow 字段/方法会先匹配目标类自身成员；若不存在，会沿可加载父类查找可继承成员。
 * 字段还会查找可加载接口中的 `public static` 字段；方法还会查找可加载接口中的默认方法。
 * 字段引用会额外校验类型，字段与方法的 `static` 属性都必须与目标一致，否则转换失败。
 * [Mutable] 只会移除目标类自身字段的 `final` 标志，不会改写继承字段的修饰符。
 * [Overwrite]、[Copy] 与 `AsmInject(inline = true)` 使用相同名称规则改写直接字段指令和方法调用；
 * 方法按名称与完整 JVM 描述符匹配重载。[method] 只填写目标名称，不包含参数描述符。
 * 普通非内联 handler 仍在 Mixin 上执行，不能靠 Shadow 自动切换到目标 receiver。
 *
 * ## 直接访问与验证
 *
 * Kotlin 字段可用 `@JvmField @Shadow var alias = ...` 明确产生字段指令；目标字段可以是 private，
 * Mixin 侧声明的可见性不会把目标字段变为 public。复制体已位于目标类内部，合法访问依赖目标 owner、
 * 字段描述符和方法描述符被正确保留，而不是反射的 `isAccessible = true`。
 * 不要用 `getDeclaredField` / `getDeclaredMethod` 替代示例中的直接成员访问：反射成功不能证明 Shadow 映射成功。
 * 可执行验证：`MemberMappingContractTest.copiedBodiesBindPrivateMembersWithDirectInstructions` 同时检查
 * GETFIELD/PUTFIELD 或方法调用的目标 owner、私有标志及运行结果；`TestMixin.testAccessorShadowCombined`
 * 验证 Accessor 写入后内联 Shadow 读取和调用使用同一个目标实例。
 *
 * @param method 目标名称提示；为空时使用声明名，非空时可直接指定目标名或使用 `shadow_` 前缀
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FIELD, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Shadow(
    /**
     * 目标成员名称提示。
     *
     * 为空时使用声明名；以 [prefix] 开头时会去掉前缀；其他非空值直接作为目标名。
     */
    val method: String = "",

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
) {
    companion object {
        /**
         * Shadow 前缀。
         *
         * 当 [Shadow.method] 以该前缀开头时，会在匹配目标名称时去掉该前缀。
         */
        const val prefix: String = "shadow_"
    }
}

/**
 * Accessor 注解。
 *
 * ```kotlin
 * @Accessor("name") fun readName(): String = error("占位")
 * @Accessor("name") @Mutable fun writeName(value: String): Unit = error("占位")
 * ```
 * 上例位于 [AsmMixin] 普通 class 内，生成 getter/setter；[Invoker] 生成方法调用桥接。
 * 原始 final 字段即使已被前置 Mixin 移除 final，setter 仍须声明 Mutable；接口字段始终只允许 getter。
 * 行为测试：`FrameworkReliabilityTest.AccessorSetterScenarios.instanceFieldSetterUpdatesTargetState`、
 * `AnnotationUsageDifferencesTest.interfaceAccessorGetterWorksButSetterFailsDuringTransform`。
 *
 * 用于在目标类上生成字段访问器方法（语义参考 Mixin 的 `@Accessor`）。
 *
 * 无参数且返回字段类型的方法会生成 getter；一个参数且返回 `void` 的方法会生成 setter。
 * 当 [value] 为空时，会按 `getXxx`、`setXxx` 或 `isXxx` 方法名推断目标字段名。
 * 推断遵循 JavaBeans/Mixin 的 acronym 规则：若后缀前两个字符均为大写，会保留原后缀，
 * 例如 `getURL`、`setURL` 或 `isURL` 会推断为 `URL`，而不是 `uRL`。
 * 目标类自身没有该字段时，会沿可加载父类查找可继承字段，再查找可加载接口中的 `public static` 字段，
 * 并在生成指令时使用字段实际 owner。
 *
 * ## 使用边界
 *
 * - 目标字段不存在时转换失败。
 * - getter 返回类型、setter 参数类型必须与目标字段类型一致。
 * - 静态字段要求访问器方法也是静态方法；Kotlin `object` 中通常需要配合 `@JvmStatic`。
 * - 接口字段按 JVM 规则作为静态字段读取，当前只支持 getter；setter 会在转换阶段失败。
 * - setter 写入 `final` 字段时必须标记 [Mutable]；[Mutable] 只会移除目标类自身字段的 `final` 标志，
 *   继承字段不会被改写修饰符。
 * - 生成的方法若与目标类已有同名同描述符方法冲突，转换会失败。
 *
 * @param value 目标字段名；为空时从方法名推断
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Accessor(
    /**
     * 目标字段名。
     *
     * 为空时按 `getXxx`、`setXxx` 或 `isXxx` 访问器方法名推断字段名。
     * 后缀前两个字符均为大写时保留原后缀，例如 `getURL` 推断为 `URL`。
     */
    val value: String = "",

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)

/**
 * Invoker 注解。
 *
 * ```kotlin
 * @Invoker("privateMethod")
 * fun callPrivate(): String = error("占位")
 * ```
 * 上例位于 [AsmMixin] 普通 class 内，按原方法签名生成调用桥接；它不覆盖原方法实现，
 * 也不像 [Accessor] 直接读写字段。构造器工厂使用 `@Invoker("<init>")` 并声明静态方法。
 * 行为测试：`FrameworkReliabilityTest.accessorAndInvokerBridgePrivateMembersInTestClass`、`invokerCanGenerateConstructorFactoryMethod`。
 *
 * ```kotlin
 * @JvmStatic @Invoker("<init>")
 * fun create(): Any = error("占位")
 * ```
 * 上述工厂放在 Mixin object 中；通过转换后的目标类调用生成工厂，直接调用 Mixin 上的占位方法仍会抛异常。
 * 返回 `Any` 可避免隔离 ClassLoader 场景把新实例强转为原加载器的同名目标类型。
 * 可执行示例：`AnnotationUsageDifferencesTest.invokerBridgesPrivateMethodAndConstructor`。
 *
 * 用于生成“私有/受保护方法或构造器的调用器”（语义参考 Mixin 的 `@Invoker`）。
 *
 * 普通方法调用器会在目标类中生成一个同签名桥接方法，优先匹配目标类自身方法；若不存在，
 * 会沿可加载父类查找非 `private` 继承方法，再查找可加载接口中的默认方法。生成调用时按目标方法的静态性选择
 * `INVOKEVIRTUAL`、`INVOKESPECIAL`、`INVOKESTATIC` 或 `INVOKEINTERFACE`。当 [value] 为空时，
 * 会从 `callXxx` 或 `invokeXxx` 方法名推断目标方法名；若后缀前两个字符均为大写，会保留原后缀，
 * 例如 `callURL` 或 `invokeURL` 会推断为 `URL`。接口私有方法会使用 `INVOKESPECIAL`
 * 生成桥接调用，接口默认方法使用 `INVOKEINTERFACE`。
 *
 * 构造器调用器使用 `@Invoker("<init>")` 声明。此时 ASM 方法必须是静态方法，
 * 参数用于匹配目标构造器，返回类型必须是目标类、`Any` / `java.lang.Object`，或目标类声明
 * 父类型继承链中可加载的父类/接口，转换后会生成创建目标类实例的静态工厂方法。
 *
 * ## 使用边界
 *
 * - 目标类自身、可加载父类或可加载接口中均找不到目标方法时转换失败。
 * - 普通调用器的参数与返回值必须与目标方法描述符一致。
 * - 普通调用器的静态性必须与目标方法一致。
 * - 接口 `private` 或 `static` 方法不会作为继承默认方法匹配。
 * - 接口私有方法可被普通调用器桥接，调用点会保持 JVM 要求的 special 调用语义。
 * - 构造器调用器只接受目标类、`Object`，或目标类声明父类型继承链中可加载的父类/接口作为返回类型。
 * - 生成的方法若与目标类已有同名同描述符方法冲突，转换会失败。
 *
 * @param value 目标方法名；为空时从方法名推断
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Invoker(
    /**
     * 目标方法名或构造器标记。
     *
     * 为空时按 `callXxx` 或 `invokeXxx` 方法名推断；`"<init>"` 表示生成构造器工厂。
     * 后缀前两个字符均为大写时保留原后缀，例如 `callURL` 推断为 `URL`。
     */
    val value: String = "",

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)

/**
 * 可变字段标记注解。
 *
 * ```kotlin
 * @JvmField @Shadow("actual") @Mutable var alias = 0
 * ```
 * 上例位于 [AsmMixin] 普通 class 内，只移除目标声明的 final，不复制初始值。
 * 与 [Final] 同时标注最终保留 final；接口字段必须保留 JVM 要求的 final。
 * 行为测试：`MemberMappingContractTest.reusedAddedFieldAppliesMutableBeforeWriting`、
 * `AnnotationUsageDifferencesTest.mutableDoesNotInvalidateFieldsOnTargetInterface`、`finalWinsWhenCombinedWithMutable`。
 *
 * 标记字段或 [Accessor] setter 为可变。
 *
 * 用于移除目标类自身字段的 `final` 修饰符。该注解可用于 [AddField]、[Shadow] 字段，也可用于写入 final
 * 字段的 [Accessor] setter；继承字段和接口字段不会被改写修饰符。
 * [AddField] 按其实际目标名处理，包括复用已有同名字段；与 [Final] 同时使用时最终保留 `final`。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FIELD, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Mutable

/**
 * 最终字段标记注解。
 *
 * ```kotlin
 * @JvmField @Shadow("actual") @Final var alias = 0
 * ```
 * 上例位于 [AsmMixin] 普通 class 内。与 [Mutable] 相反，本注解添加 final；
 * 只处理目标自身字段，不改写继承字段，接口原有 final 保持不变。二者同时声明时 Final 优先。
 * 行为测试：`AnnotationUsageDifferencesTest.finalWinsWhenCombinedWithMutable`、
 * `MemberMappingContractTest.finalRejectsVolatileFieldDuringTransform`。
 *
 * 标记字段为最终（为目标字段添加 `final` 修饰符）。
 * 与 [Shadow] 一起使用时，会按 [Shadow.method] 或 `shadow_` 前缀解析出的真实目标字段名生效，
 * 适合 ASM 侧字段名需要避开目标类成员名冲突的场景。
 * 与 [AddField] 同用时按新增字段的目标名生效；双注解名称冲突时 [AddField] 优先。
 * 目标字段为 `volatile` 时转换失败，因为 JVM 不允许 `final` / `volatile` 组合。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
annotation class Final

/**
 * 添加字段注解。
 *
 * ```kotlin
 * @JvmField @AddField("added") var source = 10
 * @Overwrite("run()V") fun replace() { source += 3 }
 * ```
 * 上例位于 [AsmMixin] 普通 class 内。目标新增字段从 0 开始，运行一次后为 3；
 * Mixin 的初始化值 10 不迁移。普通非内联 AsmInject 访问的是 Mixin 自身字段。
 * 行为测试：`MemberMappingContractTest.copiedBodiesAccessAddedFieldsOnEachTarget`、`ordinaryHandlerRetainsMixinState`。
 * long/double 等宽类型字段保留 `J`/`D` 描述符，数组字段保留数组描述符；它们也从 JVM 默认值
 * `0L`、`0.0`、`null` 开始，不能依赖 Mixin 字段初始化表达式创建目标数组。
 * 需要初始内容时应在目标中的复制或内联方法里显式赋值，参见
 * `MemberMappingContractTest.copiedBodiesPreserveWideAndArrayFieldDescriptors`。
 *
 * 用于把 ASM 类中的字段声明复制到目标类。该注解只新增字段声明，不会复制字段初始化逻辑；
 * 非静态字段仍由 JVM 默认值初始化，静态字段也不会自动执行 ASM 类中的初始化代码。
 *
 * ## 使用边界
 *
 * - 当 [field] 为空时，使用 ASM 字段名作为目标字段名。
 * - 目标类已存在同名字段时复用该声明，不会重复写入 [org.objectweb.asm.tree.ClassNode.fields]；
 *   类型与 `static` 属性必须一致，否则转换失败。[Mutable] / [Final] 仍会应用到复用字段。
 * - 字段访问标志与类型来自被标注字段；泛型签名与初始值当前不复制。
 * - [Overwrite]、[Copy] 和 `AsmInject(inline = true)` 中的字段指令会改写到目标类，支持 [field] 别名，
 *   无需额外标注 [Shadow]；同时标注两者时，字段名称以 [AddField] 的声明规则为准。
 * - 非内联 [AsmInject] 仍在 Mixin handler 中执行，直接读写的是 Mixin 自身字段。
 * - 映射仅处理复制体内直接的 `GETFIELD` / `PUTFIELD` / `GETSTATIC` / `PUTSTATIC` 指令，
 *   不自动迁移 Kotlin getter/setter、委托属性或 lambda 中的间接访问。Kotlin 可用普通 class 的
 *   `@JvmField var` 明确产生字段指令；object / companion 字段通常是静态字段，不代表目标实例状态。
 * - 写入目标 `final` 字段仍须遵守 JVM 限制；需要在普通方法中赋值时配合 [Mutable] 移除 `final`。
 *
 * @param field 目标字段名；为空时使用被标注字段名
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
annotation class AddField(
    /**
     * 目标字段名。
     *
     * 为空时使用被标注 ASM 字段名。
     */
    val field: String = "",

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)

/**
 * 移除字段注解。
 *
 * ```kotlin
 * @RemoveField("legacy")
 * fun removeLegacy() = Unit
 * ```
 * 位于 [AsmMixin] 类内。与 [AsmDelete] 的最终阶段删除不同，本注解在处理该字段或方法声明时执行，
 * 不提供 AsmDelete 的统一冲突预检。只删除声明，不修复剩余引用，仅适用于初次定义前或离线转换。
 * 推断时仅小写首字母，例如 `removeURL` 得到 `uRL`，不同于 [Accessor] 保留 acronym 的规则；可显式指定名称。
 * 行为测试：`FrameworkReliabilityTest.removeFieldInfersTargetFieldFromAccessorStyleMethodNames`、
 * `AnnotationUsageDifferencesTest.removeFieldAndAccessorInferAcronymsDifferently`。
 *
 * 用于在 ASM 类中标记需要从目标类移除的字段。该注解可标在函数上作为声明式删除入口，
 * 也可标在字段上直接使用字段名作为目标名称。
 *
 * ## 使用边界
 *
 * - 当 [field] 为空且注解标在字段上时，使用 ASM 字段名作为目标字段名。
 * - 当 [field] 为空且注解标在函数上时，会从 `removeXxx`、`getXxx`、`setXxx`、`isXxx` 方法名推断目标字段名。
 * - 目标字段不存在时转换会失败，避免静默遗漏预期的字节码修改。
 *
 * @param field 目标字段名；为空时按被标注成员名称推断
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FIELD, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class RemoveField(
    /**
     * 目标字段名。
     *
     * 为空时按被标注字段名或访问器风格函数名推断。
     */
    val field: String = "",

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)

/**
 * 移除方法注解。
 *
 * ```kotlin
 * @RemoveMethod("legacy()V")
 * fun removeLegacy() = Unit
 * ```
 * 位于 [AsmMixin] 类内。删除声明而不是像 [Overwrite] 那样替换实现；
 * [AsmDelete] 则在所有注入后统一删除并执行额外冲突检查。本注解不重写其他调用点，
 * 只能用于目标初次定义前或离线转换，不可通过 JVM redefine 删除已加载的方法。
 * 行为测试：`FrameworkReliabilityTest.removeMethodRemovesTargetMethod`、`asmDeleteRunsAfterInPlaceMethodTransformations`。
 *
 * 用于在 ASM 类中标记需要移除的目标方法。
 * 目标方法不存在时转换失败，避免删除治理在目标字节码漂移后静默失效。
 *
 * @param method 目标方法签名；为空时移除 ASM 方法对应的目标方法
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class RemoveMethod(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时使用被标注 ASM 方法自身的方法名与描述符。
     */
    val method: String = "",

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)

/**
 * 移除方法同步注解。
 *
 * ```kotlin
 * @RemoveSynchronized("run()V")
 * fun removeLock() = Unit
 * ```
 * 位于 [AsmMixin] 类内；保留业务方法体，只移除方法锁和同步块的 monitor 语义，
 * 与 [ReplaceAllMethods] 丢弃原业务实现不同。原代码若依赖持锁才能调用 wait/notify，应先调整调用前提。
 * 行为测试：`FrameworkReliabilityTest.removeSynchronizedInTestClassRemovesFlagsAndKeepsBusinessState`。
 * `AnnotationUsageDifferencesTest.removeSynchronizedPreservesBodyAndRemovesMonitors` 同时断言方法同步标志、
 * MONITORENTER/MONITOREXIT 指令消失和业务计数仍递增；移除同步后不再保证多线程互斥。
 *
 * 用于移除目标方法的 `synchronized` 标志与相关的同步指令（例如 `MONITORENTER`）。
 * 目标方法不存在时转换失败，避免同步语义漂移后仍误以为补丁已经生效。
 *
 * @param method 目标方法签名；为空时处理 ASM 方法对应的目标方法
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class RemoveSynchronized(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时使用被标注 ASM 方法自身的方法名与描述符。
     */
    val method: String = "",

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)

