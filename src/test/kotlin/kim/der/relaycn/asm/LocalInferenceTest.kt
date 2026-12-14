/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.support.TestMixins

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.injector.util.InlineCodeGenerator
import kim.der.relaycn.asm.injector.util.ParameterMapper
import kim.der.relaycn.asm.injector.impl.ReturnInjector
import kim.der.relaycn.asm.injector.util.ParameterBindingException
import kim.der.relaycn.asm.data.AsmInfo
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
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.*

/** 编译产物验证 Java/Kotlin 捕获；合成 LVT 验证编译器可能重排的记录和作用域边界。 */
class LocalInferenceTest {
    @BeforeEach
    @AfterEach
    fun reset() {
        AsmRegistry.clear()
        Events.values.clear()
    }

    @ParameterizedTest
    @ValueSource(strings = [JAVA_TARGET, KOTLIN_TARGET])
    fun capturesUniqueWideTypeWithoutConsumingTheParameterPrefix(name: String) {
        val target = transform(name, UniqueMixin::class.java)
        assertEquals("47", TestReflection.invoke(TestReflection.newInstance(target), "unique(I)Ljava/lang/String;", 7))
        assertEquals(listOf<Any>(47L, 7), Events.values)
    }

    @ParameterizedTest
    @ValueSource(strings = [JAVA_TARGET, KOTLIN_TARGET])
    fun laterCaptureSeesTheTargetsWideLocalAfterInlineTail(name: String) {
        TestMixins.register(UniqueMixin::class.java)
        val target = transform(name, InlineTailMixin::class.java)
        assertEquals("47", TestReflection.invoke(TestReflection.newInstance(target), "unique(I)Ljava/lang/String;", 7))
        assertEquals(listOf<Any>(8L, 47L, 7), Events.values)
    }

    @Test
    fun inlineWideTemporaryRequiresTwoAvailableSlots() {
        val info = TestMixins.info(InlineTailMixin::class.java, listOf(JAVA_TARGET))
        val handler = info.asmClass.methods.single { it.name == "record" }
        val target = MethodNode(Opcodes.ACC_PUBLIC, "unique", "(I)Ljava/lang/String;", null, null)
        fun generate() = InlineCodeGenerator.inlineMethodCode(target, handler, info, JAVA_TARGET)

        // max_locals 是 u2，最后两个合法的索引为 65533 和 65534。
        target.maxLocals = 65533
        val store = generate().instructions.filterIsInstance<VarInsnNode>().single { it.opcode == Opcodes.LSTORE }
        assertEquals(65533, store.`var`)
        target.maxLocals++
        val failure = assertThrows(ParameterBindingException::class.java) { generate() }
        assertTrue(failure.message.orEmpty().contains("unique(I)Ljava/lang/String;"))
    }

    @Test
    fun missingInlineArgumentCannotReadAnUnrelatedTargetLocal() {
        val info = TestMixins.info(InlineTailMixin::class.java, listOf(JAVA_TARGET))
        val handler = info.asmClass.methods.single { it.name == "record" }
        val target = MethodNode(Opcodes.ACC_STATIC, "noArgs", "()V", null, null).apply {
            visitInsn(Opcodes.ICONST_1)
            visitVarInsn(Opcodes.ISTORE, 0)
            visitInsn(Opcodes.RETURN)
        }
        val failure = assertThrows(ParameterBindingException::class.java) {
            InlineCodeGenerator.inlineMethodCode(target, handler, info, JAVA_TARGET)
        }
        assertTrue(failure.message.orEmpty().contains("noArgs()V"))
    }

    @ParameterizedTest
    @ValueSource(strings = [JAVA_TARGET, KOTLIN_TARGET])
    fun countsArgumentsAndLocalsInSlotOrder(name: String) {
        val target = transform(name, OrdinalMixin::class.java)
        assertEquals("x-firstx-second", TestReflection.invoke(
            TestReflection.newInstance(target), "pair(Ljava/lang/String;)Ljava/lang/String;", "x"))
        assertEquals(listOf("x", "x-second", "x", "x-first"), Events.values)
    }

