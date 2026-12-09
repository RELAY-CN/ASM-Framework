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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 audit 按目标分类报告结果，且不触发回调、不依赖类加载。 */
class AsmProcessorAuditTest {
    private val events = mutableListOf<String>()
    private val recorder = object : AsmTransformListener {
        override fun onTransformed(className: String, mixins: List<String>) { events += className }
        override fun onUnchanged(className: String, mixins: List<String>) { events += className }
        override fun onError(className: String, mixins: List<String>, error: Throwable) { events += className }
    }

    @BeforeEach
    @AfterEach
    fun reset() {
        AsmRegistry.clear()
        AsmProcessor.removeListener(recorder)
        events.clear()
    }

    @Test
    fun classifiesEveryExactTargetWithoutNotifyingListeners() {
        TestMixins.register(HeadMixin::class.java)
        TestMixins.register(EmptyMixin::class.java)
        TestMixins.register(BrokenMixin::class.java)
        TestMixins.register(AbsentMixin::class.java)
        AsmProcessor.addListener(recorder)

        assertEquals(setOf(CHANGED, EMPTY, BROKEN, ABSENT), AsmRegistry.defaultRegistry.exactTargets())
        val report = AsmProcessor().audit(source())

        assertEquals(listOf(CHANGED), report.transformed)
        assertEquals(listOf(EMPTY), report.unchanged)
        assertEquals(listOf(ABSENT), report.missing)
        assertEquals(setOf(BROKEN), report.failures.keys)
        assertTrue(report.failures.getValue(BROKEN) is AsmTransformException)
        assertTrue(report.unmatched.isEmpty())
        assertFalse(report.isClean)
        assertTrue(events.isEmpty(), "audit 不应触发回调：$events")
    }

    @Test
    fun explicitTargetsReportUnmatchedNamesAndCleanResult() {
        TestMixins.register(HeadMixin::class.java)

        val report = AsmProcessor().audit(source(), listOf(CHANGED, "asm/auditfixture/Nobody"))

        assertEquals(listOf(CHANGED), report.transformed)
        assertEquals(listOf("asm/auditfixture/Nobody"), report.unmatched)
        assertTrue(report.isClean)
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

    @AsmMixin(ABSENT)
    object AbsentMixin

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
        const val CHANGED = "asm/auditfixture/Changed"
        const val EMPTY = "asm/auditfixture/Empty"
        const val BROKEN = "asm/auditfixture/Broken"
        const val ABSENT = "asm/auditfixture/Absent"
    }
}
