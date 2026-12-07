/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.support.TestMixins

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.fixture.FieldValueFixtures
import kim.der.relaycn.asm.injector.AsmInjectorFactory
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.support.TestBytecode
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

/** 在真实 Java/Kotlin 字节码上验证私有字段绑定、迁移等价性和失败诊断。 */
class FieldValueBindingTest {
    @BeforeEach @AfterEach
    fun reset() {
        AsmRegistry.clear()
        Events.values.clear()
        Events.failure = null
        Events.cancelTail = false
        FieldValueFixtures.Handler.observed = null
        FieldValueFixtures.Handler.observedCount = 0
    }

    @ParameterizedTest
    @ValueSource(strings = [JAVA_TARGET, KOTLIN_TARGET])
    fun readsPrivateCurrentValuesAtHeadReturnAndBothCallSitesWithoutDebugInfo(name: String) {
        val target = transform(name, ObserveMixin::class.java)
        assertEquals("48", TestReflection.invoke(TestReflection.newInstance(target), RUN, 7))
        assertEquals(listOf("head:initial:41:2.5:tag:7", "before:updated:48:7", "after:updated:48:7", "return:updated"), Events.values)
        assertEquals(2.5, TestReflection.method(target, "staticRun()D").invoke(null))
        assertEquals("static:2.5", Events.values.last())
    }

    @ParameterizedTest
    @ValueSource(strings = [JAVA_TARGET, KOTLIN_TARGET])
    fun exceptionExitReadsCurrentFieldAndKeepsOriginalFailure(name: String) {
        val instance = TestReflection.newInstance(transform(name, ObserveMixin::class.java))
        val original = IllegalArgumentException("original")
        val failure = assertThrows(InvocationTargetException::class.java) {
            TestReflection.invoke(instance, "fail(Ljava/lang/Throwable;)V", original)
        }
        assertSame(original, failure.cause)
        assertSame(original, Events.failure)
        assertEquals(listOf("failure:failed"), Events.values)
        TestReflection.invoke(instance, "clear()V")
        assertEquals("clear:null", Events.values.last())
    }

    @Test
    fun supportsJavaHandlersAndKotlinInstanceHandlers() {
        val javaTarget = transform(JAVA_TARGET, FieldValueFixtures.Handler::class.java)
        TestReflection.invoke(TestReflection.newInstance(javaTarget), RUN, 1)
        assertEquals("initial", FieldValueFixtures.Handler.observed)
        assertEquals(41L, FieldValueFixtures.Handler.observedCount)
        AsmRegistry.clear()
        val kotlinTarget = transform(KOTLIN_TARGET, InstanceMixin::class.java)
        TestReflection.invoke(TestReflection.newInstance(kotlinTarget), RUN, 1)
        assertEquals(listOf("initial"), Events.values)
    }

    @Test
    fun preservesTheObservationWhenMigratingFromShadowAndInline() {
        for (mixin in listOf(LegacyMixin::class.java, InstanceMixin::class.java)) {
            AsmRegistry.clear()
            val instance = TestReflection.newInstance(transform(KOTLIN_TARGET, mixin))
            assertEquals("42", TestReflection.invoke(instance, RUN, 1))
        }
        assertEquals(listOf("initial", "initial"), Events.values)
    }

    @Test
    fun inferenceSkipsStaticOverloadForAnInstanceField() {
        val type = transform(JAVA_TARGET, InferredMixin::class.java)
        TestReflection.invoke(TestReflection.newInstance(type), "overloaded(I)V", 1)
        TestReflection.method(type, "overloaded(J)V").invoke(null, 2L)
        assertEquals(listOf("initial"), Events.values)
    }

    @Test
    fun bindsBusinessCallbackInfoInsteadOfCreatingAFrameworkCallback() {
        val instance = TestReflection.newInstance(transform(JAVA_TARGET, BusinessCallbackMixin::class.java))
        assertEquals("42", TestReflection.invoke(instance, RUN, 1))
        assertEquals(listOf("business"), Events.values)
    }

