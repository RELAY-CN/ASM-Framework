/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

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
 * Shadow 字段/方法会先匹配目标类自身成员；若不存在，会沿可从来源读取 classfile 的父类查找可继承成员。
 * 字段还会查找可从来源读取 classfile 的接口中的 `public static` 字段；方法还会查找可从来源读取 classfile 的接口中的默认方法。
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
    /** [Shadow] 名称匹配使用的共享常量。 */
    companion object {
        /**
         * Shadow 前缀。
         *
         * 当 [Shadow.method] 以该前缀开头时，会在匹配目标名称时去掉该前缀。
         */
        const val prefix: String = "shadow_"
    }
}
