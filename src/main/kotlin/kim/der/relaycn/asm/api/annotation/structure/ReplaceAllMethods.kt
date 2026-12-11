/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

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
 * - 基本类型、`String` 与 `CharSequence` 返回值优先写入框架默认值。其他非 void 返回值由
 *   `DefaultReturnValueProvider.defaultValue` 生成，枚举、无法代理的接口和无法构造的类返回 `null`。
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
