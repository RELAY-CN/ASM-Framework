/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.support.TestMixins

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.fixture.ExceptionExitFixture
import kim.der.relaycn.asm.transformer.AsmProcessor
import kim.der.relaycn.asm.transformer.AsmTransformException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.*
import java.lang.reflect.InvocationTargetException

class ExceptionExitTest {
    @BeforeEach
    @AfterEach
    fun reset() {
        AsmRegistry.clear()
        Events.failures.clear()
        Events.arguments = null
        Events.receiver = null
        ExceptionExitFixture.State.events.clear()
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 2, 5])
    fun observesExplicitCalledAndFinallyExceptionsAfterOriginalCleanup(mode: Int) {
        val target = transform(ObserveMixin::class.java)
        val original = AssertionError("original")
        val escaped = invokeFailure(target, mode, original)
        assertSame(original, escaped)
        assertEquals(listOf(original), Events.failures)
        assertArrayEquals(arrayOf(mode, original, 11L, 2.5), Events.arguments)
        assertEquals(1, target.getField("finallyCount").getInt(null))
        assertEquals(listOf("finally", "observer"), ExceptionExitFixture.State.events)
    }

    @Test
    fun observesImplicitExceptionsWithoutAnAthrowInstruction() {
        val target = transform(ObserveMixin::class.java)
        val escaped = invokeFailure(target, 3, IllegalStateException())
        assertInstanceOf(ArithmeticException::class.java, escaped)
        assertSame(escaped, Events.failures.single())
        assertEquals(1, target.getField("finallyCount").getInt(null))
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 4])
    fun ignoresNormalReturnsAndInternallyHandledExceptions(mode: Int) {
        val target = transform(ObserveMixin::class.java)
        assertEquals(if (mode == 0) 13 else 42, invoke(target, mode, IllegalStateException()))
        assertTrue(Events.failures.isEmpty())
        assertEquals(1, target.getField("finallyCount").getInt(null))
    }

    @Test
    fun multipleObserversReceiveTheOriginalExceptionOnce() {
        TestMixins.register(SecondMixin::class.java)
        val target = transform(ObserveMixin::class.java)
        val original = IllegalArgumentException("original")
        assertSame(original, invokeFailure(target, 2, original))
        assertEquals(2, Events.failures.size)
        Events.failures.forEach { assertSame(original, it) }
    }

    @Test
    fun handlerFailurePropagatesWithoutRecursivelyInvokingItself() {
        val target = transform(FailingMixin::class.java)
        assertSame(Events.handlerFailure, invokeFailure(target, 1, IllegalStateException()))
        assertEquals(1, Events.failures.size)
    }

    @Test
    fun laterObserverSeesAnEarlierHandlersFailure() {
        TestMixins.register(FailingMixin::class.java)
        val target = transform(SecondMixin::class.java)
        val original = IllegalStateException("original")
        assertSame(Events.handlerFailure, invokeFailure(target, 1, original))
        assertEquals(listOf(original, Events.handlerFailure), Events.failures)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun observesHeadFailuresOnlyWhenTheObserverIsAppliedAfterTheHead(observerFirst: Boolean) {
        TestMixins.register(if (observerFirst) EmptyObserverMixin::class.java else FailingHeadMixin::class.java)
        val target = transform(if (observerFirst) FailingHeadMixin::class.java else EmptyObserverMixin::class.java)
        val failure = assertThrows(InvocationTargetException::class.java) {
            target.getMethod("empty").invoke(null)
        }.cause
        assertSame(Events.handlerFailure, failure)
        assertEquals(if (observerFirst) emptyList<Throwable>() else listOf(Events.handlerFailure), Events.failures)
    }

    @Test
    fun preservesCatchBlocksFromLaterInlineMixins() {
        TestMixins.register(EmptyObserverMixin::class.java)
        val target = transform(InlineCatchMixin::class.java)
        target.getMethod("empty").invoke(null)
        assertTrue(Events.failures.isEmpty())
        assertEquals(listOf("recovered"), ExceptionExitFixture.State.events)
    }

    @Test
    fun supportsStringArgumentAnalysisAfterAnExceptionObserver() {
        TestMixins.register(StringObserverMixin::class.java)
        val target = transform(StringCallMixin::class.java)
        target.getMethod("stringCall", Int::class.javaPrimitiveType).invoke(null, 7)
        assertEquals(listOf("before", "literal"), ExceptionExitFixture.State.events)
        assertTrue(Events.failures.isEmpty())
    }

    @ParameterizedTest
    @ValueSource(ints = [7, -3])
    fun inlineTemporariesCannotOverwriteAnEarlierObserversArgumentSnapshot(value: Int) {
        TestMixins.register(StringObserverMixin::class.java)
        val target = transform(InlineCounterMixin::class.java)
        val method = target.getMethod("stringCall", Int::class.javaPrimitiveType)
        if (value < 0) {
            val failure = assertThrows(InvocationTargetException::class.java) { method.invoke(null, value) }.cause
            assertSame(Events.handlerFailure, failure)
            assertSame(failure, Events.failures.single())
            assertArrayEquals(arrayOf<Any?>(value), Events.arguments)
        } else {
            method.invoke(null, value)
            assertTrue(Events.failures.isEmpty())
            assertNull(Events.arguments)
        }
        assertEquals(listOf("literal", (value + 1).toString()), ExceptionExitFixture.State.events)
    }

    @Test
    fun observesEntryArgumentsAndReceiverEvenAfterTheBodyOverwritesThem() {
        val target = transform(InstanceMixin::class.java, overwriteSlots = true)
        val receiver = target.getDeclaredConstructor().newInstance()
        val original = IllegalStateException("original")
        val escaped = assertThrows(InvocationTargetException::class.java) {
            target.getMethod("instance", Long::class.javaPrimitiveType, Throwable::class.java)
                .invoke(receiver, 99L, original)
        }.cause
        assertSame(original, escaped)
        assertSame(receiver, Events.receiver)
        assertArrayEquals(arrayOf(99L, original), Events.arguments)
    }

    @Test
    fun rejectsConstructorExceptionExit() {
        assertFailure(ConstructorMixin::class.java, "constructor")
    }

    @Test
    fun rejectsInlineExceptionExit() {
        assertFailure(InlineMixin::class.java, "inline")
    }

    @Test
    fun rejectsCancellation() {
        assertFailure(CancelMixin::class.java, "cancellable")
    }

    @Test
    fun rejectsUnusedLocatorOptions() {
        assertFailure(OffsetMixin::class.java, "At")
    }

    @Test
    fun rejectsLocalCaptureWithNoSingleExceptionScope() {
        assertFailure(LocalMixin::class.java, "@Local")
    }

    @Test
    fun rejectsNarrowThrowableTypes() {
        assertFailure(NarrowMixin::class.java, "Throwable")
    }

    @Test
    fun enforcesMethodLevelMatchCount() {
        assertFailure(CountMixin::class.java, "2")
    }

    private fun assertFailure(mixin: Class<*>, text: String) {
        val failure = assertThrows(AsmTransformException::class.java) { transform(mixin) }
        assertTrue(failure.cause?.message.orEmpty().contains(text), failure.toString() + failure.cause)
    }

    private fun transform(mixin: Class<*>, overwriteSlots: Boolean = false): Class<*> {
        TestMixins.register(mixin)
        val original = javaClass.classLoader.getResourceAsStream("$TARGET.class")!!.use { it.readBytes() }
        val node = ClassNode()
        ClassReader(original).accept(node, ClassReader.SKIP_DEBUG)
        if (overwriteSlots) {
            // 模拟无调试信息的编译器复用参数槽：异常合流只能读取入口保存的槽位。
            val method = node.methods.single { it.name == "instance" }
            val code = InsnList().apply {
                add(VarInsnNode(Opcodes.ALOAD, 3))
                add(InsnNode(Opcodes.ACONST_NULL))
                add(VarInsnNode(Opcodes.ASTORE, 0))
                add(InsnNode(Opcodes.ICONST_0))
                add(VarInsnNode(Opcodes.ISTORE, 1))
                add(InsnNode(Opcodes.ATHROW))
            }
            method.instructions = code
            method.tryCatchBlocks.clear()
        }
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
        node.accept(writer)
        val bytes = AsmProcessor().transform(TARGET, writer.toByteArray(), TestMixins.source(javaClass))
        return object : ClassLoader(javaClass.classLoader) {
            fun define(): Class<*> = defineClass(TARGET.replace('/', '.'), bytes, 0, bytes.size)
        }.define()
    }

    private fun invoke(target: Class<*>, mode: Int, failure: Throwable): Any? = target.getMethod(
        "run", Int::class.javaPrimitiveType, Throwable::class.java,
        Long::class.javaPrimitiveType, Double::class.javaPrimitiveType,
    ).invoke(null, mode, failure, 11L, 2.5)

    private fun invokeFailure(target: Class<*>, mode: Int, failure: Throwable): Throwable? =
        assertThrows(InvocationTargetException::class.java) { invoke(target, mode, failure) }.cause

    companion object {
        private const val TARGET = "kim/der/relaycn/asm/fixture/ExceptionExitFixture"
        private const val METHOD = "run(ILjava/lang/Throwable;JD)I"
    }

    object Events {
        val failures = mutableListOf<Throwable>()
        var arguments: Array<Any?>? = null
        var receiver: Any? = null
        val handlerFailure = IllegalStateException("handler failure")
    }

    @AsmMixin(TARGET, priority = 0)
    object ObserveMixin {
        @JvmStatic
        @AsmInject(method = METHOD, target = InjectionPoint.EXCEPTION_EXIT)
        fun observe(@Thrown failure: Throwable, @AllArguments arguments: Array<Any?>): Long {
            ExceptionExitFixture.State.events.add("observer")
            Events.failures.add(failure)
            Events.arguments = arguments
            return 100L
        }
    }

    @AsmMixin(TARGET, priority = 0)
    object SecondMixin {
        @JvmStatic
        @AsmInject(method = METHOD, target = InjectionPoint.EXCEPTION_EXIT)
        fun observe(@Thrown failure: Throwable) { Events.failures.add(failure) }
    }

    @AsmMixin(TARGET, priority = 0)
    object FailingMixin {
        @JvmStatic
        @AsmInject(method = METHOD, target = InjectionPoint.EXCEPTION_EXIT)
        fun observe(@Thrown failure: Throwable) {
            Events.failures.add(failure)
            throw Events.handlerFailure
        }
    }

    @AsmMixin(TARGET, priority = 0)
    object EmptyObserverMixin {
        @JvmStatic
        @AsmInject(method = "empty()V", target = InjectionPoint.EXCEPTION_EXIT)
        fun observe(@Thrown failure: Throwable) { Events.failures.add(failure) }
    }

    @AsmMixin(TARGET, priority = 0)
    object FailingHeadMixin {
        @JvmStatic
        @AsmInject(method = "empty()V")
        fun observe() { throw Events.handlerFailure }
    }

    @AsmMixin(TARGET, priority = 0)
    object InlineCatchMixin {
        @JvmStatic
        @AsmInject(method = "empty()V", target = InjectionPoint.RETURN, inline = true)
        fun observe() {
            try {
                throw IllegalStateException("handled")
            } catch (failure: IllegalStateException) {
                ExceptionExitFixture.State.events.add("recovered")
            }
        }
    }

    @AsmMixin(TARGET, priority = 0)
    object StringObserverMixin {
        @JvmStatic
        @AsmInject(method = "stringCall(I)V", target = InjectionPoint.EXCEPTION_EXIT)
        fun observe(@Thrown failure: Throwable, @AllArguments arguments: Array<Any?>) {
            Events.failures.add(failure)
            Events.arguments = arguments
        }
    }

    @AsmMixin(TARGET, priority = 0)
    object InlineCounterMixin {
        @JvmStatic
        @AsmInject(method = "stringCall(I)V", target = InjectionPoint.RETURN, inline = true)
        fun count(value: Int) {
            var counter = value
            counter++
            ExceptionExitFixture.State.events.add(counter.toString())
            if (value < 0) throw Events.handlerFailure
        }
    }

    @AsmMixin(TARGET, priority = 0)
    object StringCallMixin {
        @JvmStatic
        @AsmInject(
            method = "stringCall(I)V", target = InjectionPoint.INVOKE_STRING,
            at = At(target = "$TARGET.sink(Ljava/lang/String;)V", args = ["ldc=literal"]),
        )
        fun observe() { ExceptionExitFixture.State.events.add("before") }
    }

    @AsmMixin(TARGET)
    object InstanceMixin {
        @JvmStatic
        @AsmInject(method = "instance(JLjava/lang/Throwable;)J", target = InjectionPoint.EXCEPTION_EXIT)
        fun observe(@Argument(0) number: Long, @This receiver: Any, @Thrown failure: Throwable) {
            Events.receiver = receiver
            Events.arguments = arrayOf(number, failure)
        }
    }

    @AsmMixin(TARGET)
    object ConstructorMixin {
        @JvmStatic @AsmInject(method = "<init>()V", target = InjectionPoint.EXCEPTION_EXIT)
        fun observe() { }
    }

    @AsmMixin(TARGET)
    object InlineMixin {
        @JvmStatic @AsmInject(method = METHOD, target = InjectionPoint.EXCEPTION_EXIT, inline = true)
        fun observe() { }
    }

    @AsmMixin(TARGET)
    object CancelMixin {
        @JvmStatic @AsmInject(method = METHOD, target = InjectionPoint.EXCEPTION_EXIT, cancellable = true)
        fun observe(callback: CallbackInfo) { callback.cancel() }
    }

    @AsmMixin(TARGET)
    object OffsetMixin {
        @JvmStatic
        @AsmInject(method = METHOD, target = InjectionPoint.EXCEPTION_EXIT, at = At(shift = Shift.AFTER))
        fun observe() { }
    }

    @AsmMixin(TARGET)
    object LocalMixin {
        @JvmStatic @AsmInject(method = METHOD, target = InjectionPoint.EXCEPTION_EXIT)
        fun observe(@Local(index = 0) value: Int) = value
    }

    @AsmMixin(TARGET)
    object NarrowMixin {
        @JvmStatic @AsmInject(method = METHOD, target = InjectionPoint.EXCEPTION_EXIT)
        fun observe(@Thrown failure: IllegalArgumentException) = failure
    }

    @AsmMixin(TARGET)
    object CountMixin {
        @JvmStatic @AsmInject(method = METHOD, target = InjectionPoint.EXCEPTION_EXIT, require = 2)
        fun observe() { }
    }
}
