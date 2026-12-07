/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.support.TestMixins

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.fixture.ConvenienceFixtures
import kim.der.relaycn.asm.injector.AsmInjectorFactory
import kim.der.relaycn.asm.support.TestReflection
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
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.LdcInsnNode
import java.lang.reflect.InvocationTargetException

/** 使用真实 Java/Kotlin 目标，验证签名绑定不依赖 LVT、不抢占参数位置或改变异常。 */
class OriginBindingTest {
    @BeforeEach
    @AfterEach
    fun reset() {
        AsmRegistry.clear()
        Events.values.clear()
        Events.failure = null
        ConvenienceFixtures.JavaMixin.origin = null
        ConvenienceFixtures.JavaMixin.captured = 0
    }

    @ParameterizedTest
    @ValueSource(strings = [JAVA_TARGET, KOTLIN_TARGET])
    fun bindsTheEnclosingMethodAtHeadReturnAndBeforeAfterInvocations(name: String) {
        val target = transform(name, ObserveMixin::class.java)
        val result = TestReflection.invoke(TestReflection.newInstance(target), UNIQUE, 7)
        val signature = "${name.replace('/', '.')}.unique(I)Ljava/lang/String;"
        assertEquals("47", result)
        assertEquals(listOf("head:$signature:7", "before:$signature:47:7",
            "after:$signature:47:7", "return:$signature:7"), Events.values)
    }

    @ParameterizedTest
    @ValueSource(strings = [JAVA_TARGET, KOTLIN_TARGET])
    fun preservesTheEscapingExceptionAndDistinguishesOverloadDescriptors(name: String) {
        val target = transform(name, ObserveMixin::class.java)
        val instance = TestReflection.newInstance(target)
        val failure = IllegalArgumentException("original")
        val invocation = assertThrows(InvocationTargetException::class.java) {
            TestReflection.invoke(instance, "fail(Ljava/lang/Throwable;)V", failure)
        }
        assertSame(failure, invocation.cause)
        assertEquals("Invocation failed: ${name.replace('/', '.')}.fail(Ljava/lang/Throwable;)V", invocation.message)
        assertSame(failure, Events.failure)
        TestReflection.invoke(instance, "overload(I)V", 7)
        TestReflection.invoke(instance, "overload(J)V", 42L)
        val owner = name.replace('/', '.')
        assertEquals(listOf("$owner.fail(Ljava/lang/Throwable;)V", "$owner.overload(I)V", "$owner.overload(J)V"), Events.values)
    }

    @Test
    fun supportsJavaHandlerSyntaxAndCombinesOriginWithTypeInferredLocal() {
        val target = transform(JAVA_TARGET, ConvenienceFixtures.JavaMixin::class.java, stripDebug = false)
        assertEquals("47", TestReflection.invoke(TestReflection.newInstance(target), UNIQUE, 7))
        assertEquals(47L, ConvenienceFixtures.JavaMixin.captured)
        assertEquals("${JAVA_TARGET.replace('/', '.')}.unique(I)Ljava/lang/String;", ConvenienceFixtures.JavaMixin.origin)
    }

    @Test
    fun supportsKotlinObjectInstanceHandlerWithoutJvmStatic() {
        val target = transform(KOTLIN_TARGET, InstanceMixin::class.java)
        TestReflection.invoke(TestReflection.newInstance(target), UNIQUE, 7)
        assertEquals(listOf("${KOTLIN_TARGET.replace('/', '.')}.unique(I)Ljava/lang/String;"), Events.values)
    }

    @Test
    fun emitsTheSignatureAsAStringConstant() {
        val bytes = transformBytes(JAVA_TARGET, ObserveMixin::class.java, stripDebug = true)
        val node = ClassNode().also { ClassReader(bytes).accept(it, 0) }
        val constants = node.methods.single { it.name == "unique" }.instructions.filterIsInstance<LdcInsnNode>()
        assertEquals(4, constants.count { it.cst == "${JAVA_TARGET.replace('/', '.')}.unique(I)Ljava/lang/String;" })
    }

    @ParameterizedTest
    @ValueSource(strings = ["before", "after"])
    fun publicInjectorFactoryUsesItsSingleExplicitTarget(handlerName: String) {
        val node = ClassNode().also { target ->
            javaClass.getResourceAsStream("/$JAVA_TARGET.class")!!.use {
                ClassReader(it).accept(target, ClassReader.EXPAND_FRAMES)
            }
        }
        val handler = TestMixins.method(ObserveMixin::class.java, "$handlerName(Ljava/lang/String;JI)V")
        val point = handler.getAnnotation(kim.der.relaycn.asm.data.MixinAnnotations.ASM_INJECT)!!.target
        val injector = AsmInjectorFactory.createInjector(
            point, handler, TestMixins.info(ObserveMixin::class.java, listOf(JAVA_TARGET)),
            TestMixins.hierarchy(javaClass),
        )
        assertEquals(1, injector.injectCount(node.methods.single { it.name == "unique" }))
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
        node.accept(writer)
        val bytes = writer.toByteArray()
        val target = object : ClassLoader(javaClass.classLoader) {
            fun define(): Class<*> = defineClass(JAVA_TARGET.replace('/', '.'), bytes, 0, bytes.size)
        }.define()
        assertEquals("47", TestReflection.invoke(TestReflection.newInstance(target), UNIQUE, 7))
        assertEquals(listOf("$handlerName:${JAVA_TARGET.replace('/', '.')}.unique(I)Ljava/lang/String;:47:7"), Events.values)
    }