    @ParameterizedTest
    @ValueSource(strings = [JAVA_TARGET, KOTLIN_TARGET])
    fun preservesAssignableReferenceCaptureWithExplicitNameAndIndex(name: String) {
        val target = transform(name, ExplicitMixin::class.java)
        TestReflection.invoke(TestReflection.newInstance(target), "pair(Ljava/lang/String;)Ljava/lang/String;", "x")
        assertEquals(listOf("x-second"), Events.values)
    }

    @ParameterizedTest
    @ValueSource(strings = [JAVA_TARGET, KOTLIN_TARGET])
    fun treatsAnnotatedCallbackInfoAsBusinessData(name: String) {
        val target = transform(name, CallbackLocalMixin::class.java)
        val input = CallbackInfo()
        assertSame(input, TestReflection.invoke(TestReflection.newInstance(target), CALLBACK, input))
        assertSame(input, Events.values.single())
    }

    @Test
    fun rejectsAmbiguityOutOfRangeAndAssignableButNotExactTypes() {
        for ((mixin, message) in listOf(
            AmbiguousMixin::class.java to "multiple visible",
            OutOfRangeMixin::class.java to "ordinal=3",
            ObjectMixin::class.java to "cannot find visible",
        )) {
            AsmRegistry.clear()
            val failure = assertThrows(AsmTransformException::class.java) { transform(JAVA_TARGET, mixin) }
            assertTrue(failure.cause?.message.orEmpty().contains(message), failure.cause.toString())
        }
    }

    @Test
    fun requiresLocalVariableTableEvenForTypeInference() {
        val failure = assertThrows(AsmTransformException::class.java) {
            transform(JAVA_TARGET, UniqueMixin::class.java, stripDebug = true)
        }
        assertTrue(failure.cause?.message.orEmpty().contains("cannot find visible"), failure.cause.toString())
    }

    @Test
    fun infersOnlyTheOverloadWithTheMatchingLocalType() {
        val target = transform(JAVA_TARGET, InferredMixin::class.java)
        val instance = TestReflection.newInstance(target)
        TestReflection.invoke(instance, "overload(I)V", 7)
        TestReflection.invoke(instance, "overload(J)V", 42L)
        assertEquals(listOf(42L), Events.values)
    }

    @Test
    fun rejectsInvalidSelectorsEvenWhenNoInstructionMatches() {
        for (mixin in listOf(NegativeMixin::class.java, MixedNameMixin::class.java, MixedIndexMixin::class.java)) {
            AsmRegistry.clear()
            val failure = assertThrows(AsmTransformException::class.java) { transform(JAVA_TARGET, mixin) }
            assertTrue(failure.cause?.message.orEmpty().contains("ordinal"), failure.cause.toString())
        }
    }

    @Test
    fun ordersDistinctWideSlotsAndExcludesExpiredRecords() {
        val start = LabelNode()
        val anchor = LabelNode()
        val end = LabelNode()
        val method = MethodNode(Opcodes.ACC_PUBLIC, "run", "()V", null, null).apply {
            instructions.add(start)
            instructions.add(anchor)
            instructions.add(InsnNode(Opcodes.RETURN))
            instructions.add(end)
            localVariables.add(LocalVariableNode("last", "J", null, anchor, end, 7))
            localVariables.add(LocalVariableNode("expired", "J", null, start, anchor, 1))
            localVariables.add(LocalVariableNode("first", "J", null, anchor, end, 3))
            localVariables.add(LocalVariableNode("duplicate", "J", null, anchor, end, 3))
            localVariables.add(LocalVariableNode("middle", "J", null, start, end, 5))
        }
        val output = InsnList()
        ParameterMapper.loadParameters(output, method,
            TestMixins.method(SlotHandlers::class.java, "second(J)J"), TestMixins.hierarchy(javaClass),
            targetClassName = "Example", localCaptureContext = ParameterMapper.LocalCaptureContext(anchor, "Example"))
        val load = output.single() as VarInsnNode
        assertEquals(Opcodes.LLOAD, load.opcode)
        assertEquals(5, load.`var`)
    }

