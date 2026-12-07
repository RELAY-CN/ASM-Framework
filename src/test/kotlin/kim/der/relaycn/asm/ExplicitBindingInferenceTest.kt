/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.support.TestMixins

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.transformer.AsmProcessor
import kim.der.relaycn.asm.transformer.AsmTransformException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.lang.reflect.InvocationTargetException

/** 自动推断必须按实际绑定位置筛选重载，配置错误不能伪装成候选不匹配。 */
class ExplicitBindingInferenceTest {
    @BeforeEach
    @AfterEach
    fun reset() {
        AsmRegistry.clear()
        Events.values.clear()
        Events.failure = null
        Events.receiver = null
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun selectsTheOnlyCompatibleArgumentOverload(exceptionExit: Boolean) {
        val mixin = if (exceptionExit) ExceptionMixin::class.java else HeadMixin::class.java
        val target = transform(mixin, throws = exceptionExit)
        val method = target.getMethod("run", Long::class.javaPrimitiveType)
        if (exceptionExit) {
            val failure = assertThrows(InvocationTargetException::class.java) { method.invoke(null, 42L) }.cause
            assertSame(failure, Events.failure)
        } else {
            method.invoke(null, 42L)
        }
        target.getMethod("run").invoke(null)
        target.getMethod("run", Int::class.javaPrimitiveType).invoke(null, 7)
        assertEquals(listOf(42L), Events.values)
    }

    @Test
    fun excludesOverloadsWithReusedArgumentSlots() {
        val target = transform(ReturnMixin::class.java, reusedOverload = true)
        target.getMethod("run", Long::class.javaPrimitiveType).invoke(null, 42L)
        target.getMethod("run", Long::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
            .invoke(null, 7L, false)
        assertEquals(listOf(42L), Events.values)
    }

    @Test
    fun excludesStaticOverloadsForAnExplicitReceiver() {
        val target = transform(ReceiverMixin::class.java, instance = true)
        val receiver = target.getDeclaredConstructor().newInstance()
        target.getMethod("run", Long::class.javaPrimitiveType).invoke(receiver, 42L)
        assertSame(receiver, Events.receiver)
    }

    @Test
    fun preservesInvalidBindingConfigurationDuringInference() {
        val failure = assertThrows(AsmTransformException::class.java) { transform(InvalidMixin::class.java) }
        assertTrue(failure.cause?.message.orEmpty().contains("@AllArguments"), failure.toString())
    }

    private fun transform(
        mixin: Class<*>,
        throws: Boolean = false,
        reusedOverload: Boolean = false,
        instance: Boolean = false,
    ): Class<*> {
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, TARGET, null, "java/lang/Object", null)
        writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null).apply {
            visitCode()
            visitVarInsn(Opcodes.ALOAD, 0)
            visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
            visitInsn(Opcodes.RETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        val descriptors = mutableListOf("()V", "(I)V", "(J)V")
        if (reusedOverload) {
            descriptors.add("(JZ)V")
        }
        for (descriptor in descriptors) {
            val access = Opcodes.ACC_PUBLIC or if (instance && descriptor == "(J)V") 0 else Opcodes.ACC_STATIC
            writer.visitMethod(access, "run", descriptor, null, null).apply {
                visitCode()
                if (descriptor == "(JZ)V") {
                    // 原方法合法复用宽参数槽，但 RETURN handler 不能再按 long 读取。
                    visitInsn(Opcodes.ACONST_NULL)
                    visitVarInsn(Opcodes.ASTORE, 0)
                }
                if (throws && descriptor == "(J)V") {
                    visitTypeInsn(Opcodes.NEW, "java/lang/IllegalStateException")
                    visitInsn(Opcodes.DUP)
                    visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/IllegalStateException", "<init>", "()V", false)
                    visitInsn(Opcodes.ATHROW)
                } else {
                    visitInsn(Opcodes.RETURN)
                }
                visitMaxs(0, 0)
                visitEnd()
            }
        }
        writer.visitEnd()
        TestMixins.register(mixin)
        val bytes = AsmProcessor().transform(TARGET, writer.toByteArray(), TestMixins.source(javaClass))
        return object : ClassLoader(javaClass.classLoader) {
            fun define(): Class<*> = defineClass(TARGET, bytes, 0, bytes.size)
        }.define()
    }

    companion object {
        private const val TARGET = "ExplicitBindingInferenceTarget"
    }

    object Events {
        val values = mutableListOf<Long>()
        var failure: Throwable? = null
        var receiver: Any? = null
    }

    @AsmMixin(TARGET)
    object HeadMixin {
        @JvmStatic
        @AsmInject
        fun run(@Argument(0) number: Long) { Events.values.add(number) }
    }

    @AsmMixin(TARGET)
    object ReturnMixin {
        @JvmStatic
        @AsmInject(target = InjectionPoint.RETURN)
        fun run(@Argument(0) number: Long) { Events.values.add(number) }
    }

    @AsmMixin(TARGET)
    object ExceptionMixin {
        @JvmStatic
        @AsmInject(target = InjectionPoint.EXCEPTION_EXIT)
        fun run(@Argument(0) number: Long, @Thrown failure: Throwable) {
            Events.values.add(number)
            Events.failure = failure
        }
    }

    @AsmMixin(TARGET)
    object ReceiverMixin {
        @JvmStatic
        @AsmInject
        fun run(@This receiver: Any) { Events.receiver = receiver }
    }

    @AsmMixin(TARGET)
    object InvalidMixin {
        @JvmStatic
        @AsmInject
        fun run(@AllArguments arguments: Array<String>) { arguments.size }
    }
}
