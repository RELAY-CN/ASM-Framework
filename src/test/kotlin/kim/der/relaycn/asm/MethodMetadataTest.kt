/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm

import kim.der.relaycn.asm.fixture.MethodMetadataFixtures as Fixture
import kim.der.relaycn.asm.injector.util.installMethodBody
import kim.der.relaycn.asm.support.TestBytecode
import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.TypeReference
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.LocalVariableAnnotationNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.ParameterNode

class MethodMetadataTest {
    @ParameterizedTest
    @ValueSource(strings = ["copy", "run"])
    fun preservesTypeAnnotationsAndRemapsLocalScopes(name: String) {
        val bytes = transform(Fixture.Methods::class.java)
        val type = TestBytecode.verifyAndLoad(bytes)
        val instance = TestReflection.newInstance(type)
        val method = node(bytes).methods.single { it.name == name }
        if (name == "copy") {
            val copy = TestReflection.method(type, "copy(I)I")
            assertEquals(6, copy.invoke(null, 2))
            assertEquals(-2, copy.invoke(null, 0))
        } else {
            assertEquals(6, TestReflection.invoke(instance, "run(IJ)I", 2, 0L))
            assertEquals(-3, TestReflection.invoke(instance, "run(IJ)I", 0, 0L))
        }
        assertCatchAnnotations(method, 1)
        val local = method.localVariables.single { it.name == "local" }
        assertEquals(if (name == "copy") 1 else 4, local.index)
        val sourceName = if (name == "copy") "smaller" else "larger"
        val original = node(TestMixins.bytes(Fixture.Methods::class.java)).methods.single { it.name == sourceName }
        for (visible in listOf(true, false)) {
            val annotations = if (visible) method.visibleLocalVariableAnnotations else method.invisibleLocalVariableAnnotations
            val annotation = annotations.orEmpty().single()
            assertEquals(descriptor(visible), annotation.desc)
            assertEquals(listOf("value", "local"), annotation.values)
            val source = if (visible) original.visibleLocalVariableAnnotations else original.invisibleLocalVariableAnnotations
            val count = source.single().index.size
            assertTrue(count > 0)
            assertEquals(List(count) { local.index }, annotation.index)
            assertEquals(List(count) { local.start }, annotation.start)
            assertEquals(List(count) { local.end }, annotation.end)
        }
    }

    @Test
    fun removedArgumentDropsOnlyItsOwnAnnotationRanges() {
        val source = MethodNode(Opcodes.ACC_STATIC, "source", "(IJ)V", null, null)
        val target = MethodNode(Opcodes.ACC_STATIC, "target", "(I)V", null, null)
        val start = LabelNode()
        val split = LabelNode()
        val end = LabelNode()
        val ref = TypeReference.newTypeReference(TypeReference.LOCAL_VARIABLE).value
        source.visibleLocalVariableAnnotations = mutableListOf(
            LocalVariableAnnotationNode(ref, null, arrayOf(start, split), arrayOf(split, end), intArrayOf(1, 3), descriptor(true)),
            LocalVariableAnnotationNode(ref, null, arrayOf(start), arrayOf(split), intArrayOf(1), descriptor(true)),
        )
        installMethodBody(source, target)
        val kept = target.visibleLocalVariableAnnotations.single()
        assertEquals(listOf(split), kept.start)
        assertEquals(listOf(end), kept.end)
        assertEquals(listOf(1), kept.index)
    }

    @Test
    fun copyKeepsOnlySharedParameterPrefix() {
        val type = TestBytecode.verifyAndLoad(transform(Fixture.Methods::class.java))
        val copy = TestReflection.method(type, "copy(I)I")
        assertEquals(listOf("original"), copy.parameters.map { it.name })
    }

    @Test
    fun copyLeavesAdditionalWideParameterUnnamed() {
        val type = TestBytecode.verifyAndLoad(transform(Fixture.Methods::class.java))
        val copy = TestReflection.method(type, "more(IJ)I")
        assertEquals(7, copy.invoke(null, 7, 10L))
        assertEquals("first", copy.parameters.first().name)
        assertFalse(copy.parameters.last().isNamePresent)
    }

