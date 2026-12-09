package kim.der.relaycn.asm.transformer

import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.utils.transformer.ClassFileSource
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 验证转换回调覆盖改写、未改写与失败三种结果，且回调异常不影响转换。 */
class AsmTransformListenerTest {
    private val events = mutableListOf<String>()
    private val recorder = object : AsmTransformListener {
        override fun onTransformed(className: String, mixins: List<String>) {
            events += "transformed $className ${mixins.size}"
        }

        override fun onUnchanged(className: String, mixins: List<String>) {
            events += "unchanged $className ${mixins.size}"
        }

        override fun onError(className: String, mixins: List<String>, error: Throwable) {
            events += "error $className"
        }
    }

    @BeforeEach
    @AfterEach
    fun reset() {
        AsmRegistry.clear()
        AsmProcessor.removeListener(recorder)
        AsmProcessor.removeListener(Throwing)
        events.clear()
    }

    @Test
    fun reportsTransformedUnchangedAndSkipsUnmatchedClasses() {
        AsmProcessor.addListener(recorder)
        AsmProcessor.addListener(recorder)
        TestMixins.register(HeadMixin::class.java)
        AsmProcessor().transform(TARGET, targetBytes(TARGET), source())
        AsmRegistry.clear()
        TestMixins.register(EmptyMixin::class.java)
        val bytes = targetBytes(TARGET)
        assertSame(bytes, AsmProcessor().transform(TARGET, bytes, source()))
        AsmProcessor().transform(OTHER, targetBytes(OTHER), source())

        assertEquals(listOf("transformed $TARGET 1", "unchanged $TARGET 1"), events)
    }

    @Test
    fun reportsFailureAndRethrowsOriginalException() {
        AsmProcessor.addListener(recorder)
        TestMixins.register(MissingMethodMixin::class.java)
        assertFailsWith<AsmTransformException> { AsmProcessor().transform(TARGET, targetBytes(TARGET), source()) }
        assertEquals(listOf("error $TARGET"), events)
    }

    @Test
    fun throwingListenerDoesNotBreakTransformationOrLaterListeners() {
        AsmProcessor.addListener(Throwing)
        AsmProcessor.addListener(recorder)
        TestMixins.register(HeadMixin::class.java)
        val input = targetBytes(TARGET)
        assertNotSame(input, AsmProcessor().transform(TARGET, input, source()))
        assertTrue("transformed $TARGET 1" in events)

        AsmProcessor.removeListener(recorder)
        events.clear()
        AsmProcessor().transform(TARGET, targetBytes(TARGET), source())
        assertTrue(events.isEmpty())
    }

    private object Throwing : AsmTransformListener {
        override fun onTransformed(className: String, mixins: List<String>) {
            throw IllegalStateException("listener boom")
        }
    }

    @AsmMixin(TARGET)
    object HeadMixin {
        @JvmStatic
        @AsmInject(method = "run()V", target = InjectionPoint.HEAD, require = 1)
        fun observe() {}
    }

    @AsmMixin(TARGET)
    object EmptyMixin

    @AsmMixin(TARGET)
    object MissingMethodMixin {
        @JvmStatic
        @AsmInject(method = "absent()V", target = InjectionPoint.HEAD, require = 1)
        fun observe() {}
    }

    private fun source(): ClassFileSource = ClassFileSource.fromLoader(javaClass.classLoader)

    private fun targetBytes(name: String): ByteArray = ClassWriter(ClassWriter.COMPUTE_MAXS).apply {
        visit(Opcodes.V11, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null)
        visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "run", "()V", null, null).apply {
            visitCode()
            visitInsn(Opcodes.RETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        visitEnd()
    }.toByteArray()

    private companion object {
        const val TARGET = "asm/listenerfixture/Target"
        const val OTHER = "asm/listenerfixture/Other"
    }
}
