/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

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
