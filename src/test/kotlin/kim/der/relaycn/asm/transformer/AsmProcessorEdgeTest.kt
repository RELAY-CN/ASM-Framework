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
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 导出、回调与 audit 的边界：未改写不导出、异常不被回调替换、坏输入、重复目标与致命错误。 */
class AsmProcessorEdgeTest {
    @TempDir
    lateinit var tempDir: Path

    private val events = mutableListOf<String>()
    private val recorder = object : AsmTransformListener {
        override fun onTransformed(className: String, mixins: List<String>) { events += "transformed $className" }
        override fun onUnchanged(className: String, mixins: List<String>) { events += "unchanged $className" }
        override fun onError(className: String, mixins: List<String>, error: Throwable) { events += "error $className" }
    }

    @BeforeEach
    @AfterEach
    fun reset() {
        AsmRegistry.clear()
        System.clearProperty(AsmProcessor.DUMP_PROPERTY)
        AsmProcessor.removeListener(recorder)
        AsmProcessor.removeListener(ThrowingOnError)
        events.clear()
    }

    @Test
    fun matchedButUnchangedClassIsNotDumped() {
        TestMixins.register(EmptyMixin::class.java)
        System.setProperty(AsmProcessor.DUMP_PROPERTY, tempDir.toString())
        val input = targetBytes(EMPTY)

        assertSame(input, AsmProcessor().transform(EMPTY, input, source()))
        assertFalse(Files.exists(tempDir.resolve("before")))
        assertFalse(Files.exists(tempDir.resolve("after")))
    }

    @Test
    fun throwingOnErrorListenerDoesNotReplaceOriginalFailure() {
        AsmProcessor.addListener(ThrowingOnError)
        AsmProcessor.addListener(recorder)
        TestMixins.register(BrokenMixin::class.java)

        val failure = assertFailsWith<AsmTransformException> {
            AsmProcessor().transform(BROKEN, targetBytes(BROKEN), source())
        }
        assertEquals(BROKEN, failure.className)
        assertEquals(listOf("error $BROKEN"), events, "后续回调仍应收到事件")
    }

    @Test
    fun malformedOrMismatchedInputReportsErrorAndPropagates() {
        AsmProcessor.addListener(recorder)
        TestMixins.register(HeadMixin::class.java)

        assertFails { AsmProcessor().transform(CHANGED, byteArrayOf(1, 2, 3), source()) }
        assertFails { AsmProcessor().transform(CHANGED, targetBytes(OTHER), source()) }
        assertEquals(listOf("error $CHANGED", "error $CHANGED"), events)
    }

    @Test
    fun auditOfEmptyRegistryIsClean() {
        val report = AsmProcessor().audit(source())
        assertTrue(report.transformed.isEmpty() && report.unmatched.isEmpty() && report.isClean)
    }

    @Test
    fun auditReportsDuplicateTargetsOnce() {
        TestMixins.register(HeadMixin::class.java)
        val report = AsmProcessor().audit(source(), listOf(CHANGED, CHANGED, OTHER, OTHER))
        assertEquals(listOf(CHANGED), report.transformed)
        assertEquals(listOf(OTHER), report.unmatched)
    }

    @Test
    fun auditIsolatesMatcherReadAndNameFailuresPerTarget() {
        TestMixins.register(HeadMixin::class.java)
        TestMixins.register(EmptyMixin::class.java)
        TestMixins.registerWithPathMatcher(EmptyMixin::class.java) { name ->
            if (name == BAD_MATCHER) throw IllegalStateException("matcher failed") else false
        }
        val files = mapOf(CHANGED to targetBytes(CHANGED), EMPTY to targetBytes(OTHER))
        val fallback = ClassFileSource.fromLoader(javaClass.classLoader)
        val source = ClassFileSource { name ->
            if (name == CHANGED_UNREADABLE) throw UncheckedIOException(java.io.IOException("disk"))
            files[name] ?: fallback.read(name)
        }
        TestMixins.registerWithPathMatcher(HeadMixin::class.java) { it == CHANGED_UNREADABLE }

        val report = AsmProcessor().audit(source, listOf(CHANGED, EMPTY, BAD_MATCHER, CHANGED_UNREADABLE))

        assertEquals(listOf(CHANGED), report.transformed)
        assertEquals(setOf(EMPTY, BAD_MATCHER, CHANGED_UNREADABLE), report.failures.keys)
        assertTrue(report.failures.getValue(BAD_MATCHER) is IllegalStateException)
        assertTrue(report.failures.getValue(CHANGED_UNREADABLE) is UncheckedIOException)
        assertTrue(report.failures.getValue(EMPTY) is IllegalArgumentException, "classfile 名称不符应记为失败")
    }

