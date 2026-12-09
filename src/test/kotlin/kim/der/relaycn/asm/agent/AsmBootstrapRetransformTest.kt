package kim.der.relaycn.asm.agent

import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.support.TestMixins
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.lang.instrument.Instrumentation
import java.lang.instrument.UnmodifiableClassException
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 用伪造的 Instrumentation 验证已加载类的筛选、分批与失败隔离。 */
class AsmBootstrapRetransformTest {
    @BeforeEach
    @AfterEach
    fun clearRegistry() = AsmRegistry.clear()

    @Test
    fun retransformsOnlyMatchedModifiableClassesInBatches() {
        registerAll()
        val fake = FakeInstrumentation(failing = emptySet())

        val result = AsmBootstrap.retransformLoaded(fake.proxy, 2)

        assertEquals(listOf(listOf(TargetA::class.java, TargetB::class.java), listOf(TargetC::class.java)), fake.calls)
        assertEquals(listOf(TargetA::class.java, TargetB::class.java, TargetC::class.java), result.retransformed)
        assertTrue(result.failures.isEmpty())
    }

    @Test
    fun failedBatchIsRetriedOneByOneToIsolateTheFailingClass() {
        registerAll()
        val fake = FakeInstrumentation(failing = setOf(TargetB::class.java))

        val result = AsmBootstrap.retransformLoaded(fake.proxy, 2)

        assertEquals(
            listOf(
                listOf(TargetA::class.java, TargetB::class.java),
                listOf(TargetA::class.java),
                listOf(TargetB::class.java),
                listOf(TargetC::class.java),
            ),
            fake.calls,
        )
        assertEquals(listOf(TargetA::class.java, TargetC::class.java), result.retransformed)
        assertEquals(setOf(TargetB::class.java), result.failures.keys)
        assertTrue(result.failures.getValue(TargetB::class.java) is UnmodifiableClassException)
    }

    @Test
    fun rejectsNonPositiveBatchSize() {
        assertFailsWith<IllegalArgumentException> {
            AsmBootstrap.retransformLoaded(FakeInstrumentation(emptySet()).proxy, 0)
        }
    }

    private fun registerAll() {
        TestMixins.register(MixinA::class.java)
        TestMixins.register(MixinB::class.java)
        TestMixins.register(MixinC::class.java)
        TestMixins.register(MixinLocked::class.java)
    }

    private class FakeInstrumentation(private val failing: Set<Class<*>>) {
        val calls = mutableListOf<List<Class<*>>>()
        private val loaded: Array<Class<*>> = arrayOf(
            TargetA::class.java,
            Unmatched::class.java,
            TargetB::class.java,
            Locked::class.java,
            IntArray::class.java,
            TargetC::class.java,
        )

        val proxy: Instrumentation = Proxy.newProxyInstance(
            Instrumentation::class.java.classLoader,
            arrayOf(Instrumentation::class.java),
            InvocationHandler { _, method, args ->
                when (method.name) {
                    "getAllLoadedClasses" -> loaded
                    // 与 JVM 规范一致：数组不可修改。
                    "isModifiableClass" -> args[0] != Locked::class.java && !(args[0] as Class<*>).isArray
                    "retransformClasses" -> {
                        @Suppress("UNCHECKED_CAST")
                        val batch = (args[0] as Array<Class<*>>).toList()
                        calls += batch
                        if (batch.any { it in failing }) throw UnmodifiableClassException("rejected")
                        null
                    }
                    else -> throw UnsupportedOperationException(method.name)
                }
            },
        ) as Instrumentation
    }

    class TargetA
    class TargetB
    class TargetC
    class Unmatched
    class Locked

    @AsmMixin("kim/der/relaycn/asm/agent/AsmBootstrapRetransformTest\$TargetA")
    object MixinA

    @AsmMixin("kim/der/relaycn/asm/agent/AsmBootstrapRetransformTest\$TargetB")
    object MixinB

    @AsmMixin("kim/der/relaycn/asm/agent/AsmBootstrapRetransformTest\$TargetC")
    object MixinC

    @AsmMixin("kim/der/relaycn/asm/agent/AsmBootstrapRetransformTest\$Locked")
    object MixinLocked
}
