/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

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
