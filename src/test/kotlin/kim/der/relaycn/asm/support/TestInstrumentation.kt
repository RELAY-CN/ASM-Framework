/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.support

import java.lang.instrument.Instrumentation
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

/**
 * 供 retransform 测试使用的伪造 [Instrumentation]，不需要启动 Agent 或子 JVM。
 *
 * 只实现 `getAllLoadedClasses()`、`isModifiableClass(Class)` 与 `retransformClasses(Class...)`；
 * 调用其他方法会抛出带方法名的 [UnsupportedOperationException]，避免测试悄悄依赖未模拟的行为。
 * 与 JVM 规范一致，数组和基本类型总是不可修改。
 *
 * @param loaded `getAllLoadedClasses()` 返回的类，按此顺序处理
 * @param unmodifiable 额外视为不可修改的类
 * @param onRetransform 每次 `retransformClasses` 调用时执行，可抛出异常模拟失败
 * @author Codex
 * @date 2026-12-10
 */
internal class TestInstrumentation(
    private val loaded: Array<Class<*>>,
    private val unmodifiable: Set<Class<*>> = emptySet(),
    private val onRetransform: (List<Class<*>>) -> Unit = {},
) {
    /** 每次 `retransformClasses` 收到的批次，按调用顺序记录。 */
    val calls = mutableListOf<List<Class<*>>>()

    /** 传给被测代码的代理实例。 */
    val instrumentation: Instrumentation = Proxy.newProxyInstance(
        Instrumentation::class.java.classLoader,
        arrayOf(Instrumentation::class.java),
        InvocationHandler { _, method, args ->
            when (method.name) {
                "getAllLoadedClasses" -> loaded
                "isModifiableClass" -> (args[0] as Class<*>).let { !it.isArray && !it.isPrimitive && it !in unmodifiable }
                "retransformClasses" -> {
                    @Suppress("UNCHECKED_CAST")
                    val batch = (args[0] as Array<Class<*>>).toList()
                    calls += batch
                    onRetransform(batch)
                    null
                }
                else -> throw UnsupportedOperationException("TestInstrumentation does not simulate ${method.name}")
            }
        },
    ) as Instrumentation
}
