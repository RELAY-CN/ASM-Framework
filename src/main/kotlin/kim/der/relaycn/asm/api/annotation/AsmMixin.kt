/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * ASM Mixin 声明注解。
 *
 * ```kotlin
 * @AsmMixin("example/Target", priority = 2000)
 * object TargetMixin
 * ```
 * 先注册 Mixin 再转换目标类；这是规则容器，不会自行改变方法。优先级越高越先应用，
 * 后应用的 [Overwrite] 仍可能覆盖前一次结果。行为测试：
 * `FrameworkReliabilityTest.registryOrdersExactMixinsByPriorityBeforeRegistrationOrder`。
 *
 * 用于标记某个 ASM 类需要应用到一个或多个目标类上。
 * 目标类名称使用 JVM internal name（例如 `"com/example/Target"`），并由注册器用于建立“目标类 -> ASM 列表”的索引。
 * 当同一目标类匹配多个 Mixin 时，[priority] 统一控制精确注册和路径匹配的应用顺序。
 * Kotlin 属性标记要落在 JVM 实际消费的位置：字段注解可用 `@field:Shadow` / `@field:AddField`，
 * 复制体需要直接访问字段时用 `@JvmField`；访问器桥接则在普通函数上使用 [Accessor]。
 * `object` handler 可供运行期调用，但其字段通常是静态状态；目标实例新增状态应放在普通 Mixin class 中。
 * 完整的注解用途、运行命令与可浏览 class 产物见项目 `docs/ANNOTATION_USAGE.md`。
 *
 * @param value 单目标类 internal name；为空时可使用 [targets]
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @param targets 多目标类 internal name 列表
 * @param priority 应用优先级；数值越高越先应用，同优先级保持注册顺序；默认 -1 禁止跨 Mixin 重复修改同一方法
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
     * 所有匹配来源统一按数值降序应用，数值相同时保持注册顺序。
     * 默认 -1 表示未声明叠加顺序：同一方法被多个 Mixin 实际修改且任一优先级为 -1 时，转换失败。
     * 同一个 Mixin 内的多个 handler、不同方法或未命中的可选注入不构成该冲突。
     * 后续 Mixin 在前一次结果上继续修改；例如 ModifyReturnValue 接收前一个 handler 的返回值。
     * 这是转换顺序；运行时顺序还取决于注入位置，例如后应用的 HEAD 注入可以先执行。
     */
    val priority: Int = -1,
)
