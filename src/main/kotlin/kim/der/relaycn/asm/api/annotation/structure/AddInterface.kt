/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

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
