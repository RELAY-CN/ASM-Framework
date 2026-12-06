/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.fixture.SingletonHandlerFixtures
import kim.der.relaycn.asm.fixture.SingletonHandlerFixtures.Events
import kim.der.relaycn.asm.injector.AbstractAsmInjector
import kim.der.relaycn.asm.support.TestBytecode
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.MethodNode

class HandlerInstanceContractTest {
    @BeforeEach @AfterEach
    fun reset() {
        AsmRegistry.clear()
        Events.calls = 0
        Events.initialized = 0
    }

    @ParameterizedTest
    @ValueSource(classes = [
        SingletonHandlerFixtures.InstanceField::class,
        SingletonHandlerFixtures.WrongStaticField::class,
        SingletonHandlerFixtures.PrivateSingleton::class,
        SingletonHandlerFixtures.PublicSingleton::class,
        KotlinSingleton::class,
    ])
    fun selectsTheSameReceiverContractForEveryInjectionPath(mixin: Class<*>) {
        val type = transform(mixin)
        assertEquals(0, Events.initialized, "转换与验证不得执行 Mixin 类初始化")
        TestReflection.method(type, "head()V").invoke(null)
        assertEquals(42, TestReflection.method(type, "modified()I").invoke(null))
        assertEquals(43, TestReflection.method(type, "wrapped()I").invoke(null))
        TestReflection.method(type, "invoke()V").invoke(null)
        assertEquals(2, Events.calls)
        if (mixin == SingletonHandlerFixtures.PublicSingleton::class.java || mixin == KotlinSingleton::class.java) {
            assertEquals(1, Events.initialized)
        }
    }

    @ParameterizedTest
    @ValueSource(classes = [SingletonHandlerFixtures.StaticHandler::class, KotlinStaticHandler::class])
    fun staticHandlersInitializeOnlyWhenTheTransformedMethodRuns(mixin: Class<*>) {
        val type = transform(mixin)
        assertEquals(0, Events.initialized)
        TestReflection.method(type, "head()V").invoke(null)
        assertEquals(1, Events.initialized)
        assertEquals(1, Events.calls)
    }

    @Test
    fun inlinedStaticHandlerDoesNotInitializeAnUnusedMixinSingleton() {
        val type = transform(KotlinInlineHandler::class.java)
        assertEquals(0, Events.initialized)
        TestReflection.method(type, "head()V").invoke(null)
        assertEquals(0, Events.initialized)
        assertEquals(1, Events.calls)
    }

    @Test
    fun protectedInstanceHelperStillSupportsNonPublicSingletonClasses() {
        val injector = object : AbstractAsmInjector(
            TestReflection.method(HiddenSingleton::class.java, "head()V"),
            AsmInfo(HiddenSingleton::class.java, listOf(TARGET)),
        ) {
            override fun inject(target: MethodNode) = false
            fun instance(): Any = getAsmInstance()
        }
        assertSame(HiddenSingleton, injector.instance())
    }

    private fun transform(mixin: Class<*>): Class<*> {
        AsmRegistry.register(mixin)
        return TestBytecode.verifyAndLoad(AsmProcessor().transform(TARGET, targetBytes(), javaClass.classLoader))
    }

    private fun targetBytes(): ByteArray = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS).apply {
        visit(Opcodes.V11, Opcodes.ACC_PUBLIC, TARGET, null, "java/lang/Object", null)
        for (name in listOf("head", "sink", "invoke", "modified", "wrapped")) {
            val returnsInt = name == "modified" || name == "wrapped"
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, name, if (returnsInt) "()I" else "()V", null, null).apply {
                visitCode()
                if (name == "invoke") visitMethodInsn(Opcodes.INVOKESTATIC, TARGET, "sink", "()V", false)
                if (returnsInt) visitIntInsn(Opcodes.BIPUSH, 41)
                visitInsn(if (returnsInt) Opcodes.IRETURN else Opcodes.RETURN)
                visitMaxs(0, 0)
                visitEnd()
            }
        }
        visitEnd()
    }.toByteArray()

    companion object {
        private const val TARGET = SingletonHandlerFixtures.TARGET
    }

    // 仅验证受保护的反射兼容入口；非公开 handler 不能从其他类的生成字节码直接访问。
    private object HiddenSingleton {
        fun head() = Unit
    }

    @AsmMixin(TARGET)
    object KotlinSingleton {
        init { Events.initialized++ }
        @AsmInject(method = "head()V") fun head() { Events.calls++ }
        @ModifyReturnValue(method = "modified()I") fun modify(value: Int) = value + 1
        @WrapMethod(method = "wrapped()I") fun wrap(original: Operation<Int>) = original.call() + 2
        @AsmInject(method = "invoke()V", target = InjectionPoint.INVOKE, at = At(target = "$TARGET.sink()V"))
        fun invoke() { Events.calls++ }
    }

    @AsmMixin(TARGET)
    object KotlinStaticHandler {
        init { Events.initialized++ }
        @JvmStatic @AsmInject(method = "head()V") fun head() { Events.calls++ }
    }

    @AsmMixin(TARGET)
    object KotlinInlineHandler {
        init { Events.initialized++ }
        @JvmStatic @AsmInject(method = "head()V", inline = true) fun head() { Events.calls++ }
    }
}
