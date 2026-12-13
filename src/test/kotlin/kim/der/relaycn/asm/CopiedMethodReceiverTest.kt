/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.Copy
import kim.der.relaycn.asm.api.annotation.Overwrite
import kim.der.relaycn.asm.injector.AsmInjectorFactory
import kim.der.relaycn.asm.support.TestBytecode
import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodNode
import java.lang.reflect.InvocationTargetException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

private const val RECEIVER_TARGET = "kim/der/relaycn/asm/CopiedMethodReceiverTest\$Target"

class CopiedMethodReceiverTest {
    class Target {
        fun value(): Double = -1.0
        fun run() = Unit
        fun shifted(index: Int, extra: Long): Long = index + extra
    }

    @AsmMixin(RECEIVER_TARGET)
    object Copied {
        @Copy
        fun copied(): Double = 1.0 + combine(9L, 0.5)

        fun combine(left: Long, right: Double): Double = left + right
    }

    @AsmMixin(RECEIVER_TARGET)
    object Overwritten {
        @Overwrite
        fun value(): Double = half(9L)

        fun half(value: Long): Double = value / 2.0
    }

    @AsmMixin(RECEIVER_TARGET)
    object Inlined {
        @AsmInject(method = "run()V", inline = true)
        fun before() = checkValue(2.5)

        fun checkValue(value: Double) {
            throw IllegalStateException("inline: $value")
        }
    }

    @AsmMixin(RECEIVER_TARGET)
    object StaticCopy {
        @JvmStatic
        @Copy
        fun explicit(receiver: StaticCopy?): Long = receiver!!.identity(8L)

        fun identity(value: Long): Long = value
    }

    @AsmMixin(RECEIVER_TARGET)
    object CatchInline {
        @AsmInject(method = "run()V", inline = true)
        fun before() {
            try {
                throw IllegalArgumentException("before")
            } catch (failure: IllegalArgumentException) {
                report(failure, 7L)
            }
        }

        fun report(failure: IllegalArgumentException, code: Long) {
            throw IllegalStateException("caught $code", failure)
        }
    }

    @AsmMixin(RECEIVER_TARGET)
    object ExtraCopy {
        @Copy("shiftedCopy(IJ)J")
        fun calculate(index: Int): Long {
            var next = index
            next++
            return twice(next.toLong())
        }

        fun twice(value: Long): Long = 2 * value
    }

    @AsmMixin(RECEIVER_TARGET)
    object ExtraOverwrite {
        @Overwrite("shifted(IJ)J")
        fun calculate(index: Int): Long {
            var next = index
            next++
            return twice(next.toLong())
        }

        fun twice(value: Long): Long = 2 * value
    }

    @Test
    fun copyFindsReceiverBelowWideArgumentsWithAnotherOperandOnStack() {
        assertEquals(10.5, TestReflection.invoke(transform(Copied::class.java), "copied()D"))
    }

    @Test
    fun overwriteFindsReceiverBelowLongArgument() {
        assertEquals(4.5, TestReflection.invoke(transform(Overwritten::class.java), "value()D"))
    }

    @Test
    fun inlineFindsReceiverBelowDoubleArgument() {
        val instance = transform(Inlined::class.java)
        val thrown = assertFailsWith<InvocationTargetException> { TestReflection.invoke(instance, "run()V") }
        assertEquals("inline: 2.5", assertIs<IllegalStateException>(thrown.cause).message)
    }

    @Test
    fun staticSlotZeroRemainsAnExplicitArgument() {
        val type = transform(StaticCopy::class.java).javaClass
        val method = TestReflection.method(type, "explicit(Lkim/der/relaycn/asm/CopiedMethodReceiverTest\$StaticCopy;)J")
        assertEquals(8L, method.invoke(null, StaticCopy))
        val thrown = assertFailsWith<InvocationTargetException> { method.invoke(null, null) }
        assertIs<NullPointerException>(thrown.cause)
    }

