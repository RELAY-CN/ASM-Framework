package kim.der.relaycn.asm.utils.transformer

import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.ClassNode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 使用纯 classfile 验证继承关系；这些类型不在测试 JVM 的加载路径中。 */
class ClassHierarchyTest {
    @Test
    fun supportsInterfacesAndArrayCovarianceWithoutLoadingClasses() {
        val source = source()
        val hierarchy = ClassHierarchy(source)
        assertTrue(hierarchy.isAssignableFrom(type("I"), type("A")))
        assertTrue(hierarchy.isAssignableFrom(type("I"), type("B")))
        assertFalse(hierarchy.isAssignableFrom(type("I"), type("C")))
        assertEquals("fixture/I", hierarchy.commonSuperClass("fixture/I", "fixture/I"))
        assertEquals("fixture/I", hierarchy.commonSuperClass("fixture/I", "fixture/A"))
        assertTrue(hierarchy.isAssignableFrom(array("I"), array("A")))
        assertFalse(hierarchy.isAssignableFrom(array("A"), array("I")))
        assertEquals("[Lfixture/Base;", hierarchy.commonSuperClass("[Lfixture/A;", "[Lfixture/B;"))
        assertEquals("[Ljava/lang/Object;", hierarchy.commonSuperClass("[[I", "[[J"))
        assertEquals("java/lang/Object", hierarchy.commonSuperClass("[I", "[J"))
        assertTrue(hierarchy.isAssignableFrom(Type.getType("[Ljava/lang/Object;"), Type.getType("[[I")))
        assertFalse(hierarchy.isAssignableFrom(Type.getType("[Ljava/lang/Object;"), Type.getType("[I")))
        for (parent in listOf("java/lang/Object", "java/lang/Cloneable", "java/io/Serializable")) {
            assertTrue(hierarchy.isAssignableFrom(Type.getObjectType(parent), Type.getType("[I")))
        }
    }

    @Test
    fun rejectsMissingMismatchedAndCyclicHierarchyInsteadOfGuessingObject() {
        val files = files()
        val hierarchy = ClassHierarchy(ClassFileSource(files::get))
        assertFailsWith<IllegalStateException> { hierarchy.isAssignableFrom(type("I"), type("Missing")) }
        files["fixture/Missing"] = bytes("fixture/Missing", interfaces = arrayOf("fixture/I"))
        assertTrue(hierarchy.isAssignableFrom(type("I"), type("Missing")))

        files["fixture/Wrong"] = bytes("fixture/Other")
        assertFailsWith<IllegalStateException> { hierarchy.isAssignableFrom(type("I"), type("Wrong")) }
        files["fixture/CycleA"] = bytes("fixture/CycleA", "fixture/CycleB")
        files["fixture/CycleB"] = bytes("fixture/CycleB", "fixture/CycleA")
        val failure = assertFailsWith<IllegalStateException> {
            hierarchy.commonSuperClass("fixture/CycleA", "fixture/C")
        }
        assertTrue(failure.message.orEmpty().contains("Cyclic"))
    }

    @Test
    fun observesCurrentNodeChangesAndKeepsSourcesIsolated() {
        val current = ClassNode().apply {
            name = "fixture/C"
            superName = "java/lang/Object"
            access = Opcodes.ACC_PUBLIC
        }
        val first = ClassHierarchy(source(), current)
        val second = ClassHierarchy(source())
        assertFalse(first.isAssignableFrom(type("I"), type("C")))
        current.interfaces.add("fixture/I")
        assertTrue(first.isAssignableFrom(type("I"), type("C")))
        assertFalse(second.isAssignableFrom(type("I"), type("C")))
        current.interfaces.clear()
        assertFalse(first.isAssignableFrom(type("I"), type("C")))
    }

    @Test
    fun handlesDeepAndDiamondHierarchiesWithoutStackOverflow() {
        val files = files()
        repeat(2000) { index ->
            files["fixture/Deep$index"] = bytes("fixture/Deep$index", if (index == 0) "fixture/A" else "fixture/Deep${index - 1}")
        }
        files["fixture/J"] = bytes("fixture/J", interfaces = arrayOf("fixture/I"), isInterface = true)
        files["fixture/K"] = bytes("fixture/K", interfaces = arrayOf("fixture/I"), isInterface = true)
        files["fixture/Diamond"] = bytes("fixture/Diamond", interfaces = arrayOf("fixture/J", "fixture/K"))
        val hierarchy = ClassHierarchy(ClassFileSource(files::get))
        assertTrue(hierarchy.isAssignableFrom(type("I"), type("Deep1999")))
        assertTrue(hierarchy.isAssignableFrom(type("I"), type("Diamond")))
    }

    private fun type(name: String): Type = Type.getObjectType("fixture/$name")
    private fun array(name: String): Type = Type.getType("[Lfixture/$name;")
    private fun source(): ClassFileSource = ClassFileSource(files()::get)
    private fun files(): MutableMap<String, ByteArray> = mutableMapOf(
        "java/lang/Object" to bytes("java/lang/Object", null),
        "fixture/Base" to bytes("fixture/Base"),
        "fixture/I" to bytes("fixture/I", isInterface = true),
        "fixture/A" to bytes("fixture/A", "fixture/Base", arrayOf("fixture/I")),
        "fixture/B" to bytes("fixture/B", "fixture/Base", arrayOf("fixture/I")),
        "fixture/C" to bytes("fixture/C"),
    )

    private fun bytes(
        name: String,
        parent: String? = "java/lang/Object",
        interfaces: Array<String> = emptyArray(),
        isInterface: Boolean = false,
    ): ByteArray = ClassWriter(0).apply {
        visit(Opcodes.V11, Opcodes.ACC_PUBLIC or if (isInterface) Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT else 0,
            name, null, parent, interfaces)
        visitEnd()
    }.toByteArray()
}
