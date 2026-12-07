/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm

import kim.der.relaycn.asm.support.TestMixins

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.support.TestBytecode
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.transformer.AsmProcessor
import kim.der.relaycn.asm.transformer.AsmTransformException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import java.lang.reflect.InvocationTargetException

/** TAIL 只观察正常返回；异常和无限循环不能伪装成一次命中。 */
class TailExitContractTest {
    @BeforeEach @AfterEach
    fun reset() { AsmRegistry.clear(); calls = 0 }

    @ParameterizedTest
    @ValueSource(classes = [OptionalTail::class, OptionalInlineTail::class])
    fun missingReturnKeepsOriginalFailureAndDoesNotInjectDeadCode(mixin: Class<*>) {
        val original = targetBytes()
        TestMixins.register(mixin)
        val bytes = AsmProcessor().transform(TARGET, original, TestMixins.source(javaClass))
        val type = TestBytecode.verifyAndLoad(bytes)
        val failure = IllegalArgumentException("original")
        for (signature in listOf("fail(Ljava/lang/Throwable;)I", "failVoid(Ljava/lang/Throwable;)V")) {
            val thrown = assertThrows(InvocationTargetException::class.java) {
                TestReflection.method(type, signature).invoke(null, failure)
            }
            assertSame(failure, thrown.cause, signature)
        }
        assertEquals(0, calls)
        // 不调用无限循环；比较有效 opcode，防止追加不可达 handler 仍被计为一次成功。
        fun opcodes(input: ByteArray) = ClassNode().also { ClassReader(input).accept(it, 0) }
            .methods.associate { it.name to it.instructions.map { instruction -> instruction.opcode }.filter { it >= 0 } }
        assertEquals(opcodes(original), opcodes(bytes))
    }

    @ParameterizedTest
    @ValueSource(classes = [RequiredTail::class, RequiredInlineTail::class])
    fun requiredTailFailsDuringTransformationWhenThereIsNoReturn(mixin: Class<*>) {
        TestMixins.register(mixin)
        val failure = assertThrows(AsmTransformException::class.java) {
            AsmProcessor().transform(TARGET, targetBytes(), TestMixins.source(javaClass))
        }
        assertTrue(failure.cause?.message.orEmpty().contains("actual 0"), failure.toString() + failure.cause)
    }

    private fun targetBytes(): ByteArray = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS).apply {
        visit(Opcodes.V11, Opcodes.ACC_PUBLIC, TARGET, null, "java/lang/Object", null)
        for ((name, result) in listOf("fail" to "I", "failVoid" to "V")) {
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, name, "(Ljava/lang/Throwable;)$result", null, null).apply {
                visitCode(); visitVarInsn(Opcodes.ALOAD, 0); visitInsn(Opcodes.ATHROW); visitMaxs(0, 0); visitEnd()
            }
        }
        visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "spin", "()V", null, null).apply {
            visitCode()
            val loop = Label()
            visitLabel(loop); visitJumpInsn(Opcodes.GOTO, loop); visitMaxs(0, 0); visitEnd()
        }
        visitEnd()
    }.toByteArray()

    companion object {
        private const val TARGET = "kim/der/relaycn/asm/fixture/TailNoReturnTarget"
        @JvmField var calls = 0
    }

    @AsmMixin(TARGET)
    object OptionalTail {
        @JvmStatic @Group(name = "optional", min = 0, max = 0)
        @AsmInject(method = "fail(Ljava/lang/Throwable;)I", target = InjectionPoint.TAIL)
        fun fail() { calls++ }
        @JvmStatic @Group(name = "optional", min = 0, max = 0)
        @AsmInject(method = "failVoid(Ljava/lang/Throwable;)V", target = InjectionPoint.TAIL)
        fun failVoid() { calls++ }
        @JvmStatic @Group(name = "optional", min = 0, max = 0)
        @AsmInject(method = "spin()V", target = InjectionPoint.TAIL)
        fun spin() { calls++ }
    }

    @AsmMixin(TARGET)
    object OptionalInlineTail {
        @JvmStatic @Group(name = "optional", min = 0, max = 0)
        @AsmInject(method = "fail(Ljava/lang/Throwable;)I", target = InjectionPoint.TAIL, inline = true)
        fun fail() { calls++ }
        @JvmStatic @Group(name = "optional", min = 0, max = 0)
        @AsmInject(method = "failVoid(Ljava/lang/Throwable;)V", target = InjectionPoint.TAIL, inline = true)
        fun failVoid() { calls++ }
        @JvmStatic @Group(name = "optional", min = 0, max = 0)
        @AsmInject(method = "spin()V", target = InjectionPoint.TAIL, inline = true)
        fun spin() { calls++ }
    }

    @AsmMixin(TARGET)
    object RequiredTail {
        @JvmStatic @AsmInject(method = "fail(Ljava/lang/Throwable;)I", target = InjectionPoint.TAIL, require = 1)
        fun fail() = Unit
    }

    @AsmMixin(TARGET)
    object RequiredInlineTail {
        @JvmStatic @AsmInject(method = "fail(Ljava/lang/Throwable;)I", target = InjectionPoint.TAIL, inline = true, require = 1)
        fun fail() = Unit
    }
}
