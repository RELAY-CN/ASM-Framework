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
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/** 验证系统属性开启的转换结果导出只针对实际改写的类，且不影响转换结果。 */
class AsmProcessorDumpTest {
    @TempDir
    lateinit var tempDir: Path

    @BeforeEach
    @AfterEach
    fun reset() {
        AsmRegistry.clear()
        System.clearProperty(AsmProcessor.DUMP_PROPERTY)
    }

    @Test
    fun dumpsOriginalAndTransformedBytesForChangedClasses() {
        TestMixins.register(Handler::class.java)
        System.setProperty(AsmProcessor.DUMP_PROPERTY, tempDir.toString())
        val input = targetBytes(TARGET)

        val output = AsmProcessor().transform(TARGET, input, source())

        assertNotSame(input, output)
        assertContentEquals(input, Files.readAllBytes(tempDir.resolve("before/$TARGET.class")))
        assertContentEquals(output, Files.readAllBytes(tempDir.resolve("after/$TARGET.class")))
    }

    @Test
    fun unmatchedClassesAreNotDumped() {
        TestMixins.register(Handler::class.java)
        System.setProperty(AsmProcessor.DUMP_PROPERTY, tempDir.toString())
        val other = "asm/dumpfixture/Other"
        val input = targetBytes(other)

        assertSame(input, AsmProcessor().transform(other, input, source()))
        assertFalse(Files.exists(tempDir.resolve("before")))
        assertFalse(Files.exists(tempDir.resolve("after")))
    }

    @Test
    fun dumpFailureDoesNotBreakTransformation() {
        TestMixins.register(Handler::class.java)
        val blocker = Files.writeString(tempDir.resolve("not-a-directory"), "x")
        System.setProperty(AsmProcessor.DUMP_PROPERTY, blocker.toString())
        val input = targetBytes(TARGET)

        val output = AsmProcessor().transform(TARGET, input, source())

        assertNotSame(input, output)
        assertFalse(Files.isDirectory(blocker))
    }

    @AsmMixin(TARGET)
    object Handler {
        @JvmStatic
        @AsmInject(method = "run()V", target = InjectionPoint.HEAD, require = 1)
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
        const val TARGET = "asm/dumpfixture/Target"
    }
}
