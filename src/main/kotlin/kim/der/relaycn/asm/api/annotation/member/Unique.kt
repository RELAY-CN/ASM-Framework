/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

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
