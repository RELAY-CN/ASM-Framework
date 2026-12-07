package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.data.MixinAnnotations
import kim.der.relaycn.asm.support.TestBytecode
import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.transformer.AsmProcessor
import kim.der.relaycn.asm.transformer.AsmTransformException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes.*
import org.objectweb.asm.tree.ClassNode
import kotlin.test.*

/** 用不满足交换律的 +1、×2 验证运行时组合次序，不能只检查注册列表。 */
class MixinPriorityTest {
    @BeforeEach @AfterEach
    fun clear() = AsmRegistry.clear()

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun higherPriorityRunsFirstAndLaterHandlerReceivesItsReturnValue(pathFirst: Boolean) {
        register(TimesTwo::class.java, 10, pathFirst)
        register(PlusOne::class.java, 20, !pathFirst)
        assertEquals(8, value())
    }

    @Test
    fun equalExplicitPrioritiesKeepRegistrationOrderAcrossRegistrationKinds() {
        register(PlusOne::class.java, 0)
        register(TimesTwo::class.java, 0, path = true)
        assertEquals(8, value())
        clear()
        register(TimesTwo::class.java, 0, path = true)
        register(PlusOne::class.java, 0)
        assertEquals(7, value())
    }

    @ParameterizedTest
    @ValueSource(ints = [-1, 20, -2])
    fun unspecifiedPriorityRejectsOverlappingMethodsRegardlessOfApplicationOrder(otherPriority: Int) {
        register(PlusOne::class.java)
        register(TimesTwo::class.java, otherPriority)
        val original = targetBytes()
        val saved = original.copyOf()
        val failure = assertFailsWith<AsmTransformException> {
            AsmProcessor().transform(TARGET, original, TestMixins.source(javaClass))
        }
        val message = failure.cause?.message.orEmpty()
        assertTrue(message.contains("value()I"), message)
        assertTrue(message.contains("set an explicit priority"), message)
        assertTrue(message.contains("PlusOne"), message)
        assertTrue(message.contains("TimesTwo"), message)
        assertContentEquals(saved, original)
    }

    @Test
    fun unspecifiedPriorityAllowsDifferentOverloadsAndSeveralHandlersFromOneMixin() {
        register(TwoHandlers::class.java)
        register(OtherOverload::class.java)
        val target = transform()
        assertEquals(7, TestReflection.method(target, "value()I").invoke(null))
        assertEquals(13, TestReflection.method(target, "value(I)I").invoke(null, 3))
    }

    @Test
    fun optionalUnmatchedHandlerDoesNotClaimAMethod() {
        register(NoMatch::class.java, 20)
        register(PlusOne::class.java)
        assertEquals(4, value())
    }

    @ParameterizedTest
    @ValueSource(classes = [OverwriteValue::class, ReplaceMethods::class, WrapValue::class, RemoveValue::class])
    fun structuralMethodEditsParticipateInConflictDetection(structural: Class<*>) {
        register(PlusOne::class.java, 20)
        register(structural)
        val failure = assertFailsWith<AsmTransformException> { transform() }
        val message = failure.cause?.message.orEmpty()
        assertTrue(message.contains("set an explicit priority"), message)
        assertTrue(message.contains("value()I"), message)
        assertTrue(message.contains("PlusOne"), message)
        assertTrue(message.contains(structural.simpleName), message)
    }

    @Test
    fun copiedMethodParticipatesInConflictDetection() {
        register(CopyValue::class.java, 20)
        register(ModifyCopied::class.java)
        val failure = assertFailsWith<AsmTransformException> { transform() }
        val message = failure.cause?.message.orEmpty()
        assertTrue(message.contains("copied()I"), message)
        assertTrue(message.contains("set an explicit priority"), message)
        assertTrue(message.contains("CopyValue"), message)
        assertTrue(message.contains("ModifyCopied"), message)
    }

    @Test
    fun explicitOverwriteAndReturnModifierCompose() {
        register(OverwriteValue::class.java, 30)
        register(TimesTwo::class.java, 20)
        assertEquals(20, value())
    }

