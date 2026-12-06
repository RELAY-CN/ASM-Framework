package kim.der.relaycn.asm.utils.transformer

import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SafeClassMethodReaderTest {
    @Test
    fun readsMethodsWithUnavailableSignatureTypesAndBothAnnotationVisibilities() {
        val bytes = classfile()
        var loads = 0
        val loader = object : ClassLoader(null) {
            override fun getResourceAsStream(name: String): InputStream? =
                if (name == "fixture/Handler.class") ByteArrayInputStream(bytes) else null

            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                loads++
                error("Reading methods must not load $name")
            }
        }
        val methods = SafeClassMethodReader.readMethods("fixture/Handler", ClassFileSource.fromLoader(loader))
        assertEquals(listOf("handle", "<clinit>"), methods.map { it.name })
        assertEquals("(Lmissing/Input;)Lmissing/Output;", methods.first().desc)
        assertTrue(SafeClassMethodReader.hasAnnotation(methods.first(), "Lmissing/Visible;"))
        assertTrue(SafeClassMethodReader.hasAnnotation(methods.first(), "Lmissing/Invisible;"))
        assertEquals("payload", SafeClassMethodReader.getAnnotationValue(methods.first(), "Lmissing/Invisible;", "value"))
        assertEquals(0, loads)
    }

    @Test
    fun propagatesMissingMalformedAndMismatchedClassfiles() {
        assertFailsWith<IllegalStateException> {
            SafeClassMethodReader.readMethods("fixture/Missing", ClassFileSource { null })
        }
        assertFailsWith<IndexOutOfBoundsException> { SafeClassMethodReader.readMethods(byteArrayOf(1, 2, 3)) }
        assertFailsWith<IllegalStateException> {
            SafeClassMethodReader.readMethods("fixture/Wrong", ClassFileSource { classfile() })
        }
    }

    private fun classfile(): ByteArray = ClassWriter(0).apply {
        visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "fixture/Handler", null, "java/lang/Object", null)
        visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "handle", "(Lmissing/Input;)Lmissing/Output;", null, null).apply {
            visitAnnotation("Lmissing/Visible;", true).visitEnd()
            visitAnnotation("Lmissing/Invisible;", false).apply { visit("value", "payload"); visitEnd() }
            visitCode()
            visitInsn(Opcodes.ACONST_NULL)
            visitInsn(Opcodes.ARETURN)
            visitMaxs(1, 1)
            visitEnd()
        }
        visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null).apply {
            visitCode()
            visitInsn(Opcodes.ACONST_NULL)
            visitInsn(Opcodes.ATHROW)
            visitMaxs(1, 0)
            visitEnd()
        }
        visitEnd()
    }.toByteArray()
}
