package kim.der.relaycn.asm.transformer

import kim.der.relaycn.asm.utils.transformer.ClassFileSource
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame

class StaticCallRedirectsClassfileTest {
    @Test
    fun readsRuleAndBridgeWithUnavailableSignatureTypesAndThrowingInitializers() {
        val loader = ResourceOnlyLoader(bridgeBytes())
        val rules = StaticCallRedirects(ruleBytes(), ClassFileSource.fromLoader(loader))
        val output = rules.transform(callerBytes())
        val node = ClassNode().also { ClassReader(output).accept(it, 0) }
        val calls = node.methods.single().instructions.filterIsInstance<MethodInsnNode>()
        assertEquals(listOf("fixture/Bridge", "fixture/Original", "fixture/Original"), calls.map { it.owner })
        assertEquals(listOf("(Lmissing/Input;)Lmissing/Output;", "()V", "()V"), calls.map { it.desc })
        assertFalse(rules.matches("fixture/Original", "<clinit>", "()V"))
        assertSame(output, rules.transform(output))
        assertEquals(0, loader.loads)
    }

    @Test
    fun rejectsMissingPrivateInterfaceOrMismatchedBridge() {
        assertFailsWith<IllegalStateException> {
            StaticCallRedirects(ruleBytes(), ClassFileSource.fromLoader(ResourceOnlyLoader(null)))
        }
        for (access in listOf(0, Opcodes.ACC_PUBLIC or Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT)) {
            assertFailsWith<IllegalArgumentException> {
                StaticCallRedirects(ruleBytes(), ClassFileSource.fromLoader(ResourceOnlyLoader(bridgeBytes(access))))
            }
        }
        assertFailsWith<IllegalArgumentException> {
            StaticCallRedirects(ruleBytes(), ClassFileSource.fromLoader(ResourceOnlyLoader(bridgeBytes(name = "fixture/Other"))))
        }
    }

    private fun ruleBytes(): ByteArray = ClassWriter(0).apply {
        visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "fixture/Rule", null, "java/lang/Object", null)
        visitAnnotation(ANNOTATION_DESCRIPTOR, false).apply {
            visitArray("owners").apply { visit(null, "fixture/Original"); visitEnd() }
            visit("bridge", Type.getObjectType("fixture/Bridge"))
            visitEnd()
        }
        visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null).apply {
            visitCode(); visitInsn(Opcodes.ACONST_NULL); visitInsn(Opcodes.ATHROW); visitMaxs(1, 0); visitEnd()
        }
        visitEnd()
    }.toByteArray()

    private fun bridgeBytes(access: Int = Opcodes.ACC_PUBLIC, name: String = "fixture/Bridge"): ByteArray = ClassWriter(0).apply {
        visit(Opcodes.V11, access, name, null, "java/lang/Object", null)
        visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "convert", "(Lmissing/Input;)Lmissing/Output;", null, null).apply {
            visitCode(); visitInsn(Opcodes.ACONST_NULL); visitInsn(Opcodes.ARETURN); visitMaxs(1, 1); visitEnd()
        }
        visitMethod(Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC, "hidden", "()V", null, null).apply {
            visitCode(); visitInsn(Opcodes.RETURN); visitMaxs(0, 0); visitEnd()
        }
        visitMethod(Opcodes.ACC_PUBLIC, "instance", "()V", null, null).apply {
            visitCode(); visitInsn(Opcodes.RETURN); visitMaxs(0, 1); visitEnd()
        }
        visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null).apply {
            visitCode(); visitInsn(Opcodes.ACONST_NULL); visitInsn(Opcodes.ATHROW); visitMaxs(1, 0); visitEnd()
        }
        visitEnd()
    }.toByteArray()

    private fun callerBytes(): ByteArray = ClassWriter(0).apply {
        visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "fixture/Caller", null, "java/lang/Object", null)
        visitMethod(Opcodes.ACC_STATIC, "run", "()V", null, null).apply {
            visitCode()
            visitInsn(Opcodes.ACONST_NULL)
            visitMethodInsn(Opcodes.INVOKESTATIC, "fixture/Original", "convert", "(Lmissing/Input;)Lmissing/Output;", false)
            visitInsn(Opcodes.POP)
            for (method in listOf("hidden", "instance")) {
                visitMethodInsn(Opcodes.INVOKESTATIC, "fixture/Original", method, "()V", false)
            }
            visitInsn(Opcodes.RETURN)
            visitMaxs(1, 0)
            visitEnd()
        }
        visitEnd()
    }.toByteArray()

    private class ResourceOnlyLoader(private val bridge: ByteArray?) : ClassLoader(null) {
        var loads = 0
        override fun getResourceAsStream(name: String): InputStream? = when (name) {
            "fixture/Bridge.class" -> bridge?.let(::ByteArrayInputStream)
            ANNOTATION_RESOURCE -> StaticCallRedirectsClassfileTest::class.java.classLoader.getResourceAsStream(name)
            else -> null
        }
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            loads++
            error("Metadata must not load $name")
        }
    }

    private companion object {
        const val ANNOTATION_DESCRIPTOR = "Lkim/der/relaycn/asm/api/annotation/RedirectStaticOwner;"
        const val ANNOTATION_RESOURCE = "kim/der/relaycn/asm/api/annotation/RedirectStaticOwner.class"
    }
}
