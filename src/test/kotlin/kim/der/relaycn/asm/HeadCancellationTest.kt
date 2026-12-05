/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.lang.reflect.InvocationTargetException

/** 重构前锁定 HEAD 取消返回、宽类型栈清理和出口 handler 的兼容行为。 */
class HeadCancellationTest {
    @BeforeEach @AfterEach
    fun reset() {
        AsmRegistry.clear()
        Events.cancel = true
        Events.value = null
        Events.calls.clear()
    }

    @ParameterizedTest
    @ValueSource(strings = ["wide()J", "decimal()D", "text()Ljava/lang/String;", "array()[Ljava/lang/String;", "nothing()V"])
    fun cancellationWithoutValueReturnsJvmDefaultAndSkipsBodyAndReturnHandler(signature: String) {
        val expected: Any? = when (signature) { "wide()J" -> 0L; "decimal()D" -> 0.0; else -> null }
        assertEquals(expected, TestReflection.invoke(transformed(), signature))
        assertEquals(listOf("head"), Events.calls)
    }

    @Test
    fun cancellationUnboxesWideValuesAndPreservesReferences() {
        val instance = transformed()
        val array = arrayOf("replacement")
        for ((signature, value) in listOf(
            "wide()J" to 99L, "decimal()D" to 3.25, "text()Ljava/lang/String;" to "replacement",
            "array()[Ljava/lang/String;" to array,
        )) {
            Events.value = value
            val actual = TestReflection.invoke(instance, signature)
            if (value === array) assertSame(array, actual) else assertEquals(value, actual)
        }
        assertEquals(List(4) { "head" }, Events.calls)
    }

    @Test
    fun uncancelledWideHandlerReturnIsDiscardedAndNormalExitStillRuns() {
        Events.cancel = false
        assertEquals(7L, TestReflection.invoke(transformed(), "wide()J"))
        assertEquals(listOf("head", "body", "return"), Events.calls)
    }

    @Test
    fun incompatibleCallbackValueStillFailsWithClassCastException() {
        Events.value = "not a Long"
        val failure = assertThrows(InvocationTargetException::class.java) {
            TestReflection.invoke(transformed(), "wide()J")
        }
        assertInstanceOf(ClassCastException::class.java, failure.cause)
        assertEquals(listOf("head"), Events.calls)
    }

    @Test
    fun wideHandlerReturnIsRemovedBeforeTheCancellationBranch() {
        val node = ClassNode().also { ClassReader(transformBytes()).accept(it, 0) }
        val wide = node.methods.single { it.name == "wide" }
        val call = wide.instructions.filterIsInstance<MethodInsnNode>().single {
            it.owner == Handler::class.java.name.replace('.', '/') && it.name == "wide"
        }
        // 直线流执行到 RETURN 会丢弃剩余栈，运行结果无法独自证明 handler 返回值已被清理。
        assertEquals(Opcodes.POP2, generateSequence(call.next) { it.next }.first { it.opcode >= 0 }.opcode)
    }

    private fun transformed(): Any {
        val result = transformBytes()
        val type = object : ClassLoader(javaClass.classLoader) {
            fun define(): Class<*> = defineClass(TARGET.replace('/', '.'), result, 0, result.size)
        }.define()
        return TestReflection.newInstance(type)
    }

    private fun transformBytes(): ByteArray {
        val bytes = javaClass.getResourceAsStream("/$TARGET.class")!!.use { it.readBytes() }
        AsmRegistry.register(Handler::class.java)
        return AsmProcessor().transform(TARGET, bytes, javaClass.classLoader)
    }

    companion object { private const val TARGET = "kim/der/relaycn/asm/HeadCancellationTest\$Target" }

    object Events {
        var cancel = true
        var value: Any? = null
        val calls = mutableListOf<String>()
        fun head(callback: CallbackInfo): Long {
            calls.add("head")
            if (cancel) {
                if (value != null) callback.setReturnValue(value) else callback.cancel()
            }
            return 123L
        }
    }

    class Target {
        fun wide(): Long { Events.calls.add("body"); return 7L }
        fun decimal(): Double { Events.calls.add("body"); return 1.5 }
        fun text(): String { Events.calls.add("body"); return "original" }
        fun array(): Array<String> { Events.calls.add("body"); return arrayOf("original") }
        fun nothing() { Events.calls.add("body") }
    }

    @AsmMixin(TARGET)
    object Handler {
        @JvmStatic @AsmInject(method = "wide()J", cancellable = true)
        fun wide(ci: CallbackInfo): Long = Events.head(ci)
        @JvmStatic @AsmInject(method = "decimal()D", cancellable = true)
        fun decimal(ci: CallbackInfo): Long = Events.head(ci)
        @JvmStatic @AsmInject(method = "text()Ljava/lang/String;", cancellable = true)
        fun text(ci: CallbackInfo): Long = Events.head(ci)
        @JvmStatic @AsmInject(method = "array()[Ljava/lang/String;", cancellable = true)
        fun array(ci: CallbackInfo): Long = Events.head(ci)
        @JvmStatic @AsmInject(method = "nothing()V", cancellable = true)
        fun nothing(ci: CallbackInfo): Long = Events.head(ci)
        @JvmStatic @AsmInject(method = "wide()J", target = InjectionPoint.RETURN)
        fun returned() { Events.calls.add("return") }
    }
}
