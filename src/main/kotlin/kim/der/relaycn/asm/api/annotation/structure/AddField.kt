/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 添加字段注解。
 *
 * ```kotlin
 * @JvmField @AddField("added") var source = 10
 * @Overwrite("run()V") fun replace() { source += 3 }
 * ```
 * 上例位于 [AsmMixin] 普通 class 内。目标新增字段从 0 开始，运行一次后为 3；
 * Mixin 的初始化值 10 不迁移。普通非内联 AsmInject 访问的是 Mixin 自身字段。
 * 行为测试：`MemberMappingContractTest.copiedBodiesAccessAddedFieldsOnEachTarget`、`ordinaryHandlerRetainsMixinState`。
 * long/double 等宽类型字段保留 `J`/`D` 描述符，数组字段保留数组描述符；它们也从 JVM 默认值
 * `0L`、`0.0`、`null` 开始，不能依赖 Mixin 字段初始化表达式创建目标数组。
 * 需要初始内容时应在目标中的复制或内联方法里显式赋值，参见
 * `MemberMappingContractTest.copiedBodiesPreserveWideAndArrayFieldDescriptors`。
 *
 * 用于把 ASM 类中的字段声明复制到目标类。该注解只新增字段声明，不会复制字段初始化逻辑；
 * 非静态字段仍由 JVM 默认值初始化，静态字段也不会自动执行 ASM 类中的初始化代码。
 *
 * ## 使用边界
 *
 * - 当 [field] 为空时，使用 ASM 字段名作为目标字段名。
 * - 目标类已存在同名字段时复用该声明，不会重复写入 [org.objectweb.asm.tree.ClassNode.fields]；
 *   类型与 `static` 属性必须一致，否则转换失败。[Mutable] / [Final] 仍会应用到复用字段。
 * - 字段访问标志与类型来自被标注字段；泛型签名与初始值当前不复制。
 * - [Overwrite]、[Copy] 和 `AsmInject(inline = true)` 中的字段指令会改写到目标类，支持 [field] 别名，
 *   无需额外标注 [Shadow]；同时标注两者时，字段名称以 [AddField] 的声明规则为准。
 * - 非内联 [AsmInject] 仍在 Mixin handler 中执行，直接读写的是 Mixin 自身字段。
 * - 映射仅处理复制体内直接的 `GETFIELD` / `PUTFIELD` / `GETSTATIC` / `PUTSTATIC` 指令，
 *   不自动迁移 Kotlin getter/setter、委托属性或 lambda 中的间接访问。Kotlin 可用普通 class 的
 *   `@JvmField var` 明确产生字段指令；object / companion 字段通常是静态字段，不代表目标实例状态。
 * - 写入目标 `final` 字段仍须遵守 JVM 限制；需要在普通方法中赋值时配合 [Mutable] 移除 `final`。
 *
 * @param field 目标字段名；为空时使用被标注字段名
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
annotation class AddField(
    /**
     * 目标字段名。
     *
     * 为空时使用被标注 ASM 字段名。
     */
    val field: String = "",

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)