    @Test
    fun rejectsInvalidDeclarationsEvenWithNoMatchingInstruction() {
        for ((mixin, message) in listOf(
            WrongTypeMixin::class.java to "String",
            ConflictingMixin::class.java to "multiple",
            InlineMixin::class.java to "inline",
            SpecializedMixin::class.java to "@AsmInject",
            ReplaceMixin::class.java to "REPLACE",
        )) {
            AsmRegistry.clear()
            val failure = assertThrows(AsmTransformException::class.java) { transform(JAVA_TARGET, mixin) }
            assertTrue(failure.cause?.message.orEmpty().contains(message), failure.cause.toString())
        }
    }

    private fun transform(name: String, mixin: Class<*>, stripDebug: Boolean = true): Class<*> {
        val bytes = transformBytes(name, mixin, stripDebug)
        return object : ClassLoader(javaClass.classLoader) {
            fun define(): Class<*> = defineClass(name.replace('/', '.'), bytes, 0, bytes.size)
        }.define()
    }

    private fun transformBytes(name: String, mixin: Class<*>, stripDebug: Boolean): ByteArray {
        var source = javaClass.getResourceAsStream("/$name.class")!!.use { it.readBytes() }
        if (stripDebug) {
            val writer = ClassWriter(0)
            ClassReader(source).accept(writer, ClassReader.SKIP_DEBUG)
            source = writer.toByteArray()
        }
        TestMixins.register(mixin)
        return AsmProcessor().transform(name, source, TestMixins.source(javaClass))
    }

    companion object {
        private const val JAVA_TARGET = LocalInferenceTest.JAVA_TARGET
        private const val KOTLIN_TARGET = LocalInferenceTest.KOTLIN_TARGET
        private const val UNIQUE = "unique(I)Ljava/lang/String;"
        private const val CALL = "java/lang/Long.toString(J)Ljava/lang/String;"
    }

    object Events {
        val values = mutableListOf<String>()
        var failure: Throwable? = null
    }

    @AsmMixin(targets = [JAVA_TARGET, KOTLIN_TARGET])
    object ObserveMixin {
        @JvmStatic @AsmInject(method = UNIQUE, require = 1)
        fun head(@Origin signature: String, input: Int) { Events.values.add("head:$signature:$input") }

        @JvmStatic @AsmInject(method = UNIQUE, target = InjectionPoint.RETURN, require = 1)
        fun returned(@Origin signature: String, input: Int) { Events.values.add("return:$signature:$input") }

        @JvmStatic @AsmInject(method = UNIQUE, target = InjectionPoint.INVOKE, at = At(target = CALL), require = 1)
        fun before(@Origin signature: String, called: Long, input: Int) {
            Events.values.add("before:$signature:$called:$input")
        }

        @JvmStatic @AsmInject(method = UNIQUE, target = InjectionPoint.INVOKE_ASSIGN, at = At(target = CALL), require = 1)
        fun after(@Origin signature: String, called: Long, input: Int) {
            Events.values.add("after:$signature:$called:$input")
        }

        @JvmStatic @AsmInject(method = "fail(Ljava/lang/Throwable;)V", target = InjectionPoint.EXCEPTION_EXIT, require = 1)
        fun failed(@Origin signature: String, @Thrown failure: Throwable) {
            Events.values.add(signature)
            Events.failure = failure
        }

        @JvmStatic @AsmInject(method = "overload(I)V", require = 1)
        fun integer(@Origin signature: String) { Events.values.add(signature) }

        @JvmStatic @AsmInject(method = "overload(J)V", require = 1)
        fun long(@Origin signature: String) { Events.values.add(signature) }
    }

    @AsmMixin(KOTLIN_TARGET)
    object InstanceMixin {
        @AsmInject(method = UNIQUE, require = 1)
        fun observe(@Origin signature: String) { Events.values.add(signature) }
    }

    @AsmMixin(JAVA_TARGET)
    object WrongTypeMixin {
        @JvmStatic @Group(name = "optional", min = 0)
        @AsmInject(method = UNIQUE, target = InjectionPoint.THROW)
        fun observe(@Origin signature: Any) { Events.values.add(signature.toString()) }
    }

    @AsmMixin(JAVA_TARGET)
    object ConflictingMixin {
        @JvmStatic @Group(name = "optional", min = 0)
        @AsmInject(method = UNIQUE, target = InjectionPoint.THROW)
        fun observe(@Origin @Argument(0) signature: String) { Events.values.add(signature) }
    }

    @AsmMixin(JAVA_TARGET)
    object InlineMixin {
        @JvmStatic @AsmInject(method = UNIQUE, inline = true)
        fun observe(@Origin signature: String) { Events.values.add(signature) }
    }

    @AsmMixin(JAVA_TARGET)
    object SpecializedMixin {
        @JvmStatic @ModifyReturnValue(method = UNIQUE)
        fun observe(@Origin value: String): String = value
    }

    @AsmMixin(JAVA_TARGET)
    object ReplaceMixin {
        @JvmStatic @AsmInject(method = UNIQUE, target = InjectionPoint.INVOKE, at = At(target = CALL, shift = Shift.REPLACE))
        fun observe(@Origin signature: String): String = signature
    }
}