    @Test
    fun overwriteKeepsTargetParameterNamesAndFlags() {
        val type = TestBytecode.verifyAndLoad(transform(Fixture.Methods::class.java))
        val run = TestReflection.method(type, "run(IJ)I")
        assertEquals(listOf("input", "extra"), run.parameters.map { it.name })
        assertEquals(Opcodes.ACC_FINAL, run.parameters.last().modifiers)
    }

    @Test
    fun inlineCopiesEachCatchAnnotationToItsOwnReturnSite() {
        val bytes = transform(Fixture.Inline::class.java)
        val target = TestReflection.newInstance(TestBytecode.verifyAndLoad(bytes))
        Fixture.caught = 0
        TestReflection.invoke(target, "finish(Z)V", true)
        TestReflection.invoke(target, "finish(Z)V", false)
        assertEquals(2, Fixture.caught)
        assertCatchAnnotations(node(bytes).methods.single { it.name == "finish" }, 2)
    }

    @Test
    fun inlineCatchPreservesPendingWideReturnValue() {
        val type = TestBytecode.verifyAndLoad(transform(Fixture.WideReturn::class.java))
        val target = TestReflection.newInstance(type)
        Fixture.caught = 0
        assertEquals(42L, TestReflection.invoke(target, "number()J"))
        assertEquals(1, Fixture.caught)
    }

    @Test
    fun tailPreservesReferenceIdentityOnNormalAndCaughtExits() {
        val type = TestBytecode.verifyAndLoad(transform(Fixture.WideReturn::class.java))
        val target = TestReflection.newInstance(type)
        Fixture.caught = 0
        for (text in listOf("123", "bad")) {
            assertSame(text, TestReflection.invoke(target, "text(Ljava/lang/String;)Ljava/lang/String;", text))
        }
        assertEquals(1, Fixture.caught)
    }

    @Test
    fun inlineCatchRestoresEachReturnSiteIndependently() {
        val type = TestBytecode.verifyAndLoad(transform(Fixture.WideReturn::class.java))
        val target = TestReflection.newInstance(type)
        Fixture.caught = 0
        assertEquals(17, TestReflection.invoke(target, "choose(Z)I", true))
        assertEquals(0, Fixture.caught)
        assertEquals(23, TestReflection.invoke(target, "choose(Z)I", false))
        assertEquals(1, Fixture.caught)
    }

    private fun assertCatchAnnotations(method: MethodNode, count: Int) {
        assertEquals(count, method.tryCatchBlocks.size)
        for ((index, block) in method.tryCatchBlocks.withIndex()) {
            for (visible in listOf(true, false)) {
                val annotations = if (visible) block.visibleTypeAnnotations else block.invisibleTypeAnnotations
                assertEquals(1, annotations.orEmpty().size, "catch #$index visible=$visible")
                val annotation = annotations.single()
                assertEquals(descriptor(visible), annotation.desc)
                assertEquals(listOf("value", "catch"), annotation.values)
                assertEquals(TypeReference.newTryCatchReference(index).value, annotation.typeRef)
            }
        }
    }

    private fun descriptor(visible: Boolean): String =
        Type.getDescriptor(if (visible) Fixture.Visible::class.java else Fixture.Hidden::class.java)

    private fun node(bytes: ByteArray) = ClassNode().also { ClassReader(bytes).accept(it, 0) }

    // 显式写入 MethodParameters，让这组反射断言独立于 javac 的 -parameters 开关。
    private fun fixtureBytes(type: Class<*>): ByteArray {
        val fixture = node(TestMixins.bytes(type))
        for (method in fixture.methods) {
            val names = when (method.name) {
                "run" -> listOf("input", "extra")
                "smaller" -> listOf("original", "unused")
                "more" -> listOf("first")
                "larger" -> listOf("replacement")
                else -> continue
            }
            assertEquals(names.size, Type.getArgumentCount(method.desc))
            method.parameters = names.map { ParameterNode(it, if (it == "extra") Opcodes.ACC_FINAL else 0) }
        }
        val writer = ClassWriter(0)
        fixture.accept(writer)
        return writer.toByteArray()
    }

    private fun transform(mixin: Class<*>): ByteArray {
        val source = TestMixins.source(javaClass)
        val registry = MixinRegistry()
        registry.register(fixtureBytes(mixin), source)
        return AsmProcessor(registry).transform(Fixture.OWNER, fixtureBytes(Fixture.Destination::class.java), source)
    }
}
