/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 移除方法注解。
 *
 * ```kotlin
 * @RemoveMethod("legacy()V")
 * fun removeLegacy() = Unit
 * ```
 * 位于 [AsmMixin] 类内。删除声明而不是像 [Overwrite] 那样替换实现；
 * [AsmDelete] 则在所有注入后统一删除并执行额外冲突检查。本注解不重写其他调用点，
 * 只能用于目标初次定义前或离线转换，不可通过 JVM redefine 删除已加载的方法。
 * 行为测试：`FrameworkReliabilityTest.removeMethodRemovesTargetMethod`、`asmDeleteRunsAfterInPlaceMethodTransformations`。
 *
 * 用于在 ASM 类中标记需要移除的目标方法。
 * 目标方法不存在时转换失败，避免删除治理在目标字节码漂移后静默失效。
 *
 * @param method 目标方法签名；为空时移除 ASM 方法对应的目标方法
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class RemoveMethod(
    /**
     * 目标方法 JVM 签名。
     *
     * 为空时使用被标注 ASM 方法自身的方法名与描述符。
     */
    val method: String = "",

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)
