/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.support.TestMixins

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.fixture.BindingFixtures
import kim.der.relaycn.asm.transformer.AsmProcessor
import kim.der.relaycn.asm.transformer.AsmTransformException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes

/** 通过无调试信息的真实 class 验证显式绑定，不依赖局部变量表或源码参数名。 */
class ExplicitBindingTest {
    @BeforeEach
    @AfterEach
    fun reset() {
        AsmRegistry.clear()
        ReceiverMixin.receiver = null
        Calls.values.clear()
        BindingFixtures.Mixin.arguments = null
        BindingFixtures.Mixin.receiver = null
        BindingFixtures.Mixin.callback = null
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun selectsAndRepeatsWideArgumentsWithoutConsumingThePrefix(isStatic: Boolean) {
        val target = transform(ArgumentsMixin::class.java, isStatic)
        assertEquals("payload|2.5|11|7|2.5", invoke(target, isStatic))
    }

    @Test
    fun bindsReceiverAtAnExplicitPositionWithoutGuessingTheFirstArgument() {
        val target = transform(ReceiverMixin::class.java, false)
        val receiver = target.getDeclaredConstructor().newInstance()
        assertEquals("payload", invoke(target, false, receiver))
        assertSame(receiver, ReceiverMixin.receiver)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun boxesAllArgumentsAndDoesNotWriteArrayChangesBack(isStatic: Boolean) {
        val target = transform(AllMixin::class.java, isStatic)
        assertEquals("payload", invoke(target, isStatic))
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun mixesExplicitTargetBindingsWithBeforeAndAfterCallArguments(isStatic: Boolean) {
        TestMixins.register(AfterCallMixin::class.java)
        val target = transform(BeforeCallMixin::class.java, isStatic)
        assertEquals("payload", invoke(target, isStatic))
        assertEquals(listOf("before|2.5|payload|11|11", "after|2.5|payload|11|11"), Calls.values)
    }

    @Test
    fun supportsJavaHandlersAllPrimitiveTypesNullArraysAndEmptyArguments() {
        val original = BindingFixtures.Target::class.java
        val name = original.name.replace('.', '/')
        TestMixins.register(BindingFixtures.Mixin::class.java)
        val bytes = original.getResourceAsStream("/" + name + ".class")!!.use {
            AsmProcessor().transform(name, it.readBytes(), TestMixins.source(javaClass))
        }
        val target = object : ClassLoader(javaClass.classLoader) {
            fun define(): Class<*> = defineClass(original.name, bytes, 0, bytes.size)
        }.define()
        val instance = target.getDeclaredConstructor().newInstance()
        val array = intArrayOf(1, 2)
        val matrix = arrayOf(arrayOf("nested"))
        val values = arrayOf(true, 2.toByte(), 'x', 3.toShort(), 4, 1.5F, 9L, 2.5, null, array, matrix)
        assertEquals(9L, target.methods.single { it.name == "all" }.invoke(instance, *values))
        assertEquals(9L, BindingFixtures.Mixin.selected)
        assertSame(instance, BindingFixtures.Mixin.receiver)
        assertArrayEquals(values, BindingFixtures.Mixin.arguments)
        assertSame(array, BindingFixtures.Mixin.arguments[9])
        assertSame(matrix, BindingFixtures.Mixin.arguments[10])
        target.getMethod("empty").invoke(null)
        assertEquals(0, BindingFixtures.Mixin.arguments.size)
        val callback = CallbackInfo()
        assertSame(callback, target.getMethod("echo", CallbackInfo::class.java).invoke(null, callback))
        assertSame(callback, BindingFixtures.Mixin.callback)
    }

    @Test
    fun rejectsStaticReceiverBinding() {
        assertFailure(ReceiverMixin::class.java, "@This", true)
    }

    @Test
    fun rejectsOutOfRangeArgument() {
        assertFailure(OutOfRangeMixin::class.java, "index=4")
    }

    @Test
    fun rejectsNegativeArgument() {
        assertFailure(NegativeMixin::class.java, "index=-1")
    }

    @Test
    fun rejectsWrongArgumentType() {
        assertFailure(WrongTypeMixin::class.java, "@Argument")
    }

    @Test
    fun rejectsConflictingBindings() {
        assertFailure(ConflictingMixin::class.java, "multiple")
    }

    @Test
    fun rejectsNarrowAllArgumentsArray() {
        assertFailure(NarrowArrayMixin::class.java, "Object[]")
    }

    @Test
    fun rejectsThrownOutsideExceptionExit() {
        assertFailure(ThrownMixin::class.java, "EXCEPTION_EXIT")
    }

    @Test
    fun rejectsBindingsOnInlineHandlers() {
        assertFailure(InlineMixin::class.java, "inline")
    }

    @Test
    fun rejectsBindingsOnSpecializedHandlers() {
        assertFailure(SpecializedMixin::class.java, "@AsmInject")
    }

    @Test
    fun rejectsArgumentsWhoseSlotsHaveBeenReusedForAnotherType() {
        for (mixin in listOf(CurrentArgumentMixin::class.java, CurrentArgumentsMixin::class.java)) {
            AsmRegistry.clear()
            val failure = assertThrows(AsmTransformException::class.java) {
                transform(mixin, true, "incompatible")
            }
            assertTrue(failure.cause?.message.orEmpty().contains("parameter slot"), failure.toString())
        }
    }

    @Test
    fun readsTheCurrentValueAfterCompatibleArgumentReassignment() {
        val target = transform(CurrentArgumentMixin::class.java, true, "compatible")
        assertEquals("payload", invoke(target, true))
        assertEquals(listOf("99"), Calls.values)
    }

    @Test
    fun rejectsAReceiverSlotThatNoLongerHoldsThis() {
        val failure = assertThrows(AsmTransformException::class.java) {
            transform(CurrentReceiverMixin::class.java, false, "receiver")
        }
        assertTrue(failure.cause?.message.orEmpty().contains("@This"), failure.toString())
    }

    @Test
    fun rejectsAnArrayParameterSlotReusedForAnUnrelatedReference() {
        val failure = assertThrows(AsmTransformException::class.java) {
            transform(CurrentArgumentsMixin::class.java, true, "array")
        }
        assertTrue(failure.cause?.message.orEmpty().contains("parameter slot"), failure.toString())
    }

    @Test
    fun validatesBindingsAtTheActualBeforeAndAfterStorePositions() {
        TestMixins.register(BeforeStoreMixin::class.java)
        val target = transform(AfterStoreMixin::class.java, true, "compatible")
        assertEquals("payload", invoke(target, true))
        assertEquals(listOf("11", "99"), Calls.values)
    }

    @Test
    fun permitsRestoringTheOriginalReceiverFromAnotherSlot() {
        val target = transform(CurrentReceiverMixin::class.java, false, "restoreReceiver")
        val receiver = target.getDeclaredConstructor().newInstance()
        assertEquals("payload", invoke(target, false, receiver))
        assertSame(receiver, ReceiverMixin.receiver)
    }

    @Test
    fun permitsCastingAndRestoringTheOriginalReceiver() {
        val target = transform(CurrentReceiverMixin::class.java, false, "castReceiver")
        val receiver = target.getDeclaredConstructor().newInstance()
        assertEquals("payload", invoke(target, false, receiver))
        assertSame(receiver, ReceiverMixin.receiver)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun rejectsInterfaceParameterSlotsReusedForUnrelatedReferences(array: Boolean) {
        val overwrite = if (array) "interfaceArray" else "interface"
        val selected = if (array) InterfaceArrayMixin::class.java else InterfaceArgumentMixin::class.java
        for (mixin in listOf(selected, InterfaceArgumentsMixin::class.java)) {
            AsmRegistry.clear()
            val failure = assertThrows(AsmTransformException::class.java) {
                transform(mixin, true, overwrite)
            }
            assertTrue(failure.cause?.message.orEmpty().contains("parameter slot"), failure.toString())
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["interfaceIdentity", "interfaceNull", "interfaceCompatible"])
    fun acceptsInterfaceArgumentsAndNullReassignments(overwrite: String) {
        val target = transform(InterfaceArgumentsMixin::class.java, true, overwrite)
        target.getMethod("interfaces", Runnable::class.java, Array<Runnable>::class.java)
            .invoke(null, Runnable { }, arrayOf(Runnable { }))
        assertEquals(listOf(if (overwrite == "interfaceNull") "null" else "interfaces"), Calls.values)
    }

    @ParameterizedTest
    @ValueSource(strings = ["interfaceMerged", "interfaceArrayMerged", "interfaceElementMerged"])
    fun acceptsDifferentInterfaceImplementationsAfterControlFlowMerges(overwrite: String) {
        val selected = if (overwrite == "interfaceArrayMerged") {
            InterfaceArrayMixin::class.java
        } else {
            InterfaceArgumentMixin::class.java
        }
        TestMixins.register(selected)
        val target = transform(InterfaceArgumentsMixin::class.java, true, overwrite)
        val method = target.getMethod("interfaces", Runnable::class.java, Array<Runnable>::class.java)
        method.invoke(null, Runnable { }, emptyArray<Runnable>())
        method.invoke(null, null, emptyArray<Runnable>())
        assertEquals(listOf("interfaces", "interfaces"), Calls.values)
    }

    @ParameterizedTest
    @ValueSource(strings = [
        "interfaceMixed", "interfaceArrayMixed", "interfaceElementMixed", "interfaceThreeWayMixed",
    ])
    fun rejectsIncompatibleReferencesOnAnyMergedBranch(overwrite: String) {
        val selected = if (overwrite == "interfaceArrayMixed") {
            InterfaceArrayMixin::class.java
        } else {
            InterfaceArgumentMixin::class.java
        }
        for (mixin in listOf(selected, InterfaceArgumentsMixin::class.java)) {
            AsmRegistry.clear()
            val failure = assertThrows(AsmTransformException::class.java) {
                transform(mixin, true, overwrite)
            }
            assertTrue(failure.cause?.message.orEmpty().contains("parameter slot"), failure.toString())
        }
    }

    @Test
    fun rejectsInvalidBindingsEvenWhenNoInstructionMatches() {
        val invalid = listOf(
            NoMatchThrownMixin::class.java to "EXCEPTION_EXIT",
            NoMatchNegativeMixin::class.java to "index=-1",
            NoMatchArrayMixin::class.java to "Object[]",
            NoMatchConflictingMixin::class.java to "multiple",
        )
        for ((mixin, message) in invalid) {
            AsmRegistry.clear()
            assertFailure(mixin, message)
        }
    }

    @Test
    fun rejectsAReceiverMergedWithAnotherArgumentOnOneBranch() {
        val failure = assertThrows(AsmTransformException::class.java) {
            transform(MergedReceiverMixin::class.java, false)
        }
        assertTrue(failure.cause?.message.orEmpty().contains("@This"), failure.toString())
    }

    private fun assertFailure(mixin: Class<*>, message: String, isStatic: Boolean = false) {
        val failure = assertThrows(AsmTransformException::class.java) { transform(mixin, isStatic) }
        assertTrue(failure.cause?.message.orEmpty().contains(message), failure.toString() + failure.cause)
    }

    private fun transform(mixin: Class<*>, isStatic: Boolean, overwrite: String? = null): Class<*> {
        TestMixins.register(mixin)
        val bytes = AsmProcessor().transform(TARGET, targetBytes(isStatic, overwrite), TestMixins.source(javaClass))
        return object : ClassLoader(javaClass.classLoader) {
            fun define(): Class<*> = defineClass(TARGET, bytes, 0, bytes.size)
        }.define()
    }

    private fun invoke(
        target: Class<*>,
        isStatic: Boolean,
        receiver: Any? = if (isStatic) null else target.getDeclaredConstructor().newInstance(),
    ): Any? = target.getMethod(
        "run", Long::class.javaPrimitiveType, Int::class.javaPrimitiveType,
        Double::class.javaPrimitiveType, Array<String>::class.java,
    ).invoke(receiver, 11L, 7, 2.5, arrayOf("payload"))

    private fun targetBytes(isStatic: Boolean, overwrite: String?): ByteArray {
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
        val access = Opcodes.ACC_PUBLIC or if (isStatic) Opcodes.ACC_STATIC else 0
        writer.visitMethod(access, "run", DESCRIPTOR, null, null).apply {
            visitCode()
            when (overwrite) {
                "incompatible" -> {
                    visitInsn(Opcodes.ACONST_NULL)
                    visitVarInsn(Opcodes.ASTORE, if (isStatic) 0 else 1)
                }
                "compatible" -> {
                    visitLdcInsn(99L)
                    visitVarInsn(Opcodes.LSTORE, if (isStatic) 0 else 1)
                }
                "receiver" -> {
                    visitInsn(Opcodes.ACONST_NULL)
                    visitVarInsn(Opcodes.ASTORE, 0)
                }
                "restoreReceiver" -> {
                    visitVarInsn(Opcodes.ALOAD, 0)
                    visitVarInsn(Opcodes.ASTORE, 7)
                    visitInsn(Opcodes.ACONST_NULL)
                    visitVarInsn(Opcodes.ASTORE, 0)
                    visitVarInsn(Opcodes.ALOAD, 7)
                    visitVarInsn(Opcodes.ASTORE, 0)
                }
                "castReceiver" -> {
                    visitVarInsn(Opcodes.ALOAD, 0)
                    visitTypeInsn(Opcodes.CHECKCAST, TARGET)
                    visitVarInsn(Opcodes.ASTORE, 0)
                }
            }
            visitVarInsn(Opcodes.ALOAD, if (isStatic) 5 else 6)
            visitInsn(Opcodes.ICONST_0)
            visitInsn(Opcodes.AALOAD)
            visitMethodInsn(
                Opcodes.INVOKESTATIC, "java/lang/String", "valueOf", "(Ljava/lang/Object;)Ljava/lang/String;", false,
            )
            if (overwrite == "array") {
                visitLdcInsn("reused")
                visitVarInsn(Opcodes.ASTORE, if (isStatic) 5 else 6)
            }
            visitInsn(Opcodes.ARETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        writer.visitMethod(Opcodes.ACC_PUBLIC, "choose", "(L$TARGET;Z)V", null, null).apply {
            visitCode()
            val returnLabel = Label()
            visitVarInsn(Opcodes.ILOAD, 2)
            visitJumpInsn(Opcodes.IFNE, returnLabel)
            visitVarInsn(Opcodes.ALOAD, 1)
            visitVarInsn(Opcodes.ASTORE, 0)
            visitLabel(returnLabel)
            visitInsn(Opcodes.RETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "interfaces", INTERFACES, null, null).apply {
            visitCode()
            when (overwrite) {
                "interface" -> {
                    visitLdcInsn("unrelated")
                    visitVarInsn(Opcodes.ASTORE, 0)
                }
                "interfaceArray" -> {
                    visitInsn(Opcodes.ICONST_0)
                    visitTypeInsn(Opcodes.ANEWARRAY, "java/lang/String")
                    visitVarInsn(Opcodes.ASTORE, 1)
                }
                "interfaceNull" -> {
                    visitInsn(Opcodes.ACONST_NULL)
                    visitVarInsn(Opcodes.ASTORE, 0)
                    visitInsn(Opcodes.ACONST_NULL)
                    visitVarInsn(Opcodes.ASTORE, 1)
                }
                "interfaceCompatible" -> {
                    visitTypeInsn(Opcodes.NEW, "java/lang/Thread")
                    visitInsn(Opcodes.DUP)
                    visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Thread", "<init>", "()V", false)
                    visitVarInsn(Opcodes.ASTORE, 0)
                    visitInsn(Opcodes.ICONST_0)
                    visitTypeInsn(Opcodes.ANEWARRAY, "java/lang/Thread")
                    visitVarInsn(Opcodes.ASTORE, 1)
                }
                "interfaceMerged", "interfaceArrayMerged", "interfaceElementMerged",
                "interfaceMixed", "interfaceArrayMixed", "interfaceElementMixed", "interfaceThreeWayMixed" -> {
                    val other = Label()
                    val merge = Label()
                    val third = Label()
                    val element = overwrite.contains("Element")
                    val array = element || overwrite.contains("Array")
                    fun writeValue(type: String) {
                        if (array) {
                            visitInsn(Opcodes.ICONST_1)
                            visitTypeInsn(Opcodes.ANEWARRAY, type)
                            visitInsn(Opcodes.DUP)
                            visitInsn(Opcodes.ICONST_0)
                        }
                        visitTypeInsn(Opcodes.NEW, type)
                        visitInsn(Opcodes.DUP)
                        visitMethodInsn(Opcodes.INVOKESPECIAL, type, "<init>", "()V", false)
                        if (array) {
                            visitInsn(Opcodes.AASTORE)
                        }
                    }
                    if (overwrite == "interfaceThreeWayMixed") {
                        val first = Label()
                        visitVarInsn(Opcodes.ALOAD, 1)
                        visitInsn(Opcodes.ARRAYLENGTH)
                        // Analyzer 后进先出：先合流两个合法实现，再传播基类型不变的非法第三分支。
                        visitTableSwitchInsn(0, 2, third, third, other, first)
                        visitLabel(first)
                    } else {
                        visitVarInsn(Opcodes.ALOAD, 0)
                        visitJumpInsn(Opcodes.IFNULL, other)
                    }
                    writeValue("java/lang/Thread")
                    visitJumpInsn(Opcodes.GOTO, merge)
                    visitLabel(other)
                    val implementation = if (overwrite.endsWith("Mixed") && overwrite != "interfaceThreeWayMixed") {
                        "java/lang/String"
                    } else {
                        OtherTask::class.java.name.replace('.', '/')
                    }
                    writeValue(implementation)
                    if (overwrite == "interfaceThreeWayMixed") {
                        visitJumpInsn(Opcodes.GOTO, merge)
                        visitLabel(third)
                        writeValue("java/lang/String")
                    }
                    visitLabel(merge)
                    if (element) {
                        visitInsn(Opcodes.ICONST_0)
                        visitInsn(Opcodes.AALOAD)
                    }
                    visitVarInsn(Opcodes.ASTORE, if (array && !element) 1 else 0)
                }
            }
            visitInsn(Opcodes.RETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        writer.visitEnd()
        return writer.toByteArray()
    }

    companion object {
        private const val TARGET = "ExplicitBindingTarget"
        private const val DESCRIPTOR = "(JID[Ljava/lang/String;)Ljava/lang/String;"
        private const val INTERFACES = "(Ljava/lang/Runnable;[Ljava/lang/Runnable;)V"
    }

    @AsmMixin(TARGET)
    object ArgumentsMixin {
        @JvmStatic
        @AsmInject(method = "run$DESCRIPTOR", cancellable = true)
        fun observe(
            callback: CallbackInfo,
            @Argument(3) text: Any,
            @Argument(2) ratio: Double,
            number: Long,
            count: Int,
            @Argument(2) repeated: Double,
        ) {
            callback.setReturnValue("${(text as Array<*>)[0]}|$ratio|$number|$count|$repeated")
        }
    }

    @AsmMixin(TARGET)
    object ReceiverMixin {
        var receiver: Any? = null

        @JvmStatic
        @AsmInject(method = "run$DESCRIPTOR")
        fun observe(@Argument(3) text: Any, @This target: Any) {
            assertEquals("payload", (text as Array<*>)[0])
            receiver = target
        }
    }

    @AsmMixin(TARGET)
    object AllMixin {
        @JvmStatic
        @AsmInject(method = "run$DESCRIPTOR")
        fun observe(@AllArguments arguments: Array<Any?>) {
            assertEquals(4, arguments.size)
            assertEquals(11L, arguments[0])
            assertEquals(7, arguments[1])
            assertEquals(2.5, arguments[2])
            assertArrayEquals(arrayOf("payload"), arguments[3] as Array<*>)
            arguments[3] = arrayOf("changed")
        }
    }

    object Calls {
        val values = mutableListOf<String>()
    }

    class OtherTask : Runnable {
        override fun run() { }
    }

    @AsmMixin(TARGET)
    object CurrentArgumentMixin {
        @JvmStatic
        @AsmInject(method = "run$DESCRIPTOR", target = InjectionPoint.RETURN)
        fun observe(@Argument(0) number: Long) { Calls.values.add(number.toString()) }
    }

    @AsmMixin(TARGET)
    object CurrentArgumentsMixin {
        @JvmStatic
        @AsmInject(method = "run$DESCRIPTOR", target = InjectionPoint.RETURN)
        fun observe(@AllArguments values: Array<Any?>) { Calls.values.add(values[0].toString()) }
    }

    @AsmMixin(TARGET)
    object CurrentReceiverMixin {
        @JvmStatic
        @AsmInject(method = "run$DESCRIPTOR", target = InjectionPoint.RETURN)
        fun observe(@This receiver: Any) { ReceiverMixin.receiver = receiver }
    }

    @AsmMixin(TARGET, priority = 0)
    object InterfaceArgumentMixin {
        @JvmStatic
        @AsmInject(method = "interfaces$INTERFACES", target = InjectionPoint.RETURN)
        fun observe(@Argument(0) task: Runnable?) { task?.run() }
    }

    @AsmMixin(TARGET, priority = 0)
    object InterfaceArrayMixin {
        @JvmStatic
        @AsmInject(method = "interfaces$INTERFACES", target = InjectionPoint.RETURN)
        fun observe(@Argument(1) tasks: Array<Runnable>?) { tasks?.forEach(Runnable::run) }
    }

    @AsmMixin(TARGET, priority = 0)
    object InterfaceArgumentsMixin {
        @JvmStatic
        @AsmInject(method = "interfaces$INTERFACES", target = InjectionPoint.RETURN)
        fun observe(@AllArguments values: Array<Any?>) {
            (values[0] as Runnable?)?.run()
            (values[1] as Array<*>?)?.forEach { (it as Runnable).run() }
            Calls.values.add(if (values.all { it == null }) "null" else "interfaces")
        }
    }

    @AsmMixin(TARGET)
    object MergedReceiverMixin {
        @JvmStatic
        @AsmInject(method = "choose(L$TARGET;Z)V", target = InjectionPoint.RETURN)
        fun observe(@This receiver: Any) { ReceiverMixin.receiver = receiver }
    }

    @AsmMixin(TARGET, priority = 0)
    object BeforeStoreMixin {
        @JvmStatic
        @AsmInject(method = "run$DESCRIPTOR", target = InjectionPoint.STORE, at = At(args = ["index=0"]))
        fun observe(@Argument(0) number: Long) { Calls.values.add(number.toString()) }
    }

    @AsmMixin(TARGET, priority = 0)
    object AfterStoreMixin {
        @JvmStatic
        @AsmInject(
            method = "run$DESCRIPTOR", target = InjectionPoint.STORE,
            at = At(args = ["index=0"], shift = Shift.AFTER),
        )
        fun observe(@Argument(0) number: Long) { Calls.values.add(number.toString()) }
    }

    @AsmMixin(TARGET, priority = 0)
    object BeforeCallMixin {
        @JvmStatic
        @AsmInject(
            method = "run$DESCRIPTOR", target = InjectionPoint.INVOKE,
            at = At(target = "java/lang/String.valueOf(Ljava/lang/Object;)Ljava/lang/String;"),
        )
        fun observe(@Argument(2) ratio: Double, call: Any, @AllArguments args: Array<Any?>, number: Long) {
            Calls.values.add("before|$ratio|$call|${args[0]}|$number")
        }
    }

    @AsmMixin(TARGET, priority = 0)
    object AfterCallMixin {
        @JvmStatic
        @AsmInject(
            method = "run$DESCRIPTOR", target = InjectionPoint.INVOKE_ASSIGN,
            at = At(target = "java/lang/String.valueOf(Ljava/lang/Object;)Ljava/lang/String;"),
        )
        fun observe(@Argument(2) ratio: Double, call: Any, @AllArguments args: Array<Any?>, number: Long) {
            Calls.values.add("after|$ratio|$call|${args[0]}|$number")
        }
    }

    @AsmMixin(TARGET)
    object OutOfRangeMixin {
        @JvmStatic @AsmInject(method = "run$DESCRIPTOR")
        fun observe(@Argument(4) value: Any) = value
    }

    @AsmMixin(TARGET)
    object NegativeMixin {
        @JvmStatic @AsmInject(method = "run$DESCRIPTOR")
        fun observe(@Argument(-1) value: Long) = value
    }

    @AsmMixin(TARGET)
    object WrongTypeMixin {
        @JvmStatic @AsmInject(method = "run$DESCRIPTOR")
        fun observe(@Argument(0) value: Int) = value
    }

    @AsmMixin(TARGET)
    object ConflictingMixin {
        @JvmStatic @AsmInject(method = "run$DESCRIPTOR")
        fun observe(@Argument(0) @Local(index = 1) value: Long) = value
    }

    @AsmMixin(TARGET)
    object NarrowArrayMixin {
        @JvmStatic @AsmInject(method = "run$DESCRIPTOR")
        fun observe(@AllArguments value: Array<String>) = value
    }

    @AsmMixin(TARGET)
    object ThrownMixin {
        @JvmStatic @AsmInject(method = "run$DESCRIPTOR")
        fun observe(@Thrown value: Throwable) = value
    }

    @AsmMixin(TARGET)
    object NoMatchThrownMixin {
        @JvmStatic
        @Group(name = "optional", min = 0)
        @AsmInject(method = "run$DESCRIPTOR", target = InjectionPoint.THROW)
        fun observe(@Thrown value: Throwable) = value
    }

    @AsmMixin(TARGET)
    object NoMatchNegativeMixin {
        @JvmStatic
        @Group(name = "optional", min = 0)
        @AsmInject(method = "run$DESCRIPTOR", target = InjectionPoint.THROW)
        fun observe(@Argument(-1) value: Long) = value
    }

    @AsmMixin(TARGET)
    object NoMatchArrayMixin {
        @JvmStatic
        @Group(name = "optional", min = 0)
        @AsmInject(method = "run$DESCRIPTOR", target = InjectionPoint.THROW)
        fun observe(@AllArguments value: Array<String>) = value
    }

    @AsmMixin(TARGET)
    object NoMatchConflictingMixin {
        @JvmStatic
        @Group(name = "optional", min = 0)
        @AsmInject(method = "run$DESCRIPTOR", target = InjectionPoint.THROW)
        fun observe(@Argument(0) @AllArguments value: Array<Any?>) = value
    }

    @AsmMixin(TARGET)
    object InlineMixin {
        @JvmStatic @AsmInject(method = "run$DESCRIPTOR", inline = true)
        fun observe(@Argument(0) value: Long) = value
    }

    @AsmMixin(TARGET)
    object SpecializedMixin {
        @JvmStatic @ModifyReturnValue(method = "run$DESCRIPTOR")
        fun observe(@Argument(0) value: String) = value
    }
}
