/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 修改常量注解。
 *
 * ```kotlin
 * @ModifyConstant(method = "value()Ljava/lang/String;", constant = "raw")
 * fun change(value: String) = "changed"
 * ```
 * 位于 [AsmMixin] handler 中；这里只选常量加载，不会截获方法计算出的同值结果。
 * [ModifyExpressionValue] 还支持调用结果等表达式；普通 AsmInject CONSTANT REPLACE 的 handler 不接收原常量。
 * 行为测试：`FrameworkReliabilityTest.modifyConstantInTestB0RewritesStaticFinalStringLiteralOnly`。
 * 需要只改局部片段时可组合 `slice = Slice(from = At(InjectionPoint.INVOKE, target = "example/Target.start()V"),
 * to = At(InjectionPoint.INVOKE, target = "example/Target.end()V"))`；两个边界调用保留，只有区间内常量参与匹配。
 * 可浏览示例：`AnnotationUsageDifferencesTest.constantSlicePreservesOutsideValuesAndBoundaryCalls`。
 *
 * 用于修改目标方法中的常量值（语义参考 Mixin 的 `@ModifyConstant`）。
 * 当前实现会遍历字节码中的常量指令，并在匹配时用 ASM 方法返回值替换原常量。
 * 支持 `LDC` 字符串、数字、类字面量（handler 使用 `Class<*>` / `java.lang.Class`）、
 * 方法类型字面量（handler 使用 `java.lang.invoke.MethodType`）
 * 与方法句柄字面量（handler 使用 `java.lang.invoke.MethodHandle`），以及动态常量、
 * `ACONST_NULL`、`ICONST_*`、`LCONST_*`、`FCONST_*`、`DCONST_*`、`BIPUSH` 与 `SIPUSH`
 * 形式的常量加载。显式 [constant] 为 `"true"` 或 `"false"` 时，`ICONST_1` 或 `ICONST_0`
 * 按 boolean 匹配，同文的 `LDC String` 仍按字符串匹配。handler 签名决定哪些候选参与计数。
 *
 * ASM 方法要求：
 *
 * - 第一个参数接收原始常量值，后续参数可按顺序接收目标方法的部分参数；`ACONST_NULL` 常量可由任意引用类型接收
 * - 如果下一条实际指令是 `ARETURN`，替换 `null` 的结果按目标方法返回类型校验，声明为较宽类型的结果会按需收窄。
 *   其他位置仍按首参类型恢复引用栈类型，应按使用处声明具体的可空类型。
 * - 返回类型必须与被修改常量的类型一致；当常量类型为引用或数组时，返回值可为该常量类型的可赋值子类型，也可用 `Any` / `Object` 作为泛型引用返回类型
 * - [slice] 可把候选常量限制在 [Slice.from] / [Slice.to] 的 [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、
 *   [InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界之间；边界指令本身不参与匹配，且 [ordinal] 会在切片内重新计数
 * - 默认 [At] 表示未声明边界；一旦在 [slice] 中声明上述任一边界，[At.target] 必须非空，且字段边界必须包含字段名，避免宽匹配把切片锚到错误字段
 * - [method] 为空时，对每个同名重载分别应用 [slice]、常量过滤、签名校验和 [ordinal]，多个重载命中时需要显式指定 [method]
 * - handler 首参、返回类型和追加的目标参数都要兼容，只有兼容的常量才计入 [ordinal] 或命中数
 * - [require] / [allow] 可约束实际替换的常量数量，目标字节码漂移时会在转换阶段失败
 * - [expect] 用于调试期望命中数，不一致时只输出警告，不阻断转换
 *
 * @param method 目标方法签名；为空时按 handler 名称和签名兼容规则推断唯一同名目标方法
 * @param constant 常量匹配过滤；为空时不做值过滤（仅按类型匹配）；`"true"` / `"false"` 可匹配 boolean 常量；`"null"` 可匹配 `ACONST_NULL`；
 * 类字面量可使用 internal name 或 binary name，例如 `java/lang/String` 或 `java.lang.String`；
 * 方法类型常量可使用 JVM 方法描述符，例如 `(I)Ljava/lang/String;`；
 * 方法句柄常量可使用 `owner.name(desc)`，例如 `java/lang/String.valueOf(I)Ljava/lang/String;`；
 * 动态常量可使用常量名或 `name:descriptor`，例如 `dynamicText:Ljava/lang/String;`
 * @param ordinal 匹配常量序号；`-1` 表示修改全部匹配常量，`0` 及以上表示只修改第 N 个匹配常量
 * @param slice 切片范围；当前常量修改支持用 [Slice.from] / [Slice.to] 的 [InjectionPoint.INVOKE]、
 * [InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界缩小查找范围；
 * 显式声明这些边界时 [At.target] 必须非空，字段边界还必须包含字段名
 * @param require 最小命中数；大于 0 时实际命中数必须不少于该值
 * @param expect 期望命中数；设置为非默认值时不一致会输出警告
 * @param allow 最大命中数；大于等于 0 时实际命中数不能超过该值
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class ModifyConstant(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时按 handler 名称、常量过滤和签名兼容性推断唯一目标方法。
     */
    val method: String = "",

    /**
     * 常量文本过滤。
     *
     * 为空时只按 handler 类型筛选；可写字符串、数字、`true` / `false`、`null`、类名、方法类型或方法句柄签名。
     */
    val constant: String = "",

    /**
     * 匹配常量序号过滤。
     *
     * `-1` 表示修改所有匹配常量；`0` 及以上表示只修改第 N 个匹配常量。
     */
    val ordinal: Int = -1,

    /**
     * 常量查找切片。
     *
     * 候选常量会限制在 [Slice.from] 之后、[Slice.to] 之前，边界指令本身不参与匹配。
     * 默认 [At] 表示未声明边界；显式声明边界时 [At.target] 必须非空，字段边界还必须包含字段名。
     */
    val slice: Slice = Slice(),

    /**
     * 最小常量修改数。
     *
     * 大于 0 时实际修改数不足会使转换失败。
     */
    val require: Int = 0,

    /**
     * 期望常量修改数。
     *
     * 非默认值且实际修改数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = 1,

    /**
     * 最大常量修改数。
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
)