    @Test
    fun reusedProcessorDoesNotCarryClaimsIntoLaterTransforms() {
        val processor = AsmProcessor()
        val source = TestMixins.source(javaClass)
        register(PlusOne::class.java)
        val first = processor.transform(TARGET, targetBytes(), source)
        assertEquals(4, TestReflection.method(TestBytecode.verifyAndLoad(first), "value()I").invoke(null))
        clear()
        register(TimesTwo::class.java)
        val second = processor.transform(TARGET, first, source)
        assertEquals(8, TestReflection.method(TestBytecode.verifyAndLoad(second), "value()I").invoke(null))
    }

    @ParameterizedTest
    @ValueSource(classes = [WrapValue::class, WrapDynamic::class])
    fun generatedMethodsRequireExplicitPrioritiesForLaterModifiers(wrapper: Class<*>) {
        val bytes = targetBytes(dynamic = wrapper == WrapDynamic::class.java)
        val processor = AsmProcessor()
        val source = TestMixins.source(javaClass)
        register(wrapper, 20)
        val first = processor.transform(TARGET, bytes, source)
        assertEquals(4, TestReflection.method(TestBytecode.verifyAndLoad(first), "value()I").invoke(null))
        val node = ClassNode().also { ClassReader(first).accept(it, 0) }
        // 从真实产物取得辅助签名，避免把框架内部命名规则复制到测试。
        val generated = node.methods.single { it.name != "value" }.let { it.name + it.desc }
        register(ModifyGenerated::class.java, methodSignature = generated)
        val failure = assertFailsWith<AsmTransformException> { processor.transform(TARGET, bytes, source) }
        val message = failure.cause?.message.orEmpty()
        assertTrue(message.contains("set an explicit priority"), message)
        assertTrue(message.contains(generated), message)
        assertTrue(message.contains(wrapper.simpleName), message)
        assertTrue(message.contains("ModifyGenerated"), message)

        clear()
        register(wrapper, 20)
        register(ModifyGenerated::class.java, 0, methodSignature = generated)
        val composed = TestBytecode.verifyAndLoad(processor.transform(TARGET, bytes, source))
        assertEquals(7, TestReflection.method(composed, "value()I").invoke(null))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun removingSynchronizationClaimsOnlyActualChanges(synchronized: Boolean) {
        register(RemoveSynchronization::class.java, 20)
        register(PlusOne::class.java)
        val bytes = targetBytes(synchronized = synchronized)
        if (synchronized) {
            val failure = assertFailsWith<AsmTransformException> {
                AsmProcessor().transform(TARGET, bytes, TestMixins.source(javaClass))
            }
            assertTrue(failure.cause?.message.orEmpty().contains("set an explicit priority"))
        } else {
            val result = TestBytecode.verifyAndLoad(AsmProcessor().transform(TARGET, bytes, TestMixins.source(javaClass)))
            assertEquals(4, TestReflection.method(result, "value()I").invoke(null))
        }
    }

    private fun register(type: Class<*>, priority: Int = -1, path: Boolean = false, methodSignature: String? = null) {
        val node = ClassNode().also { ClassReader(TestMixins.bytes(type)).accept(it, 0) }
        val annotation = node.visibleAnnotations.single { it.desc == MixinAnnotations.ASM_MIXIN.descriptor }
        // 不写 priority 时，必须实际读取当前注解 classfile 的默认值。
        if (priority != -1) annotation.values.addAll(listOf("priority", priority))
        if (methodSignature != null) {
            val values = node.methods.flatMap { it.visibleAnnotations.orEmpty() }
                .single { it.desc == MixinAnnotations.MODIFY_RETURN_VALUE.descriptor }.values
            values[values.indexOf("method") + 1] = methodSignature
        }
        val writer = ClassWriter(0)
        node.accept(writer)
        val source = TestMixins.source(type)
        if (path) AsmRegistry.registerWithPathMatcher(writer.toByteArray(), source) { it == TARGET }
        else AsmRegistry.register(writer.toByteArray(), source)
    }

    private fun transform(): Class<*> = TestBytecode.verifyAndLoad(
        AsmProcessor().transform(TARGET, targetBytes(), TestMixins.source(javaClass)),
    )

    private fun value(): Any? = TestReflection.method(transform(), "value()I").invoke(null)

    private fun targetBytes(dynamic: Boolean = false, synchronized: Boolean = false): ByteArray = ClassWriter(0).apply {
        visit(V11, ACC_PUBLIC, TARGET, null, "java/lang/Object", null)
        for (descriptor in listOf("()I", "(I)I")) {
            val access = ACC_PUBLIC or ACC_STATIC or if (synchronized) ACC_SYNCHRONIZED else 0
            visitMethod(access, "value", descriptor, null, null).apply {
                visitCode()
                if (dynamic) {
                    visitInvokeDynamicInsn("constant", "()I", Handle(
                        H_INVOKESTATIC, "kim/der/relaycn/asm/MixinPriorityTest", "bootstrap",
                        "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;", false,
                    ))
                } else visitInsn(ICONST_3)
                visitInsn(IRETURN)
                visitMaxs(1, if (descriptor == "()I") 0 else 1)
                visitEnd()
            }
        }
        visitEnd()
    }.toByteArray()

    @AsmMixin(TARGET)
    object PlusOne {
        @JvmStatic @ModifyReturnValue(method = "value()I") fun add(value: Int) = value + 1
    }

    @AsmMixin(TARGET)
    object TimesTwo {
        @JvmStatic @ModifyReturnValue(method = "value()I") fun multiply(value: Int) = value * 2
    }

    @AsmMixin(TARGET)
    object TwoHandlers {
        @JvmStatic @ModifyReturnValue(method = "value()I") fun addOne(value: Int) = value + 1
        @JvmStatic @ModifyReturnValue(method = "value()I") fun addThree(value: Int) = value + 3
    }

    @AsmMixin(TARGET)
    object OtherOverload {
        @JvmStatic @ModifyReturnValue(method = "value(I)I") fun add(value: Int) = value + 10
    }

    @AsmMixin(TARGET)
    object NoMatch {
        @JvmStatic @Group(name = "optional", min = 0)
        @ModifyConstant(method = "value()I", constant = "100")
        fun absent(value: Int) = value + 1
    }

    @AsmMixin(TARGET)
    object OverwriteValue {
        @JvmStatic @Overwrite(method = "value()I") fun replace() = 10
    }

    @AsmMixin(TARGET) @ReplaceAllMethods
    object ReplaceMethods

    @AsmMixin(TARGET)
    object WrapValue {
        @JvmStatic @WrapMethod(method = "value()I") fun wrap(original: Operation<Int>) = original.call() + 1
    }

    @AsmMixin(TARGET)
    object WrapDynamic {
        @JvmStatic @WrapOperation(method = "value()I") fun wrap(original: Operation<Int>) = original.call() + 1
    }

    @AsmMixin(TARGET)
    object ModifyGenerated {
        @JvmStatic @ModifyReturnValue(method = "generated()I") fun multiply(value: Int) = value * 2
    }

    @AsmMixin(TARGET)
    object RemoveSynchronization {
        @JvmStatic @RemoveSynchronized(method = "value()I") fun remove() = Unit
    }

    @AsmMixin(TARGET)
    object RemoveValue {
        @JvmStatic @RemoveMethod(method = "value()I") fun remove() = Unit
    }

    @AsmMixin(TARGET)
    object CopyValue {
        @JvmStatic @Copy(method = "copied()I") fun copy() = 10
    }

    @AsmMixin(TARGET)
    object ModifyCopied {
        @JvmStatic @ModifyReturnValue(method = "copied()I") fun add(value: Int) = value + 1
    }

    companion object {
        private const val TARGET = "priority/Target"

        @JvmStatic
        fun bootstrap(
            lookup: java.lang.invoke.MethodHandles.Lookup,
            name: String,
            type: java.lang.invoke.MethodType,
        ): java.lang.invoke.CallSite = java.lang.invoke.ConstantCallSite(
            java.lang.invoke.MethodHandles.constant(Int::class.javaPrimitiveType, 3).asType(type),
        )
    }
}
