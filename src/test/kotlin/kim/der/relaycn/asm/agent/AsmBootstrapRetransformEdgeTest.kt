package kim.der.relaycn.asm.agent

import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.support.TestMixins
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.lang.instrument.Instrumentation
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * retransform 的边界：匹配器失败、链接错误隔离、致命错误传播、空候选与大批次。
 *
 * “未安装时抛异常”不在此验证：同一测试 JVM 中的契约测试会安装 Agent，结果依赖执行顺序。
 */
class AsmBootstrapRetransformEdgeTest {
    @BeforeEach
    @AfterEach
    fun clearRegistry() = AsmRegistry.clear()

    @Test
    fun throwingMatcherIsRecordedAndOtherClassesStillRetransform() {
        TestMixins.register(MixinA::class.java)
        TestMixins.register(MixinC::class.java)
        val sentinel = IllegalStateException("matcher failed")
        TestMixins.registerWithPathMatcher(MixinA::class.java) { name ->
            if (name == internal(TargetB::class.java)) throw sentinel else false
        }
        val fake = FakeInstrumentation(arrayOf(TargetA::class.java, TargetB::class.java, TargetC::class.java))

        val result = AsmBootstrap.retransformLoaded(fake.proxy, 10)

        assertEquals(listOf(listOf(TargetA::class.java, TargetC::class.java)), fake.calls)
        assertEquals(listOf(TargetA::class.java, TargetC::class.java), result.retransformed)
        assertSame(sentinel, result.failures[TargetB::class.java])
    }

    @Test
    fun linkageErrorIsIsolatedToTheOffendingClass() {
        registerAll()
        val fake = FakeInstrumentation(arrayOf(TargetA::class.java, TargetB::class.java, TargetC::class.java)) { batch ->
            if (TargetB::class.java in batch) throw ClassFormatError("bad bytes")
        }

        val result = AsmBootstrap.retransformLoaded(fake.proxy, 3)

        assertEquals(listOf(TargetA::class.java, TargetC::class.java), result.retransformed)
        assertTrue(result.failures[TargetB::class.java] is ClassFormatError)
    }

    @Test
    fun fatalVirtualMachineErrorPropagates() {
        registerAll()
        val fatal = InternalError("fatal")
        val fake = FakeInstrumentation(arrayOf(TargetA::class.java)) { throw fatal }

        assertSame(fatal, assertFailsWith<InternalError> { AsmBootstrap.retransformLoaded(fake.proxy, 1) })
    }

    @Test
    fun nothingMatchedMeansNoRetransformCall() {
        val fake = FakeInstrumentation(arrayOf(TargetA::class.java, IntArray::class.java))

        val result = AsmBootstrap.retransformLoaded(fake.proxy, 1)

        assertTrue(fake.calls.isEmpty())
        assertTrue(result.retransformed.isEmpty() && result.failures.isEmpty())
    }

    @Test
    fun batchLargerThanCandidatesUsesOneCall() {
        registerAll()
        val fake = FakeInstrumentation(arrayOf(TargetA::class.java, TargetB::class.java, TargetC::class.java))

        AsmBootstrap.retransformLoaded(fake.proxy, Int.MAX_VALUE)

        assertEquals(1, fake.calls.size)
        assertEquals(3, fake.calls.single().size)
    }

    private fun registerAll() {
        TestMixins.register(MixinA::class.java)
        TestMixins.register(MixinB::class.java)
        TestMixins.register(MixinC::class.java)
    }

    private fun internal(type: Class<*>): String = type.name.replace('.', '/')

    private class FakeInstrumentation(
        private val loaded: Array<Class<*>>,
        private val onRetransform: (List<Class<*>>) -> Unit = {},
    ) {
        val calls = mutableListOf<List<Class<*>>>()

        val proxy: Instrumentation = Proxy.newProxyInstance(
            Instrumentation::class.java.classLoader,
            arrayOf(Instrumentation::class.java),
            InvocationHandler { _, method, args ->
                when (method.name) {
                    "getAllLoadedClasses" -> loaded
                    "isModifiableClass" -> !(args[0] as Class<*>).isArray
                    "retransformClasses" -> {
                        @Suppress("UNCHECKED_CAST")
                        val batch = (args[0] as Array<Class<*>>).toList()
                        calls += batch
                        onRetransform(batch)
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

    @AsmMixin("kim/der/relaycn/asm/agent/AsmBootstrapRetransformEdgeTest\$TargetA")
    object MixinA

    @AsmMixin("kim/der/relaycn/asm/agent/AsmBootstrapRetransformEdgeTest\$TargetB")
    object MixinB

    @AsmMixin("kim/der/relaycn/asm/agent/AsmBootstrapRetransformEdgeTest\$TargetC")
    object MixinC
}
