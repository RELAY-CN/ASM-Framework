package kim.der.relaycn.asm.injector.util

import kim.der.relaycn.asm.utils.transformer.ClassFileSource
import kim.der.relaycn.asm.utils.transformer.ClassHierarchy
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 验证 SimpleVerifier 的间接反射入口同样被截断；测试类型只有 classfile，没有 JVM Class。 */
class ParameterBindingValidatorClassfileTest {
    @Test
    fun acceptsInterfaceArrayAndElementMergesWithoutLoadingClasses() {
        for (array in listOf(false, true)) {
            for (element in if (array) listOf(false, true) else listOf(false)) {
                val loader = ResourceOnlyLoader()
                val owner = owner()
                val method = mergedMethod(array, element, incompatible = false)
                ParameterBindingValidator.validate(method, owner, ClassHierarchy(ClassFileSource.fromLoader(loader), owner))
                assertEquals(0, loader.loads)
            }
        }
    }

    @Test
    fun rejectsOneIncompatibleBranchEvenThoughJvmInterfaceVerificationIsPermissive() {
        for (array in listOf(false, true)) {
            val loader = ResourceOnlyLoader()
            val owner = owner()
            assertFailsWith<ParameterBindingException> {
                ParameterBindingValidator.validate(
                    mergedMethod(array, element = false, incompatible = true), owner,
                    ClassHierarchy(ClassFileSource.fromLoader(loader), owner),
                )
            }
            assertEquals(0, loader.loads)
        }
    }

    @Test
    fun validatesAgainstCurrentInterfaceOwnerInsteadOfItsStaleResource() {
        val loader = ResourceOnlyLoader()
        val owner = owner().apply {
            name = "fixture/ChildInterface"
            access = Opcodes.ACC_PUBLIC or Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT
            interfaces.add("fixture/I")
        }
        val method = MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "bind", "(Lfixture/ChildInterface;)V", null, null)
        method.instructions.add(ParameterBindingValidator.Load(Type.getObjectType("fixture/I"), 0))
        method.instructions.add(InsnNode(Opcodes.POP))
        method.instructions.add(InsnNode(Opcodes.RETURN))
        val hierarchy = ClassHierarchy(ClassFileSource.fromLoader(loader), owner)
        ParameterBindingValidator.validate(method, owner, hierarchy)
        owner.interfaces.clear()
        assertFailsWith<ParameterBindingException> { ParameterBindingValidator.validate(method, owner, hierarchy) }
        assertEquals(0, loader.loads)
    }

    private fun mergedMethod(array: Boolean, element: Boolean, incompatible: Boolean): MethodNode {
        val prefix = if (array) "[" else ""
        val second = if (incompatible) "C" else "B"
        return MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "bind", "(Z${prefix}Lfixture/A;${prefix}Lfixture/$second;)V", null, null).apply {
            val alternate = LabelNode()
            val merge = LabelNode()
            instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
            instructions.add(JumpInsnNode(Opcodes.IFEQ, alternate))
            instructions.add(VarInsnNode(Opcodes.ALOAD, 1))
            instructions.add(JumpInsnNode(Opcodes.GOTO, merge))
            instructions.add(alternate)
            instructions.add(VarInsnNode(Opcodes.ALOAD, 2))
            instructions.add(merge)
            if (element) {
                instructions.add(InsnNode(Opcodes.ICONST_0))
                instructions.add(InsnNode(Opcodes.AALOAD))
            }
            instructions.add(VarInsnNode(Opcodes.ASTORE, 3))
            val expected = Type.getType("${if (array && !element) "[" else ""}Lfixture/I;")
            instructions.add(ParameterBindingValidator.Load(expected, 3))
            // 真实的调用指令会走 SimpleVerifier.isSubTypeOf，不能仅验证最终 accepts 分支。
            instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, "fixture/Handler", "accept", "(${expected.descriptor})V", false))
            instructions.add(InsnNode(Opcodes.RETURN))
        }
    }

    private fun owner(): ClassNode = ClassNode().apply {
        name = "fixture/Target"
        superName = "java/lang/Object"
        access = Opcodes.ACC_PUBLIC
    }

    private class ResourceOnlyLoader : ClassLoader(null) {
        var loads = 0
        private val files = mapOf(
            "java/lang/Object" to bytes("java/lang/Object", null),
            "fixture/I" to bytes("fixture/I", isInterface = true),
            "fixture/A" to bytes("fixture/A", interfaces = arrayOf("fixture/I")),
            "fixture/B" to bytes("fixture/B", interfaces = arrayOf("fixture/I")),
            "fixture/C" to bytes("fixture/C"),
            "fixture/ChildInterface" to bytes("fixture/ChildInterface", isInterface = true),
        )

        override fun getResourceAsStream(name: String): InputStream? = files[name.removeSuffix(".class")]?.let(::ByteArrayInputStream)
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            loads++
            error("Type verification must not load $name")
        }
    }

    private companion object {
        fun bytes(name: String, parent: String? = "java/lang/Object", interfaces: Array<String> = emptyArray(), isInterface: Boolean = false): ByteArray =
            ClassWriter(0).apply {
                visit(Opcodes.V11, Opcodes.ACC_PUBLIC or if (isInterface) Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT else 0,
                    name, null, parent, interfaces)
                visitEnd()
            }.toByteArray()
    }
}
