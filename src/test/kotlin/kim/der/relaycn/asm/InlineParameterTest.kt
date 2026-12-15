/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.fixture.InlineParameterFixtures as Fixture
import kim.der.relaycn.asm.injector.util.ParameterBindingException
import kim.der.relaycn.asm.support.TestBytecode
import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.transformer.AsmProcessor
import kim.der.relaycn.asm.transformer.AsmTransformException
import kim.der.relaycn.asm.utils.transformer.ClassFileSource
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type

class InlineParameterTest {
    @Test
    fun infersOnlyTheWideOverloadAndPreservesItsReturnValue() {
        val target = TestReflection.newInstance(transform(Wide::class.java))
        Wide.seen = 0
        assertEquals(7L, TestReflection.invoke(target, "pick(I)J", 7))
        assertEquals(0L, Wide.seen)
        assertEquals(Long.MAX_VALUE, TestReflection.invoke(target, "pick(J)J", Long.MAX_VALUE))
        assertEquals(Long.MAX_VALUE, Wide.seen)
    }

    @Test
    fun incrementMatchesOnlyIntEvenThoughBooleanUsesTheSameOpcode() {
        val target = transform(Fixture.Increment::class.java)
        assertEquals(8, TestReflection.method(target, "increment(I)I").invoke(null, 7))
        assertEquals(true, TestReflection.method(target, "increment(Z)Z").invoke(null, true))
    }

    @Test
    fun laterInlineHeadUpdatesTheArgumentObservedByAnEarlierReturnMixin() {
        val registry = MixinRegistry()
        registry.register(Fixture.Increment::class.java)
        registry.register(ObserveIncrement::class.java)
        val bytes = AsmProcessor(registry).transform(
            Fixture.OWNER, TestMixins.bytes(Fixture.Target::class.java), TestMixins.source(javaClass),
        )
        val target = TestBytecode.verifyAndLoad(bytes)
        ObserveIncrement.seen = 0
        assertEquals(42, TestReflection.method(target, "increment(I)I").invoke(null, 41))
        assertEquals(42, ObserveIncrement.seen)
    }

    @Test
    fun writingAnObjectOnlyMatchesTheWritableOverload() {
        val target = transform(Fixture.Write::class.java)
        val input = "original"
        assertSame(input, TestReflection.method(target, TEXT).invoke(null, input))
        val changed = TestReflection.method(target, "text(Ljava/lang/Object;)Ljava/lang/Object;").invoke(null, input)
        assertEquals(Any::class.java, changed.javaClass)
    }

    @Test
    fun acceptsReadOnlyInterfaceAndArrayAndIgnoresUnusedExtraParameters() {
        val target = transform(Read::class.java)
        val input = arrayOf("kept")
        Read.seen = null
        assertSame(input, TestReflection.method(target, ARRAY).invoke(null, input, 1L))
        assertSame(input, Read.seen)
        assertSame(input[0], TestReflection.method(target, TEXT).invoke(null, input[0]))
        assertSame(input[0], Read.seen)
    }

    @ParameterizedTest
    @ValueSource(classes = [WrongWidth::class, Narrow::class, Fixture.UnsafeWrite::class, NeedsReceiver::class])
    fun rejectsIncompatibleExplicitTargetsDuringTransformation(mixin: Class<*>) {
        val failure = assertThrows(AsmTransformException::class.java) { transform(mixin) }
        assertInstanceOf(ParameterBindingException::class.java, failure.cause)
        val signature = when (mixin) {
            WrongWidth::class.java -> "pick(I)J"
            Narrow::class.java -> "text(Ljava/lang/Object;)Ljava/lang/Object;"
            else -> TEXT
        }
        assertTrue(failure.cause!!.message.orEmpty().contains(signature), failure.cause.toString())
    }

    @ParameterizedTest
    @ValueSource(classes = [Read::class, InferMissing::class])
    fun doesNotResolveTargetTypesFromTheMixinLoader(mixin: Class<*>) {
        val source = ClassFileSource { if (it == "java/lang/String") null else TestMixins.source(javaClass).read(it) }
        val failure = assertThrows(AsmTransformException::class.java) { transform(mixin, source = source) }
        assertEquals("Cannot create ClassReader for type java/lang/String", failure.cause!!.message)
    }

