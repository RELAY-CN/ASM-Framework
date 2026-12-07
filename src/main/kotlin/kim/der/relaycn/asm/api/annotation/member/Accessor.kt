/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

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
 * 目标类自身没有该字段时，会沿可从来源读取 classfile 的父类查找可继承字段，再查找可从来源读取 classfile 的接口中的 `public static` 字段，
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