    @Test
    fun inlineRewritesCallsReachableOnlyFromExceptionHandlers() {
        val instance = transform(CatchInline::class.java)
        val thrown = assertFailsWith<InvocationTargetException> { TestReflection.invoke(instance, "run()V") }
        val failure = assertIs<IllegalStateException>(thrown.cause)
        assertEquals("caught 7", failure.message)
        assertEquals("before", assertIs<IllegalArgumentException>(failure.cause).message)
    }

    @Test
    fun copyKeepsThisAndMovesLocalsPastAdditionalWideParameters() {
        assertEquals(12L, TestReflection.invoke(transform(ExtraCopy::class.java), "shiftedCopy(IJ)J", 5, 98L))
    }

    @Test
    fun overwriteKeepsThisAndMovesLocalsPastAdditionalWideParameters() {
        assertEquals(12L, TestReflection.invoke(transform(ExtraOverwrite::class.java), "shifted(IJ)J", 5, 98L))
    }

    @Test
    fun copyCreatesConcreteMethodFromAbstractTemplateWithoutMutatingIt() {
        val info = TestMixins.info(ExtraCopy::class.java, listOf(RECEIVER_TARGET))
        val injector = AsmInjectorFactory.createCopyInjector(
            info.asmClass.methods.single { it.name == "calculate" }, info, TestMixins.hierarchy(javaClass),
        )
        val access = Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT
        val template = MethodNode(access, "extra", "(IJ)J", null, null)
        val copy = injector.createMethod(template)
        assertEquals(access, template.access)
        assertEquals(Opcodes.ACC_PUBLIC, copy.access)
        val node = ClassNode().also { ClassReader(TestMixins.bytes(Target::class.java)).accept(it, 0) }
        node.methods.add(copy)
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        node.accept(writer)
        val instance = TestReflection.newInstance(TestBytecode.verifyAndLoad(writer.toByteArray()))
        assertEquals(12L, TestReflection.invoke(instance, "extra(IJ)J", 5, 98L))
    }

    @Test
    fun overwriteReplacesAbstractAndNativeDeclarationsWithoutOriginalCode() {
        // 保留抽象类标志，用反射确认目标方法有代码，再由具体子类实际调用。
        val node = ClassNode().also { ClassReader(TestMixins.bytes(Target::class.java)).accept(it, 0) }
        node.access = (node.access and Opcodes.ACC_FINAL.inv()) or Opcodes.ACC_ABSTRACT
        val method = node.methods.single { it.name == "value" }
        method.instructions.clear()
        method.localVariables.clear()
        for (flag in listOf(Opcodes.ACC_ABSTRACT, Opcodes.ACC_NATIVE)) {
            method.access = Opcodes.ACC_PUBLIC or flag
            val writer = ClassWriter(0)
            node.accept(writer)
            val bytes = writer.toByteArray()
            TestBytecode.verifyAndLoad(bytes)
            val type = transformedType(Overwritten::class.java, bytes)
            val value = TestReflection.method(type, "value()D")
            assertEquals(0, value.modifiers and (Opcodes.ACC_ABSTRACT or Opcodes.ACC_NATIVE))
            val child = ClassWriter(ClassWriter.COMPUTE_MAXS).apply {
                visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "ConcreteTarget", null, RECEIVER_TARGET, null)
                visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null).apply {
                    visitCode()
                    visitVarInsn(Opcodes.ALOAD, 0)
                    visitMethodInsn(Opcodes.INVOKESPECIAL, RECEIVER_TARGET, "<init>", "()V", false)
                    visitInsn(Opcodes.RETURN)
                    visitMaxs(0, 0)
                    visitEnd()
                }
                visitEnd()
            }
            val concrete = TestBytecode.verifyAndLoad(child.toByteArray(), type.classLoader)
            assertEquals(4.5, value.invoke(TestReflection.newInstance(concrete)))
        }
    }

    private fun transform(mixin: Class<*>): Any =
        TestReflection.newInstance(transformedType(mixin, TestMixins.bytes(Target::class.java)))

    private fun transformedType(mixin: Class<*>, original: ByteArray): Class<*> {
        val registry = MixinRegistry()
        registry.register(mixin)
        val bytes = AsmProcessor(registry).transform(RECEIVER_TARGET, original, TestMixins.source(javaClass))
        return TestBytecode.verifyAndLoad(bytes)
    }
}
