/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 修改局部变量注解。
 *
 * ```kotlin
 * @ModifyVariable(method = "twice(Ljava/lang/String;)Ljava/lang/String;",
 *     at = At(InjectionPoint.LOAD, args = ["index=1"]), ordinal = 0)
 * fun change(value: String) = "$value!"
 * ```
 * 位于 [AsmMixin] handler 中；第一次 LOAD 前写回槽位，后续读取也能看到新值。
 * [ModifyExpressionValue] 的 LOAD 不写回，[Local] 只读捕获。
 * STORE 模式在原 xSTORE 之后执行，表达式 STORE 在之前执行，追加目标参数可能因此读到不同值。
 * Kotlin 的函数参数不可重新赋值，`var local = argument` 会引入另一槽位，不能照搬 Java 参数覆盖示例的 index。
 * 编译器也可能生成入口空值检查等额外 LOAD；ordinal 计数字节码候选，不是源码中变量出现次数。
 * 行为测试：`AnnotationUsageDifferencesTest.localAnnotationsDifferInSlotWriteback`、`storeAnnotationsObserveDifferentSlotTiming`。
 *
 * 用于修改目标方法中的参数或局部变量（语义参考 Mixin 的 `@ModifyVariable`）。
 * 当前实现支持在方法入口（[InjectionPoint.HEAD]）修改已有参数槽位，也支持在局部变量读取前
 *（[InjectionPoint.LOAD]）或写入后（[InjectionPoint.STORE]）改写槽位值。可以通过 JVM 局部变量槽位
 * [index] 精确定位，也可以通过 [name] 依赖 LocalVariableTable 中的局部变量名筛选候选；
 * 未指定 [index] 时按 handler 参数类型与 [ordinal] 选择匹配项。
 * [InjectionPoint.HEAD] 未指定 [index] 与 [ordinal] 时，如果同类型入口参数唯一，会自动推断该参数。
 * [argsOnly] 为 `true` 时只匹配目标方法声明参数对应的槽位，可避免 [InjectionPoint.LOAD] /
 * [InjectionPoint.STORE] 模式误改方法体内部生命周期不稳定的普通局部变量。
 *
 * ASM 方法要求：
 *
 * - 第一个参数接收原始变量值并返回同类型的新值
 * - 后续参数可按目标方法声明顺序接收目标方法参数前缀
 * - [index] 使用 JVM 局部变量槽位索引；实例方法中 `this` 占用槽位 0，第一个参数从槽位 1 开始
 * - [argsOnly] 可与 [index]、[name] 和 [ordinal] 组合使用；显式 [index] 指向非参数槽位时不会命中
 * - [name] 为空时不按名称过滤；非空时只匹配 LocalVariableTable 名称在列表中的变量，目标字节码缺少调试变量表时不会命中
 * - 显式指定 [index] 时，对象/数组变量或目标方法参数对应的 handler 参数可声明为原值类型的父类、接口、`Any` 或 `Object`；框架会尽量保留真实槽位类型再写回，返回类型对基础类型仍需精确匹配，对象/数组类型可返回可赋值给原变量类型的子类型，也可用 `Any` / `Object` 作为泛型引用返回类型
 * - [InjectionPoint.HEAD] 会在目标方法体执行前写回选中的参数槽位
 * - [InjectionPoint.LOAD] 会在匹配的 xLOAD 指令前加载当前槽位值、调用 handler，并写回同一槽位
 * - [InjectionPoint.STORE] 会在匹配的 xSTORE 指令后加载新存入的值、调用 handler，并写回同一槽位
 * - [InjectionPoint.LOAD] / [InjectionPoint.STORE] 可使用 [slice] 把候选读取点或写入点限制在一段 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界之间，
 *   边界本身不参与匹配
 * - [index] 为负数时，按 handler 第一个参数类型筛选入口参数、读取点或写入点，并用 [ordinal] 选择第 N 个同类型匹配项；HEAD 模式同类型入口参数唯一时可省略 [ordinal]
 * - [method] 为空时会按 handler 名称、变量类型、返回类型、[index] / [name] / [argsOnly] / [ordinal]、
 *   [slice] 限定后的实际读取或写入候选和追加目标参数兼容规则匹配唯一同名目标方法；多个兼容重载需要显式指定 [method]
 * - [require] / [allow] 可约束实际变量修改数量，目标字节码漂移时会在转换阶段失败
 * - [expect] 用于调试期望变量修改数量，不一致时只输出警告，不阻断转换
 * - [argsOnly] 位于参数列表末尾，新增时尽量降低对既有位置参数调用的兼容影响；Kotlin 调用建议使用命名参数
 *
 * @param method 目标方法签名；为空时按 handler 名称、变量筛选条件、实际读写候选和签名兼容规则推断唯一同名目标方法
 * @param at 修改位置；当前支持 [InjectionPoint.HEAD]、[InjectionPoint.LOAD] 与 [InjectionPoint.STORE]
 * @param index 要修改的局部变量槽位索引
 * @param name 要匹配的局部变量名列表；为空时不按名称过滤，非空时依赖目标方法的 LocalVariableTable；
 * 名称会先去除首尾空白，空白名称会在转换阶段失败，不会退化为无变量名过滤
 * @param ordinal 未指定 [index] 时，同类型入口参数、读取点或写入点的序号；HEAD 模式同类型入口参数唯一时可保持默认值
 * @param slice 切片范围；当前 [InjectionPoint.LOAD] 局部变量读取改写与 [InjectionPoint.STORE] 局部变量写入改写
 * 支持用 [Slice.from] / [Slice.to] 的 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界缩小查找范围
 * @param require 最小命中数；大于 0 时实际变量修改数必须不少于该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param allow 最大命中数；大于等于 0 时实际变量修改数不能超过该值
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @param argsOnly 是否只匹配目标方法参数槽位；为 `true` 时 LOAD / STORE 不会匹配方法体内部局部变量
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class ModifyVariable(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称、变量筛选条件和签名兼容性推断唯一目标方法。
     */
    val method: String = "",

    /**
     * 变量修改位置。
     *
     * 支持入口参数、局部变量读取前和局部变量写入后；HEAD 当前不使用 [slice]。
     */
    val at: At = At(value = InjectionPoint.HEAD),

    /**
     * JVM 局部变量槽位索引。
     *
     * 负数表示按 handler 首参类型、[name] 与 [ordinal] 推断候选变量。
     */
    val index: Int = -1,

    /**
     * 局部变量名过滤列表。
     *
     * 非空时依赖目标方法的 LocalVariableTable；名称会先去除首尾空白，
     * 空白名称会在转换阶段失败，不会退化为无变量名过滤；缺少调试变量表时不会命中。
     */
    val name: Array<String> = [],

    /**
     * 同类型变量序号过滤。
     *
     * 未显式指定 [index] 时使用；HEAD 模式同类型入口参数唯一时可保持默认值。
     */
    val ordinal: Int = -1,

    /**
     * 局部变量读写点查找切片。
     *
     * 仅 LOAD / STORE 模式生效，候选读写点会限制在 [Slice.from] 之后、[Slice.to] 之前。
     */
    val slice: Slice = Slice(),

    /**
     * 最小变量修改数。
     *
     * 大于 0 时实际修改数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 期望变量修改数。
     *
     * 非默认值且实际修改数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 最大变量修改数。
     *
     * 大于等于 0 时实际修改数不能超过该值。
     */
    val allow: Int = -1,

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,

    /**
     * 是否只匹配目标方法参数槽位。
     *
     * 为 `true` 时，HEAD 仍按入口参数解析；LOAD / STORE 会额外过滤掉非目标方法参数的局部变量槽位。
     */
    val argsOnly: Boolean = false,
)