    @Test
    fun auditPropagatesFatalErrors() {
        TestMixins.register(HeadMixin::class.java)
        val fatal = OutOfMemoryError("simulated")
        val failure = assertFailsWith<OutOfMemoryError> {
            AsmProcessor().audit(ClassFileSource { throw fatal })
        }
        assertSame(fatal, failure)
    }

    @Test
    fun exactTargetsSnapshotIsReadOnlyAndDetached() {
        TestMixins.register(HeadMixin::class.java)
        val snapshot = AsmRegistry.defaultRegistry.exactTargets()
        TestMixins.register(EmptyMixin::class.java)
        AsmRegistry.clear()

        assertEquals(setOf(CHANGED), snapshot)
        @Suppress("UNCHECKED_CAST")
        assertFailsWith<UnsupportedOperationException> { (snapshot as MutableSet<String>).add(EMPTY) }
    }

    @Test
    fun listenerWithOnlyDefaultCallbacksIsANoOpOnEveryOutcome() {
        val silent = object : AsmTransformListener {}
        AsmProcessor.addListener(silent)
        try {
            TestMixins.register(HeadMixin::class.java)
            TestMixins.register(EmptyMixin::class.java)
            TestMixins.register(BrokenMixin::class.java)
            val input = targetBytes(EMPTY)
            AsmProcessor().transform(CHANGED, targetBytes(CHANGED), source())
            assertSame(input, AsmProcessor().transform(EMPTY, input, source()))
            assertFailsWith<AsmTransformException> { AsmProcessor().transform(BROKEN, targetBytes(BROKEN), source()) }
        } finally {
            AsmProcessor.removeListener(silent)
        }
    }

    @Test
    fun auditReportTextNamesProblemTargets() {
        TestMixins.register(EmptyMixin::class.java)
        TestMixins.register(BrokenMixin::class.java)

        val text = AsmProcessor().audit(source()).toString()

        assertTrue("transformed=0" in text, text)
        assertTrue(EMPTY in text && BROKEN in text, text)
    }

    private object ThrowingOnError : AsmTransformListener {
        override fun onError(className: String, mixins: List<String>, error: Throwable) {
            throw IllegalStateException("listener boom")
        }
    }

    @AsmMixin(CHANGED)
    object HeadMixin {
        @JvmStatic
        @AsmInject(method = "run()V", target = InjectionPoint.HEAD, require = 1)
        fun observe() {}
    }

    @AsmMixin(EMPTY)
    object EmptyMixin

    @AsmMixin(BROKEN)
    object BrokenMixin {
        @JvmStatic
        @AsmInject(method = "absent()V", target = InjectionPoint.HEAD, require = 1)
        fun observe() {}
    }

    private fun source(): ClassFileSource {
        val files = listOf(CHANGED, EMPTY, BROKEN).associateWith(::targetBytes)
        val fallback = ClassFileSource.fromLoader(javaClass.classLoader)
        return ClassFileSource { name -> files[name] ?: fallback.read(name) }
    }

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
        const val CHANGED = "asm/processoredge/Changed"
        const val EMPTY = "asm/processoredge/Empty"
        const val BROKEN = "asm/processoredge/Broken"
        const val OTHER = "asm/processoredge/Other"
        const val BAD_MATCHER = "asm/processoredge/BadMatcher"
        const val CHANGED_UNREADABLE = "asm/processoredge/Unreadable"
    }
}
