/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 注入处理器分组注解。
 *
 * ```kotlin
 * @Group(name = "version", min = 1, max = 1)
 * @ModifyConstant(method = "version()Ljava/lang/String;", constant = "old")
 * fun oldVersion(value: String) = "patched"
 * @Group(name = "version", min = 1, max = 1)
 * @ModifyConstant(method = "version()Ljava/lang/String;", constant = "new")
 * fun newVersion(value: String) = "patched"
 * ```
 * 以上成员放在同一个 [AsmMixin] 中。目标 `version()` 必须存在，组允许其中一种常量候选缺失。
 * 可执行对照：`AnnotationUsageDifferencesTest.groupAcceptsMissingConstantCandidate`、
 * `groupDoesNotMakeModifyConstantTargetMethodOptional`。
 * 行为测试：`FrameworkReliabilityTest.GroupInjectionCountScenarios.groupedModifyConstantAllowsFallbackCandidate`。
 *
 * 用于把同一个 Mixin 类中的多个注入、修改或重定向处理器合并为一个命中数契约。
 * 典型场景是多版本目标字节码适配：不同游戏版本可能只有其中一个候选处理器能命中，
 * 单个处理器允许 0 命中，但整个分组必须至少命中 [min] 次。
 *
 * ## 使用边界
 *
 * - [name] 必须非空白，同一个 Mixin 类内相同名称的分组会累计实际命中数。
 * - 未分组处理器仍保持原有默认契约：普通处理器默认至少命中一次。
 * - 分组处理器默认允许单个成员 0 命中，但不普遍放宽目标方法解析；例如 [ModifyConstant] 的目标方法仍必须存在。
 *   [WrapMethod] 对显式缺失方法专门按 0 命中参与组级累计。如果处理器自身显式配置 `require`、`allow` 或 `expect`，
 *   该处理器仍会先执行自身命中数校验。
 * - 同一分组内所有处理器的 [min]、[max] 与 [expect] 必须保持一致；[min] 与 [max] 必须非负，
 *   [min] 不得大于 [max]，[expect] 不得小于 `-1`，违反时转换阶段失败。
 * - [expect] 只输出警告，不阻断转换；[min] 与 [max] 会在转换阶段失败。
 *
 * @param name 分组名称；同名处理器共享同一个命中数契约
 * @param min 分组最小命中数；实际总命中数不足时转换失败
 * @param max 分组最大命中数；实际总命中数超过时转换失败
 * @param expect 分组期望命中数；非负且不一致时只输出警告
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Group(
    /**
     * 分组名称。
     *
     * 名称用于在同一个 Mixin 类内合并多个处理器的实际命中数，不能为空白。
     */
    val name: String,

    /**
     * 分组最小命中数。
     *
     * 默认至少需要同组任一候选命中一次，适合多版本二选一补丁；该值必须非负。
     */
    val min: Int = 1,

    /**
     * 分组最大命中数。
     *
     * 默认不限制最大命中数；可设为 `1` 表示多个候选中只允许一个命中，且不得小于 [min]。
     */
    val max: Int = Int.MAX_VALUE,

    /**
     * 分组期望命中数。
     *
     * `-1` 表示不检查；非负且实际命中数不一致时只输出警告，不阻断转换。
     */
    val expect: Int = -1,
)
