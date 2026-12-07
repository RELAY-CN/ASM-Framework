package kim.der.relaycn.asm.transformer

import kim.der.relaycn.asm.support.TestMixins

import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.api.annotation.Argument
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 从真实处理器入口验证参数检查与写帧共享目标 loader，而不是 handler loader。 */
class ClassfileTransformContextTest {
    @BeforeEach
    @AfterEach
    fun clearRegistry() = AsmRegistry.clear()

    @Test
    fun usesEntryResourcesForUnloadedBranchTypesAcrossValidationAndWriting() {
        val loader = ResourceOnlyLoader()
        TestMixins.register(Handler::class.java)
        val output = AsmProcessor().transform(TARGET, targetBytes(), kim.der.relaycn.asm.utils.transformer.ClassFileSource.fromLoader(loader))
        val node = ClassNode().also { ClassReader(output).accept(it, 0) }
        val calls = node.methods.single { it.name == "run" }.instructions.filterIsInstance<MethodInsnNode>()
        assertEquals(1, calls.count { it.name == "observe" && it.owner.endsWith("ClassfileTransformContextTest\$Handler") })
        assertEquals(0, loader.loads)
        assertEquals(1, loader.reads["fixture/OnlyA.class"])
        assertEquals(1, loader.reads["fixture/OnlyB.class"])
        assertTrue(node.methods.single { it.name == "run" }.maxStack > 0)
    }

    @AsmMixin(TARGET)
    object Handler {
        @JvmStatic
        @AsmInject(method = "run(ZLjava/lang/Runnable;)V", target = InjectionPoint.RETURN, require = 1)
        fun observe(@Argument(index = 1) value: Runnable) { value.run() }
    }

    private fun targetBytes(): ByteArray = ClassWriter(ClassWriter.COMPUTE_MAXS).apply {
        visit(Opcodes.V11, Opcodes.ACC_PUBLIC, TARGET, null, "java/lang/Object", null)
        visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "run", "(ZLjava/lang/Runnable;)V", null, null).apply {
            visitCode()
            val alternate = Label()
            val merge = Label()
            visitVarInsn(Opcodes.ILOAD, 0)
            visitJumpInsn(Opcodes.IFEQ, alternate)
            visitTypeInsn(Opcodes.NEW, "fixture/OnlyA")
            visitInsn(Opcodes.DUP)
            visitMethodInsn(Opcodes.INVOKESPECIAL, "fixture/OnlyA", "<init>", "()V", false)
            visitJumpInsn(Opcodes.GOTO, merge)
            visitLabel(alternate)
            visitTypeInsn(Opcodes.NEW, "fixture/OnlyB")
            visitInsn(Opcodes.DUP)
            visitMethodInsn(Opcodes.INVOKESPECIAL, "fixture/OnlyB", "<init>", "()V", false)
            visitLabel(merge)
            visitVarInsn(Opcodes.ASTORE, 1)
            visitInsn(Opcodes.RETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        visitEnd()
    }.toByteArray()

    private class ResourceOnlyLoader : ClassLoader(null) {
        var loads = 0
        val reads = mutableMapOf<String, Int>()
        private val files = listOf("fixture/OnlyA", "fixture/OnlyB").associateWith { name ->
            ClassWriter(0).apply {
                visit(Opcodes.V11, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", arrayOf("java/lang/Runnable"))
                visitEnd()
            }.toByteArray()
        }

        override fun getResourceAsStream(name: String): InputStream? {
            reads[name] = reads.getOrDefault(name, 0) + 1
            return files[name.removeSuffix(".class")]?.let(::ByteArrayInputStream)
                ?: ClassLoader.getPlatformClassLoader().getResourceAsStream(name)
        }

        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            loads++
            error("Transformation must not load $name")
        }
    }

    private companion object {
        const val TARGET = "fixture/OnlyTarget"
    }
}
