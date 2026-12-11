/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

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
 * 若显式签名收窄了引用返回类型，复制的方法在返回时检查实际值，不兼容的非空值会抛出 [ClassCastException]。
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