    @Test
    fun inferencePreservesTheClassfileReadersOriginalFailure() {
        val invalid = IllegalArgumentException("invalid classfile")
        val source = ClassFileSource { if (it == "java/lang/String") throw invalid else TestMixins.source(javaClass).read(it) }
        val failure = assertThrows(AsmTransformException::class.java) {
            transform(InferMissing::class.java, source = source)
        }
        assertSame(invalid, failure.cause)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun validatesTheArgumentAtEachReturnEvenWhenOnlyOneBranchReusesItsSlot(first: Boolean) {
        val failure = assertThrows(AsmTransformException::class.java) {
            transform(AtReturns::class.java, returningTarget(first))
        }
        assertInstanceOf(ParameterBindingException::class.java, failure.cause)
        assertTrue(failure.cause!!.message.orEmpty().contains("leave(Ljava/lang/String;Z)V"))
    }

    @Test
    fun incrementWithoutAnExplicitLoadCannotReadAReusedReferenceSlot() {
        val failure = assertThrows(AsmTransformException::class.java) {
            transform(Fixture.IncrementAtReturn::class.java, returningTarget(reuseFirst = true, integer = true))
        }
        assertInstanceOf(ParameterBindingException::class.java, failure.cause)
        assertTrue(failure.cause!!.message.orEmpty().contains("leave(IZ)V"))
    }

    @Test
    fun ordinalSkipsAnIncompatibleExitAndReadsTheCurrentArgument() {
        val target = transform(SecondExit::class.java, returningTarget(true))
        val leave = TestReflection.method(target, "leave(Ljava/lang/String;Z)V")
        SecondExit.seen = null
        leave.invoke(null, "initial", true)
        assertNull(SecondExit.seen)
        leave.invoke(null, "initial", false)
        assertEquals("current", SecondExit.seen)
    }

    private fun transform(
        mixin: Class<*>,
        bytes: ByteArray = TestMixins.bytes(Fixture.Target::class.java),
        source: ClassFileSource = TestMixins.source(javaClass),
    ): Class<*> {
        val registry = MixinRegistry()
        registry.register(mixin)
        return TestBytecode.verifyAndLoad(AsmProcessor(registry).transform(Fixture.OWNER, bytes, source))
    }

    // 一个出口将参数槽复用为 Class，另一个仍是原类型。ALOAD 本身无法区分 Class 和 String。
    private fun returningTarget(reuseFirst: Boolean, integer: Boolean = false): ByteArray {
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, Fixture.OWNER, null, "java/lang/Object", null)
        val descriptor = if (integer) "(IZ)V" else "(Ljava/lang/String;Z)V"
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "leave", descriptor, null, null).apply {
            visitCode()
            val second = Label()
            visitVarInsn(Opcodes.ILOAD, 1)
            visitJumpInsn(Opcodes.IFEQ, second)
            for (first in listOf(true, false)) {
                if (!first) visitLabel(second)
                if (first == reuseFirst) {
                    visitLdcInsn(Type.getObjectType("java/lang/String"))
                    visitVarInsn(Opcodes.ASTORE, 0)
                } else if (!integer) {
                    visitLdcInsn("current")
                    visitVarInsn(Opcodes.ASTORE, 0)
                }
                visitInsn(Opcodes.RETURN)
            }
            visitMaxs(0, 0)
            visitEnd()
        }
        writer.visitEnd()
        return writer.toByteArray()
    }

    @AsmMixin(Fixture.OWNER, priority = 200)
    object ObserveIncrement {
        @JvmField var seen = 0
        @JvmStatic @AsmInject(method = "increment(I)I", target = InjectionPoint.RETURN, inline = true)
        fun observe(value: Int) { seen = value }
    }

    @AsmMixin(Fixture.OWNER)
    object InferMissing {
        @JvmStatic @AsmInject(target = InjectionPoint.RETURN, inline = true)
        fun text(value: String?) { Read.seen = value }
    }

    @AsmMixin(Fixture.OWNER)
    object Wide {
        @JvmField var seen = 0L
        @JvmStatic @AsmInject(target = InjectionPoint.RETURN, inline = true)
        fun pick(value: Long) { seen = value }
    }

    @AsmMixin(Fixture.OWNER)
    object Read {
        @JvmField var seen: Any? = null
        @JvmStatic @AsmInject(method = ARRAY, inline = true)
        fun array(value: Array<out CharSequence>) { seen = value }
        @JvmStatic @AsmInject(method = TEXT, inline = true)
        fun text(value: CharSequence, unused: Long) { seen = value }
    }

    @AsmMixin(Fixture.OWNER)
    object WrongWidth {
        @JvmStatic @AsmInject(method = "pick(I)J", inline = true)
        fun observe(value: Long) = value
    }

    @AsmMixin(Fixture.OWNER)
    object Narrow {
        @JvmStatic @AsmInject(method = "text(Ljava/lang/Object;)Ljava/lang/Object;", inline = true)
        fun observe(value: String) = value.length
    }

    @AsmMixin(Fixture.OWNER)
    class NeedsReceiver {
        @AsmInject(method = TEXT, inline = true)
        fun before() = System.identityHashCode(this)
    }

    @AsmMixin(Fixture.OWNER)
    object AtReturns {
        @JvmStatic @AsmInject(method = "leave(Ljava/lang/String;Z)V", target = InjectionPoint.RETURN, inline = true)
        fun observe(value: String?) = value
    }

    @AsmMixin(Fixture.OWNER)
    object SecondExit {
        @JvmField var seen: String? = null
        @JvmStatic @AsmInject(method = "leave(Ljava/lang/String;Z)V", target = InjectionPoint.RETURN, inline = true, ordinal = 1)
        fun observe(value: String?) { seen = value }
    }

    private companion object {
        const val TEXT = "text(Ljava/lang/String;)Ljava/lang/String;"
        const val ARRAY = "array([Ljava/lang/String;J)[Ljava/lang/String;"
    }
}
