/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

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
 * - 目标签名收窄引用返回类型时，覆盖方法返回不兼容的非空值会抛出 [ClassCastException]。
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