    @Test
    fun capturesReusedLocalSlotsAtEveryReturnBeforeInsertingCalls() {
        val owner = "local/ScopedReturns"
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, owner, null, "java/lang/Object", null)
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "run", "(I)I", null, null).apply {
            val firstStart = org.objectweb.asm.Label()
            val secondBranch = org.objectweb.asm.Label()
            val secondStart = org.objectweb.asm.Label()
            val end = org.objectweb.asm.Label()
            visitCode()
            visitVarInsn(Opcodes.ILOAD, 0)
            visitJumpInsn(Opcodes.IFEQ, secondBranch)
            visitIntInsn(Opcodes.BIPUSH, 11)
            visitVarInsn(Opcodes.ISTORE, 1)
            visitLabel(firstStart)
            visitVarInsn(Opcodes.ILOAD, 1)
            visitInsn(Opcodes.IRETURN)
            visitLabel(secondBranch)
            visitIntInsn(Opcodes.BIPUSH, 22)
            visitVarInsn(Opcodes.ISTORE, 1)
            visitLabel(secondStart)
            visitVarInsn(Opcodes.ILOAD, 1)
            visitInsn(Opcodes.IRETURN)
            visitLabel(end)
            // 相同槽位与名称在不同出口拥有互不重叠的作用域。
            visitLocalVariable("captured", "I", null, firstStart, secondBranch, 1)
            visitLocalVariable("captured", "I", null, secondStart, end, 1)
            visitMaxs(0, 0)
            visitEnd()
        }
        writer.visitEnd()
        TestMixins.register(ScopedReturnsMixin::class.java)
        val bytes = AsmProcessor().transform(owner, writer.toByteArray(), TestMixins.source(javaClass))
        val target = object : ClassLoader(javaClass.classLoader) {
            fun define(): Class<*> = defineClass(owner.replace('/', '.'), bytes, 0, bytes.size)
        }.define()
        assertEquals(11, target.getMethod("run", Int::class.javaPrimitiveType).invoke(null, 1))
        assertEquals(22, target.getMethod("run", Int::class.javaPrimitiveType).invoke(null, 0))
        assertEquals(listOf(11, 22), Events.values)
    }

    @Test
    fun directReturnInjectionPreservesEarlierChangesWhenALaterLocalIsMissing() {
        val start = LabelNode()
        val second = LabelNode()
        val firstReturn = InsnNode(Opcodes.IRETURN)
        val lastReturn = InsnNode(Opcodes.IRETURN)
        val method = MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "run", "(I)I", null, null).apply {
            instructions.add(start)
            instructions.add(InsnNode(Opcodes.ICONST_1))
            instructions.add(firstReturn)
            instructions.add(second)
            instructions.add(InsnNode(Opcodes.ICONST_2))
            instructions.add(lastReturn)
            localVariables.add(LocalVariableNode("captured", "I", null, start, second, 0))
            maxLocals = 1
        }
        val mixin = TestMixins.metadata(ScopedReturnsMixin::class.java)
        val injector = ReturnInjector(mixin.methods.single { it.name == "observe" },
            AsmInfo(mixin, listOf("local/ScopedReturns")), TestMixins.hierarchy(javaClass))
        assertThrows(ParameterBindingException::class.java) { injector.injectCount(method) }
        val calls = method.instructions.filterIsInstance<MethodInsnNode>().filter { it.name == "observe" }
        assertEquals(1, calls.size)
        assertTrue(method.instructions.indexOf(calls.single()) < method.instructions.indexOf(firstReturn))
        assertEquals(Opcodes.ICONST_2, lastReturn.previous.opcode)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun excludesReceiverButKeepsAnArgumentWithTheSameType(isStatic: Boolean) {
        val start = LabelNode()
        val anchor = InsnNode(Opcodes.RETURN)
        val end = LabelNode()
        val slot = if (isStatic) 0 else 1
        val access = Opcodes.ACC_PUBLIC or if (isStatic) Opcodes.ACC_STATIC else 0
        val method = MethodNode(access, "run", "(Ljava/lang/Object;)V", null, null).apply {
            instructions.add(start)
            instructions.add(anchor)
            instructions.add(end)
            if (!isStatic) localVariables.add(LocalVariableNode("this", "Ljava/lang/Object;", null, start, end, 0))
            localVariables.add(LocalVariableNode("argument", "Ljava/lang/Object;", null, start, end, slot))
        }
        val output = InsnList()
        ParameterMapper.loadParameters(output, method,
            TestMixins.method(SlotHandlers::class.java, "objectValue(Ljava/lang/Object;)Ljava/lang/Object;"), TestMixins.hierarchy(javaClass),
            targetClassName = "java/lang/Object", localCaptureContext = ParameterMapper.LocalCaptureContext(anchor, "java/lang/Object"))
        assertEquals(slot, (output.single() as VarInsnNode).`var`)
    }

    private fun transform(name: String, mixin: Class<*>, stripDebug: Boolean = false): Class<*> {
        var source = javaClass.getResourceAsStream("/$name.class")!!.use { it.readBytes() }
        if (stripDebug) {
            val writer = ClassWriter(0)
            ClassReader(source).accept(writer, ClassReader.SKIP_DEBUG)
            source = writer.toByteArray()
        }
        TestMixins.register(mixin)
        val bytes = AsmProcessor().transform(name, source, TestMixins.source(javaClass))
        return object : ClassLoader(javaClass.classLoader) {
            fun define(): Class<*> = defineClass(name.replace('/', '.'), bytes, 0, bytes.size)
        }.define()
    }

    companion object {
        const val JAVA_TARGET = "kim/der/relaycn/asm/fixture/ConvenienceFixtures\$Target"
        const val KOTLIN_TARGET = "kim/der/relaycn/asm/KotlinConvenienceTarget"
        private const val CALLBACK = "callback(Lkim/der/relaycn/asm/api/annotation/CallbackInfo;)" +
            "Lkim/der/relaycn/asm/api/annotation/CallbackInfo;"
    }

    object Events { val values = mutableListOf<Any>() }

    @AsmMixin(targets = [JAVA_TARGET, KOTLIN_TARGET], priority = 0)
    object UniqueMixin {
        @JvmStatic @AsmInject(method = "unique(I)Ljava/lang/String;", target = InjectionPoint.RETURN, require = 1)
        fun observe(@Local number: Long, input: Int) { Events.values.addAll(listOf(number, input)) }
    }

    @AsmMixin(targets = [JAVA_TARGET, KOTLIN_TARGET], priority = 1)
    object InlineTailMixin {
        @JvmStatic @AsmInject(method = "unique(I)Ljava/lang/String;", target = InjectionPoint.TAIL, inline = true)
        fun record(input: Int) {
            val temporary = input + 1L
            Events.values.add(temporary)
        }
    }

    @AsmMixin(targets = [JAVA_TARGET, KOTLIN_TARGET])
    object OrdinalMixin {
        @JvmStatic @AsmInject(method = "pair(Ljava/lang/String;)Ljava/lang/String;", target = InjectionPoint.RETURN, require = 1)
        fun observe(@Local(ordinal = 0) argument: String, @Local(ordinal = 2) second: String,
                    input: String, @Local(ordinal = 1) first: String) {
            Events.values.addAll(listOf(argument, second, input, first))
        }
    }

    @AsmMixin(targets = [JAVA_TARGET, KOTLIN_TARGET])
    object ExplicitMixin {
        @JvmStatic @AsmInject(method = "pair(Ljava/lang/String;)Ljava/lang/String;", target = InjectionPoint.RETURN, require = 1)
        fun observe(@Local(name = "second", index = 3) value: Any) { Events.values.add(value) }
    }

    @AsmMixin(targets = [JAVA_TARGET, KOTLIN_TARGET])
    object CallbackLocalMixin {
        @JvmStatic @AsmInject(method = CALLBACK, target = InjectionPoint.RETURN, require = 1)
        fun observe(@Local value: CallbackInfo) { Events.values.add(value) }
    }

    @AsmMixin(JAVA_TARGET)
    object AmbiguousMixin {
        @JvmStatic @AsmInject(method = "pair(Ljava/lang/String;)Ljava/lang/String;", target = InjectionPoint.RETURN)
        fun observe(@Local value: String) { Events.values.add(value) }
    }

    @AsmMixin(JAVA_TARGET)
    object OutOfRangeMixin {
        @JvmStatic @AsmInject(method = "pair(Ljava/lang/String;)Ljava/lang/String;", target = InjectionPoint.RETURN)
        fun observe(@Local(ordinal = 3) value: String) { Events.values.add(value) }
    }

    @AsmMixin(JAVA_TARGET)
    object ObjectMixin {
        @JvmStatic @AsmInject(method = "pair(Ljava/lang/String;)Ljava/lang/String;", target = InjectionPoint.RETURN)
        fun observe(@Local value: Any) { Events.values.add(value) }
    }

    @AsmMixin(JAVA_TARGET)
    object InferredMixin {
        @JvmStatic @AsmInject(target = InjectionPoint.RETURN, require = 1)
        fun overload(@Local value: Long) { Events.values.add(value) }
    }

    @AsmMixin(JAVA_TARGET)
    object NegativeMixin {
        @JvmStatic @Group(name = "optional", min = 0)
        @AsmInject(method = "unique(I)Ljava/lang/String;", target = InjectionPoint.THROW)
        fun observe(@Local(ordinal = -2) value: Long) { Events.values.add(value) }
    }

    @AsmMixin(JAVA_TARGET)
    object MixedNameMixin {
        @JvmStatic @Group(name = "optional", min = 0)
        @AsmInject(method = "unique(I)Ljava/lang/String;", target = InjectionPoint.THROW)
        fun observe(@Local("number", ordinal = 0) value: Long) { Events.values.add(value) }
    }

    @AsmMixin(JAVA_TARGET)
    object MixedIndexMixin {
        @JvmStatic @Group(name = "optional", min = 0)
        @AsmInject(method = "unique(I)Ljava/lang/String;", target = InjectionPoint.THROW)
        fun observe(@Local(index = 2, ordinal = 0) value: Long) { Events.values.add(value) }
    }

    object SlotHandlers {
        @JvmStatic fun second(@Local(ordinal = 1) value: Long) = value
        @JvmStatic fun objectValue(@Local value: Any) = value
    }

    @AsmMixin("local/ScopedReturns")
    object ScopedReturnsMixin {
        @JvmStatic
        @AsmInject(method = "run(I)I", target = InjectionPoint.RETURN, require = 2)
        fun observe(@Local(name = "captured") value: Int) { Events.values.add(value) }
    }
}

/** 与 Java 夹具相同的行为，由真实 Kotlin 编译器生成 LVT 和调用指令。 */
class KotlinConvenienceTarget {
    fun unique(input: Int): String {
        val number = input + 40L
        return java.lang.Long.toString(number)
    }

    fun pair(input: String): String {
        val first = "$input-first"
        val second = "$input-second"
        return first + second
    }

    fun fail(failure: Throwable) { throw failure }
    fun overload(value: Int) { value.toString() }
    fun overload(value: Long) { value.toString() }
    fun callback(input: CallbackInfo): CallbackInfo = input
}
