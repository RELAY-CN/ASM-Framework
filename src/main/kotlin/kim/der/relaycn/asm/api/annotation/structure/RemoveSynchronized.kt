/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 移除方法同步注解。
 *
 * ```kotlin
 * @RemoveSynchronized("run()V")
 * fun removeLock() = Unit
 * ```
 * 位于 [AsmMixin] 类内；保留业务方法体，只移除方法锁和同步块的 monitor 语义，
 * 与 [ReplaceAllMethods] 丢弃原业务实现不同。原代码若依赖持锁才能调用 wait/notify，应先调整调用前提。
 * 行为测试：`FrameworkReliabilityTest.removeSynchronizedInTestClassRemovesFlagsAndKeepsBusinessState`。
 * `AnnotationUsageDifferencesTest.removeSynchronizedPreservesBodyAndRemovesMonitors` 同时断言方法同步标志、
 * MONITORENTER/MONITOREXIT 指令消失和业务计数仍递增；移除同步后不再保证多线程互斥。
 *
 * 用于移除目标方法的 `synchronized` 标志与相关的同步指令（例如 `MONITORENTER`）。
 * 目标方法不存在时转换失败，避免同步语义漂移后仍误以为补丁已经生效。
 *
 * @param method 目标方法签名；为空时处理 ASM 方法对应的目标方法
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class RemoveSynchronized(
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