    @Test
    fun addedFieldUsesTargetDefaultInsteadOfMixinInitializer() {
        val instance = TestReflection.newInstance(transform(JAVA_TARGET, AddedFieldMixin::class.java))
        TestReflection.invoke(instance, RUN, 1)
        assertEquals(listOf("0"), Events.values)
    }

    @Test
    fun permitsStaticFieldAtConstructorHead() {
        TestReflection.newInstance(transform(JAVA_TARGET, StaticConstructorMixin::class.java))
        assertEquals(listOf("2.5"), Events.values)
    }

    @Test
    fun instanceCallBindingReadsTheEnclosingReceiver() {
        val instance = TestReflection.newInstance(transform(JAVA_TARGET, OtherReceiverMixin::class.java))
        assertEquals("called", TestReflection.invoke(instance, "otherReceiver()Ljava/lang/String;"))
        assertEquals(listOf("initial"), Events.values)
    }

    @ParameterizedTest
    @ValueSource(strings = [JAVA_TARGET, KOTLIN_TARGET])
    fun combinesFieldWriteObservationWithTailCancellationAndWideHandlerReturn(name: String) {
        val instance = TestReflection.newInstance(transform(name, FieldAndTailMixin::class.java))
        assertEquals("48", TestReflection.invoke(instance, RUN, 7))
        assertEquals(listOf("before:initial", "after:updated", "tail:updated:41"), Events.values)
        Events.values.clear()
        Events.cancelTail = true
        assertEquals("tail:42", TestReflection.invoke(instance, RUN, 1))
        assertEquals(listOf("before:updated", "after:updated", "tail:updated:41"), Events.values)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun rejectsFieldDeletionAcrossMixinsInEitherPriorityOrder(bindFirst: Boolean) {
        val binding = if (bindFirst) EarlyBindingMixin::class.java else LateBindingMixin::class.java
        for (deletion in listOf(DeleteLatentMixin::class.java, RemoveLatentMixin::class.java, RemoveLatentFieldMixin::class.java)) {
            AsmRegistry.clear()
            TestMixins.register(deletion)
            val failure = assertThrows(AsmTransformException::class.java) {
                val type = transform(JAVA_TARGET, binding) { node ->
                    // 没有原始读写或初始化指令，确保失败只来自跨 Mixin 的绑定/删除组合。
                    node.fields.add(FieldNode(Opcodes.ACC_PRIVATE, "latent", "I", null, null))
                }
                TestReflection.invoke(TestReflection.newInstance(type), RUN, 1)
            }
            assertTrue(failure.cause?.message.orEmpty().contains("@FieldValue"), failure.cause.toString())
            assertTrue(failure.cause?.message.orEmpty().contains("latent"), failure.cause.toString())
        }
    }

    @Test
    fun rejectsInvalidBindingsAndUnsupportedPathsEvenWhenNoInstructionMatches() {
        for ((mixin, message) in listOf(
            BlankMixin::class.java to "non-blank",
            MissingMixin::class.java to "missing",
            ConflictMixin::class.java to "multiple",
            InlineMixin::class.java to "non-inline",
            SpecializedMixin::class.java to "@AsmInject",
            ReplaceMixin::class.java to "REPLACE",
            WrongTypeMixin::class.java to "cannot assign",
            StaticInstanceMixin::class.java to "initialized instance",
            ConstructorMixin::class.java to "initialized instance",
            DeleteMixin::class.java to "@AsmDelete",
        )) {
            AsmRegistry.clear()
            val failure = assertThrows(AsmTransformException::class.java) { transform(JAVA_TARGET, mixin) }
            assertTrue(failure.cause?.message.orEmpty().contains(message), "$mixin: ${failure.cause}")
        }
    }

    @Test
    fun rejectsAmbiguousJvmFieldNamesInsteadOfChoosingByOrder() {
        val failure = assertThrows(AsmTransformException::class.java) {
            transform(JAVA_TARGET, InstanceMixin::class.java) { node ->
                node.fields.add(FieldNode(Opcodes.ACC_PRIVATE, "state", "I", null, null))
            }
        }
        assertTrue(failure.cause?.message.orEmpty().contains("multiple fields"), failure.cause.toString())
    }

    @Test
    fun rejectsRemoveFieldBeforeItCanLeaveReturnOrTailBindingsDangling() {
        for (mixin in listOf(RemoveReturnMixin::class.java, RemoveTailMixin::class.java, RemoveFieldMixin::class.java)) {
            AsmRegistry.clear()
            val failure = assertThrows(AsmTransformException::class.java) { transform(JAVA_TARGET, mixin) }
            assertTrue(failure.cause?.message.orEmpty().contains("@RemoveField"), failure.cause.toString())
            assertTrue(failure.cause?.message.orEmpty().contains("@FieldValue"), failure.cause.toString())
        }
    }

    @Test
    fun doesNotLoadOrInitializeTargetClassToResolveFields() {
        val name = "unavailable/FieldTarget"
        TestMixins.registerWithPathMatcher(InstanceMixin::class.java) { it == name }
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null)
        writer.visitField(Opcodes.ACC_PRIVATE, "state", "Ljava/lang/String;", null, null).visitEnd()
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, RUN.substringBefore('('), "(I)Ljava/lang/String;", null, null).apply {
            visitCode(); visitInsn(Opcodes.ACONST_NULL); visitInsn(Opcodes.ARETURN); visitMaxs(0, 0); visitEnd()
        }
        writer.visitEnd()
        // 将私有字段改为 static，避免为这个不可加载的目标构造实例。
        val node = ClassNode().also { ClassReader(writer.toByteArray()).accept(it, 0) }
        node.fields.single().access = Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC
        val source = ClassWriter(0).also(node::accept).toByteArray()
        val bytes = AsmProcessor().transform(name, source, TestMixins.source(javaClass))
        val transformed = ClassNode().also { ClassReader(bytes).accept(it, 0) }
        val field = transformed.methods.single().instructions.filterIsInstance<FieldInsnNode>()
            .single { it.name == "state" }
        assertEquals(name, field.owner)
        assertEquals(Opcodes.GETSTATIC, field.opcode)
    }

    @Test
    fun exceptionExitUsesSavedReceiverButOrdinaryReturnRejectsReplacedReceiver() {
        val original = IllegalStateException("original")
        val type = transform(JAVA_TARGET, ObserveMixin::class.java) { node ->
            val fail = node.methods.single { it.name == "fail" }
            fail.instructions.insertBefore(fail.instructions.last { it.opcode == Opcodes.ATHROW }, InsnList().apply {
                add(InsnNode(Opcodes.ACONST_NULL)); add(VarInsnNode(Opcodes.ASTORE, 0))
            })
        }
        val failure = assertThrows(InvocationTargetException::class.java) {
            TestReflection.invoke(TestReflection.newInstance(type), "fail(Ljava/lang/Throwable;)V", original)
        }
        assertSame(original, failure.cause)
        assertEquals(listOf("failure:failed"), Events.values)
        AsmRegistry.clear()
        val invalid = assertThrows(AsmTransformException::class.java) {
            transform(JAVA_TARGET, ObserveMixin::class.java) { node ->
                val run = node.methods.single { it.name == "run" }
                run.instructions.insertBefore(run.instructions.last { it.opcode == Opcodes.ARETURN }, InsnList().apply {
                    add(InsnNode(Opcodes.ACONST_NULL)); add(VarInsnNode(Opcodes.ASTORE, 0))
                })
            }
        }
        assertTrue(invalid.cause?.message.orEmpty().contains("original receiver"), invalid.cause.toString())
    }

    @Test
    fun directFactoryReportsMissingClassMetadata() {
        val node = readTarget(JAVA_TARGET)
        val handler = TestMixins.method(InstanceMixin::class.java, "observe(Ljava/lang/String;)V")
        val injector = AsmInjectorFactory.createInjector(
            InjectionPoint.HEAD, handler, TestMixins.info(InstanceMixin::class.java, listOf(JAVA_TARGET)),
            TestMixins.hierarchy(javaClass),
        )
        val failure = assertThrows(IllegalStateException::class.java) { injector.inject(node.methods.single { it.name == "run" }) }
        assertTrue(failure.message.orEmpty().contains("target class metadata"), failure.message)
    }

    private fun readTarget(name: String): ClassNode = ClassNode().also { node ->
        javaClass.getResourceAsStream("/$name.class")!!.use { ClassReader(it).accept(node, ClassReader.SKIP_DEBUG) }
    }

    private fun transform(name: String, mixin: Class<*>, change: (ClassNode) -> Unit = {}): Class<*> {
        val node = readTarget(name).also(change)
        val source = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS).also(node::accept).toByteArray()
        TestMixins.register(mixin)
        val bytes = AsmProcessor().transform(name, source, TestMixins.source(javaClass))
        return TestBytecode.verifyAndLoad(bytes, javaClass.classLoader)
    }

    companion object {
        private const val JAVA_TARGET = "kim/der/relaycn/asm/fixture/FieldValueFixtures\$Target"
        private const val KOTLIN_TARGET = "kim/der/relaycn/asm/FieldValueBindingTest\$KotlinTarget"
        private const val RUN = "run(I)Ljava/lang/String;"
        private const val CALL = "java/lang/Long.toString(J)Ljava/lang/String;"
    }

    object Events {
        val values = mutableListOf<String>()
        var failure: Throwable? = null
        var cancelTail = false
    }

    class KotlinTarget {
        private var state: String? = "initial"
        private val count: Long = 41
        private val tags = arrayOf("tag")
        fun run(input: Int): String { state = "updated"; return java.lang.Long.toString(count + input) }
        fun fail(failure: Throwable) { state = "failed"; throw failure }
        fun clear() { state = null }
        companion object {
            private const val ratio = 2.5
            @JvmStatic fun staticRun(): Double = ratio
        }
    }

    @AsmMixin(targets = [JAVA_TARGET, KOTLIN_TARGET])
    object ObserveMixin {
        @JvmStatic @AsmInject(method = RUN, require = 1)
        fun head(@FieldValue("state") state: CharSequence?, @FieldValue("count") count: Long,
                 @FieldValue("ratio") ratio: Double, @FieldValue("tags") tags: Array<out CharSequence>, input: Int) {
            Events.values.add("head:$state:$count:$ratio:${tags.single()}:$input")
        }
        @JvmStatic @AsmInject(method = RUN, target = InjectionPoint.INVOKE, at = At(target = CALL), require = 1)
        fun before(@FieldValue("state") state: String?, called: Long, input: Int) { Events.values.add("before:$state:$called:$input") }
        @JvmStatic @AsmInject(method = RUN, target = InjectionPoint.INVOKE_ASSIGN, at = At(target = CALL), require = 1)
        fun after(@FieldValue("state") state: String?, called: Long, input: Int) { Events.values.add("after:$state:$called:$input") }
        @JvmStatic @AsmInject(method = RUN, target = InjectionPoint.RETURN, require = 1)
        fun returned(@FieldValue("state") state: String?) { Events.values.add("return:$state") }
        @JvmStatic @AsmInject(method = "staticRun()D", require = 1)
        fun staticRun(@FieldValue("ratio") ratio: Double) { Events.values.add("static:$ratio") }
        @JvmStatic @AsmInject(method = "fail(Ljava/lang/Throwable;)V", target = InjectionPoint.EXCEPTION_EXIT, require = 1)
        fun fail(@Thrown failure: Throwable, @FieldValue("state") state: String?) {
            Events.values.add("failure:$state"); Events.failure = failure
        }
        @JvmStatic @AsmInject(method = "clear()V", target = InjectionPoint.RETURN, require = 1)
        fun cleared(@FieldValue("state") state: String?) { Events.values.add("clear:$state") }
    }

    @AsmMixin(targets = [JAVA_TARGET, KOTLIN_TARGET])
    object InstanceMixin {
        @AsmInject(method = RUN, require = 1)
        fun observe(@FieldValue("state") state: String?) { Events.values.add(state.orEmpty()) }
    }
    @AsmMixin(KOTLIN_TARGET)
    class LegacyMixin {
        @JvmField @Shadow var state: String? = null
        @AsmInject(method = RUN, inline = true, require = 1)
        fun observe() { Events.values.add(state.orEmpty()) }
    }
    @AsmMixin(JAVA_TARGET)
    object InferredMixin {
        @JvmStatic @AsmInject(require = 1)
        fun overloaded(@FieldValue("state") state: String?) { Events.values.add(state.orEmpty()) }
    }
    @AsmMixin(JAVA_TARGET)
    object BusinessCallbackMixin {
        @JvmStatic @AsmInject(method = RUN, require = 1)
        fun observe(@FieldValue("data") data: CallbackInfo) { Events.values.add(data.getReturnValue<String>()!!) }
    }
    @AsmMixin(JAVA_TARGET)
    class AddedFieldMixin {
        @JvmField @AddField("added") var placeholder: Long = 123
        @AsmInject(method = RUN, require = 1)
        fun observe(@FieldValue("added") value: Long) { Events.values.add(value.toString()) }
    }
    @AsmMixin(JAVA_TARGET)
    object StaticConstructorMixin {
        @JvmStatic @AsmInject(method = "<init>()V", require = 1)
        fun observe(@FieldValue("ratio") value: Double) { Events.values.add(value.toString()) }
    }
    @AsmMixin(JAVA_TARGET)
    object OtherReceiverMixin {
        @JvmStatic @AsmInject(method = "otherReceiver()Ljava/lang/String;", target = InjectionPoint.INVOKE,
            at = At(target = "java/lang/String.trim()Ljava/lang/String;"), require = 1)
        fun observe(@FieldValue("state") value: String?) { Events.values.add(value.orEmpty()) }
    }

    @AsmMixin(targets = [JAVA_TARGET, KOTLIN_TARGET])
    object FieldAndTailMixin {
        @JvmStatic @AsmInject(method = RUN, target = InjectionPoint.FIELD_ASSIGN,
            at = At(target = "state:Ljava/lang/String;"), require = 1, allow = 1)
        fun before(@FieldValue("state") state: String?): Long {
            Events.values.add("before:$state")
            return 123L
        }
        @JvmStatic @AsmInject(method = RUN, target = InjectionPoint.FIELD_ASSIGN,
            at = At(target = "state:Ljava/lang/String;", shift = Shift.AFTER), require = 1, allow = 1)
        fun after(@FieldValue("state") state: String?): Double {
            Events.values.add("after:$state")
            return 1.25
        }
        @JvmStatic @AsmInject(method = RUN, target = InjectionPoint.TAIL, cancellable = true, require = 1)
        fun tail(ci: CallbackInfo, @FieldValue("state") state: String?, @FieldValue("count") count: Long, input: Int) {
            Events.values.add("tail:$state:$count")
            if (Events.cancelTail) ci.setReturnValue("tail:${count + input}")
        }
    }
    @AsmMixin(JAVA_TARGET, priority = 2000)
    object EarlyBindingMixin {
        @JvmStatic @AsmInject(method = RUN, target = InjectionPoint.TAIL, require = 1)
        fun observe(@FieldValue("latent") latent: Int) { Events.values.add("latent:$latent") }
    }
    @AsmMixin(JAVA_TARGET, priority = 500)
    object LateBindingMixin {
        @JvmStatic @AsmInject(method = RUN, target = InjectionPoint.TAIL, require = 1)
        fun observe(@FieldValue("latent") latent: Int) { Events.values.add("latent:$latent") }
    }
    @AsmMixin(JAVA_TARGET)
    object DeleteLatentMixin { @JvmField @AsmDelete var latent: Int = 0 }
    @AsmMixin(JAVA_TARGET)
    object RemoveLatentMixin { @JvmStatic @RemoveField("latent") fun removeLatent() {} }
    @AsmMixin(JAVA_TARGET)
    object RemoveLatentFieldMixin { @JvmField @RemoveField var latent: Int = 0 }
    @AsmMixin(JAVA_TARGET)
    object BlankMixin {
        @JvmStatic @Group(name = "optional", min = 0) @AsmInject(method = RUN, target = InjectionPoint.THROW)
        fun observe(@FieldValue(" ") state: String?) {}
    }
    @AsmMixin(JAVA_TARGET)
    object MissingMixin {
        @JvmStatic @Group(name = "optional", min = 0) @AsmInject(method = RUN, target = InjectionPoint.THROW)
        fun observe(@FieldValue("missing") state: String?) {}
    }
    @AsmMixin(JAVA_TARGET)
    object ConflictMixin {
        @JvmStatic @Group(name = "optional", min = 0) @AsmInject(method = RUN, target = InjectionPoint.THROW)
        fun observe(@FieldValue("state") @Argument(0) state: String?) {}
    }
    @AsmMixin(JAVA_TARGET)
    object InlineMixin {
        @JvmStatic @AsmInject(method = RUN, inline = true)
        fun observe(@FieldValue("state") state: String?) {}
    }
    @AsmMixin(JAVA_TARGET)
    object SpecializedMixin {
        @JvmStatic @ModifyReturnValue(method = RUN)
        fun observe(@FieldValue("state") state: String): String = state
    }
    @AsmMixin(JAVA_TARGET)
    object ReplaceMixin {
        @JvmStatic @AsmInject(method = RUN, target = InjectionPoint.INVOKE, at = At(target = CALL, shift = Shift.REPLACE))
        fun observe(@FieldValue("state") state: String?): String? = state
    }
    @AsmMixin(JAVA_TARGET)
    object WrongTypeMixin {
        @JvmStatic @AsmInject(method = RUN)
        fun observe(@FieldValue("count") count: Int) {}
    }
    @AsmMixin(JAVA_TARGET)
    object StaticInstanceMixin {
        @JvmStatic @AsmInject(method = "staticRun()D")
        fun observe(@FieldValue("state") state: String?) {}
    }
    @AsmMixin(JAVA_TARGET)
    object ConstructorMixin {
        @JvmStatic @AsmInject(method = "<init>()V")
        fun observe(@FieldValue("state") state: String?) {}
    }
    @AsmMixin(JAVA_TARGET)
    object DeleteMixin {
        @JvmField @AsmDelete var state: String? = null
        @JvmStatic @AsmInject(method = RUN)
        fun observe(@FieldValue("state") state: String?) {}
    }
    @AsmMixin(JAVA_TARGET)
    object RemoveReturnMixin {
        @JvmStatic @RemoveField("state") fun removeState() {}
        @JvmStatic @AsmInject(method = RUN, target = InjectionPoint.RETURN, require = 1)
        fun observe(@FieldValue("state") state: String?) {}
    }
    @AsmMixin(JAVA_TARGET)
    object RemoveTailMixin {
        @JvmStatic @RemoveField fun removeState() {}
        @JvmStatic @AsmInject(method = RUN, target = InjectionPoint.TAIL, require = 1)
        fun observe(@FieldValue("state") state: String?) {}
    }
    @AsmMixin(JAVA_TARGET)
    object RemoveFieldMixin {
        @JvmField @RemoveField var state: String? = null
        @JvmStatic @AsmInject(method = RUN, target = InjectionPoint.RETURN, require = 1)
        fun observe(@FieldValue("state") state: String?) {}
    }
}
