/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.fixture.LocalExpressionTarget
import kim.der.relaycn.asm.support.TestBytecode
import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.transformer.AsmProcessor
import kim.der.relaycn.asm.transformer.AsmTransformException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode

/** 同一份 Mixin 分别改写带调试表的 class 和发行包中去掉调试信息的 class。 */
class LocalExpressionMixinTest {
    @ParameterizedTest
    @MethodSource("rewrites")
    fun rewritesOnlyTheStringInAReusedSlot(mixin: Class<*>, stripDebug: Boolean) {
        val size = transform(mixin, stripDebug).getMethod("size", Boolean::class.javaPrimitiveType)
        assertEquals(LocalExpressionTarget.size(true), size.invoke(null, true))
        assertEquals(LocalExpressionTarget.size(false) + 1, size.invoke(null, false))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun conditionalLoadReplacesOnlyTheCompatibleReference(stripDebug: Boolean) {
        val choose = transform(Filter::class.java, stripDebug).getMethod("choose", Boolean::class.javaPrimitiveType)
        assertEquals(LocalExpressionTarget.choose(true), choose.invoke(null, true))
        assertEquals("", choose.invoke(null, false))
    }

    @Test
    fun conditionalStoreCanKeepAnExistingValue() {
        val assign = transform(Keep::class.java, true)
            .getMethod("assign", String::class.java, Boolean::class.javaPrimitiveType)
        assertEquals("keep", assign.invoke(null, "keep", true))
        assertEquals("updated", assign.invoke(null, "old", true))
        assertEquals("old", assign.invoke(null, "old", false))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun invocationArgumentIsNotTheReceiver(stripDebug: Boolean) {
        val append = transform(Argument::class.java, stripDebug).getMethod("append", Int::class.javaPrimitiveType)
        assertEquals("n=", append.invoke(null, 42))
        assertEquals("n=7", append.invoke(null, 7))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun arrayAfterWideParametersPreservesTheInput(stripDebug: Boolean) {
        val array = transform(ArraySlot::class.java, stripDebug).getMethod(
            "array", Long::class.javaPrimitiveType, Double::class.javaPrimitiveType, Array<String>::class.java,
        )
        val input = arrayOf("a", "b")
        assertArrayEquals(arrayOf("8:2.5", "b", "added"), array.invoke(null, 8L, 2.5, input) as Array<*>)
        assertArrayEquals(arrayOf("a", "b"), input)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun objectRedirectsArrayAccessWithWideElementsAndTargetParameters(stripDebug: Boolean) {
        val target = transform(ScoreRedirects::class.java, stripDebug)
        val instance = target.getConstructor().newInstance()
        val read = target.getMethod("read", Int::class.javaPrimitiveType)
        val write = target.getMethod("write", Int::class.javaPrimitiveType, Long::class.javaPrimitiveType)
        val length = target.getMethod("length", Int::class.javaPrimitiveType)
        assertEquals(6L, read.invoke(instance, 1))
        write.invoke(instance, 1, 5_000_000_000L)
        assertEquals(5_000_000_011L, read.invoke(instance, 1))
        assertEquals(4L, read.invoke(instance, 0))
        assertEquals(8, length.invoke(instance, 3))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun objectRedirectsConstructorAndDynamicConcat(stripDebug: Boolean) {
        val target = transform(CallRedirects::class.java, stripDebug)
        val append = target.getMethod("append", Int::class.javaPrimitiveType)
        assertEquals("[n=42]42", append.invoke(null, 42))
        val array = target.getMethod(
            "array", Long::class.javaPrimitiveType, Double::class.javaPrimitiveType, Array<String>::class.java,
        )
        val input = arrayOf("a", "b")
        assertArrayEquals(arrayOf("2.5/8/8", "b"), array.invoke(null, 8L, 2.5, input) as Array<*>)
        assertArrayEquals(arrayOf("a", "b"), input)
    }

    @ParameterizedTest
    @MethodSource("mergedStores")
    fun twoMixinsRewriteOnlyTheSecondReadAfterAMerge(mixin: Class<*>, stripDebug: Boolean) {
        val merge = transform(mixin, stripDebug, SecondRead::class.java)
            .getMethod("merge", Boolean::class.javaPrimitiveType)
        assertEquals("a!a!?", merge.invoke(null, true))
        assertEquals("2!2!?", merge.invoke(null, false))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun conditionalStoreDoesNotExposeTemporaryReadsToAnotherMixin(stripDebug: Boolean) {
        val method = transform(ConditionalWrite::class.java, stripDebug, ReadAfterCondition::class.java)
            .getMethod("repeat", String::class.java, String::class.java)
        assertEquals("newnew?", method.invoke(null, "old", "new"))
        assertEquals("oldold?", method.invoke(null, "old", ""))
    }

    @Test
    fun skippingTheOnlyInitializationFailsBeforeClassLoading() {
        val error = assertThrows(AsmTransformException::class.java) { transform(SkipFirst::class.java, true) }
        assertThat(error.cause).hasMessageContaining("cannot skip STORE in firstStore")
    }

    @ParameterizedTest
    @MethodSource("numericMixins")
    fun numericHandlersKeepTheirOwnValueAndWidth(mixin: Class<*>, stripDebug: Boolean) {
        val numbers = numbersMethod(mixin, stripDebug)
        assertEquals("id/3/6/9.0/12.0", numbers.invoke(null, 1, 2L, 3f, 4.0, " id "))
        assertEquals("id/-1/-2/-3.0/-4.0", numbers.invoke(null, -1, -2L, -3f, -4.0, " id "))
    }

    @ParameterizedTest
    @MethodSource("conditionMixins")
    fun conditionalNumbersKeepOldValuesOrReturnZero(
        mixin: Class<*>, stripDebug: Boolean, rejected: String,
    ) {
        val numbers = numbersMethod(mixin, stripDebug)
        assertEquals("id/2/4/6.0/8.0", numbers.invoke(null, 1, 2L, 3f, 4.0, " id "))
        assertEquals(rejected, numbers.invoke(null, -1, -2L, -3f, -4.0, " id "))
    }

    private fun numbersMethod(mixin: Class<*>, stripDebug: Boolean) = transform(mixin, stripDebug).getMethod(
        "numbers", Int::class.javaPrimitiveType, Long::class.javaPrimitiveType,
        Float::class.javaPrimitiveType, Double::class.javaPrimitiveType, String::class.java,
    )

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun replacesNullWithoutEmittingACastToTheAsmNullType(stripDebug: Boolean) {
        val method = transform(ReplaceNull::class.java, stripDebug).getMethod("nullable", String::class.java)
        assertEquals("empty", method.invoke(null, "before"))
    }

    @ParameterizedTest
    @MethodSource("genericNullMixins")
    fun genericHandlerPreservesTheDeclaredParameterTypeAfterNull(mixin: Class<*>, stripDebug: Boolean) {
        val method = transform(mixin, stripDebug).getMethod("nullable", String::class.java)
        assertEquals("empty", method.invoke(null, "before"))
    }

    @ParameterizedTest
    @MethodSource("localNullMixins")
    fun genericHandlerPreservesTheTypeOfAReturnedNullLocal(mixin: Class<*>, stripDebug: Boolean) {
        val method = transform(mixin, stripDebug).getMethod("localNull")
        assertEquals("empty", method.invoke(null))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun bothWritesReachTheSameReturnAfterAMerge(stripDebug: Boolean) {
        val method = transform(MergedNullStore::class.java, stripDebug)
            .getMethod("mergedNull", Boolean::class.javaPrimitiveType)
        assertEquals("empty", method.invoke(null, true))
        assertEquals("value!", method.invoke(null, false))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun genericHandlerRestoresTheTypeOfANullReceiverAndArgument(stripDebug: Boolean) {
        val target = transform(NullCalls::class.java, stripDebug)
        assertEquals(4, target.getMethod("nullReceiver").invoke(null))
        assertEquals("arg=empty", target.getMethod("nullArgument").invoke(null))
    }

    @ParameterizedTest
    @MethodSource("multipleUseMixins")
    fun genericWriteBackPreservesTheNarrowerTypeNeededLater(mixin: Class<*>, stripDebug: Boolean) {
        val method = transform(mixin, stripDebug).getMethod("multipleUses")
        assertEquals(" text /text", method.invoke(null))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun genericFieldWritesDistinguishOwnerFromValue(stripDebug: Boolean) {
        val target = transform(NullFields::class.java, stripDebug)
        val instance = target.getConstructor().newInstance()
        assertEquals("set/set/true", target.getMethod("nullFields", target).invoke(null, instance))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun storeReadOnlyOnAnEarlyExitKeepsItsType(stripDebug: Boolean) {
        val method = transform(BranchStore::class.java, stripDebug).getMethod("branch", Boolean::class.javaPrimitiveType)
        assertEquals("one!", method.invoke(null, true))
        assertEquals("two!", method.invoke(null, false))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun overwrittenStoreStillRunsTheGenericHandlerTwice(stripDebug: Boolean) {
        val method = transform(Overwrite::class.java, stripDebug)
            .getMethod("overwritten", List::class.java, Int::class.javaPrimitiveType)
        val observed = mutableListOf<Any>()
        assertEquals("done!", method.invoke(null, observed, 17))
        assertEquals(listOf(17, "done"), observed)
    }

    @Test
    fun namedStoreSelectsOnlyItsOwnScopeAndRequiresTheDebugTable() {
        val method = transform(Named::class.java, false).getMethod("size", Boolean::class.javaPrimitiveType)
        assertEquals(4, method.invoke(null, true))
        assertEquals(6, method.invoke(null, false))
        val error = assertThrows(AsmTransformException::class.java) { transform(Named::class.java, true) }
        assertThat(error.cause).hasMessageContaining("requires at least 1 injection(s), actual 0")
    }

    @ParameterizedTest
    @MethodSource("invalidFilters")
    fun invalidFiltersAreRejectedDuringTransformation(mixin: Class<*>, args: List<String>, message: String) {
        val error = assertThrows(AsmTransformException::class.java) { transformWithFilter(mixin, args) }
        assertThat(error.cause).isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining(message)
    }

    @ParameterizedTest
    @MethodSource("slotFilters")
    fun explicitSlotRejectsAnIncompatibleReference(mixin: Class<*>) {
        val error = assertThrows(AsmTransformException::class.java) { transformWithFilter(mixin, listOf("index=1")) }
        assertThat(error.cause).hasMessageContaining("Ljava/lang/StringBuilder;").hasMessageContaining("Ljava/lang/String;")
    }

    @ParameterizedTest
    @MethodSource("slotFilters")
    fun nameAndSlotMustMatchAtTheSameInstruction(mixin: Class<*>) {
        val target = transformWithFilter(mixin, listOf("var=1", "name=text"))
        val condition = mixin == Filter::class.java
        val method = target.getMethod(if (condition) "choose" else "size", Boolean::class.javaPrimitiveType)
        assertEquals(if (condition) "left" else 4, method.invoke(null, true))
        assertEquals(if (condition) "" else 6, method.invoke(null, false))
        val error = assertThrows(AsmTransformException::class.java) {
            transformWithFilter(mixin, listOf("index=0", "name=text"))
        }
        assertThat(error.cause).hasMessageContaining("requires at least 1 injection(s), actual 0")
    }

    // 只替换已编译 Mixin 的 At.args，其余注解解析、签名校验和转换均通过生产入口。
    private fun transformWithFilter(mixin: Class<*>, args: List<String>): Class<*> {
        val node = ClassNode()
        ClassReader(TestMixins.bytes(mixin)).accept(node, 0)
        val at = node.methods.flatMap { it.visibleAnnotations.orEmpty() }
            .flatMap { it.values.orEmpty() }.filterIsInstance<AnnotationNode>().single()
        at.visit("args", args)
        val writer = ClassWriter(0)
        node.accept(writer)
        val registry = MixinRegistry()
        registry.register(writer.toByteArray(), TestMixins.source(mixin))
        return transform(registry, false)
    }

    private fun transform(mixin: Class<*>, stripDebug: Boolean, vararg others: Class<*>): Class<*> {
        val registry = MixinRegistry()
        registry.register(mixin)
        others.forEach { registry.register(it) }
        return transform(registry, stripDebug)
    }

    private fun transform(registry: MixinRegistry, stripDebug: Boolean): Class<*> {
        val original = TestMixins.bytes(LocalExpressionTarget::class.java)
        val bytes = if (stripDebug) {
            val writer = ClassWriter(0)
            ClassReader(original).accept(writer, ClassReader.SKIP_DEBUG)
            writer.toByteArray()
        } else original
        return TestBytecode.verifyAndLoad(AsmProcessor(registry).transform(OWNER, bytes, TestMixins.source(javaClass)))
    }

    @AsmMixin(OWNER)
    object RedirectLoad {
        @JvmStatic @Redirect(method = SIZE, at = At(InjectionPoint.LOAD), require = 1, allow = 1)
        fun read(value: String) = "$value!"
    }

    @AsmMixin(OWNER)
    object RedirectStore {
        @JvmStatic @Redirect(method = SIZE, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun write(value: String) = "$value!"
    }

    @AsmMixin(OWNER)
    object ModifyLoad {
        @JvmStatic @ModifyExpressionValue(method = SIZE, at = At(InjectionPoint.LOAD), require = 1, allow = 1)
        fun read(value: String) = "$value!"
    }

    @AsmMixin(OWNER)
    object ModifyStore {
        @JvmStatic @ModifyExpressionValue(method = SIZE, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun write(value: String) = "$value!"
    }

    @AsmMixin(OWNER)
    object WrapLoad {
        @JvmStatic @WrapOperation(method = SIZE, at = At(InjectionPoint.LOAD), require = 1, allow = 1)
        fun read(value: String, original: Operation<String>) = original.call("$value!")
    }

    @AsmMixin(OWNER)
    object WrapStore {
        @JvmStatic @WrapOperation(method = SIZE, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun write(value: String, original: Operation<String>) = original.call("$value!")
    }

    @AsmMixin(OWNER)
    object VariableLoad {
        @JvmStatic @ModifyVariable(method = SIZE, at = At(InjectionPoint.LOAD), require = 1, allow = 1)
        fun read(value: String) = "$value!"
    }

    @AsmMixin(OWNER)
    object VariableStore {
        @JvmStatic @ModifyVariable(method = SIZE, at = At(InjectionPoint.STORE), ordinal = 0, require = 1)
        fun write(value: String) = "$value!"
    }

    @AsmMixin(OWNER)
    object Argument {
        @JvmStatic @WrapWithCondition(method = "append(I)Ljava/lang/String;", at = At(InjectionPoint.LOAD), require = 1)
        fun accept(value: String) = value != "42"
    }

    @AsmMixin(OWNER)
    object ArraySlot {
        @JvmStatic
        @WrapOperation(
            method = "array(JD[Ljava/lang/String;)[Ljava/lang/String;",
            at = At(InjectionPoint.LOAD, args = ["index=4"]), require = 1, allow = 1,
        )
        fun read(value: Array<String>, original: Operation<Array<String>>) = original.call(value + "added")
    }

    @AsmMixin(OWNER)
    object ScoreRedirects {
        @Redirect(method = "read(I)J", at = At(InjectionPoint.FIELD, target = "scores:[J", args = ["array=get"]), require = 1)
        fun read(scores: LongArray, index: Int) = scores[index] + 1L

        @Redirect(
            method = "write(IJ)V", at = At(InjectionPoint.FIELD_ASSIGN, target = "scores:[J", args = ["array=set"]),
            require = 1,
        )
        fun write(scores: LongArray, index: Int, value: Long) {
            scores[index] = value + 10L
        }

        @Redirect(
            method = "length(I)I", at = At(InjectionPoint.FIELD, target = "scores:[J", args = ["array=length"]),
            require = 1,
        )
        fun length(scores: LongArray, extra: Int) = scores.size + extra
    }

    @AsmMixin(OWNER)
    object CallRedirects {
        @Redirect(
            method = "append(I)Ljava/lang/String;",
            at = At(InjectionPoint.INVOKE, target = "java/lang/StringBuilder.<init>(Ljava/lang/String;)V"),
            require = 1,
        )
        fun builder(prefix: String, number: Int) = StringBuilder("[$prefix$number]")

        @Redirect(
            method = "array(JD[Ljava/lang/String;)[Ljava/lang/String;",
            at = At(InjectionPoint.INVOKE), require = 1, allow = 1,
        )
        fun concat(id: Long, price: Double, originalId: Long): Any = "$price/$id/$originalId"
    }

    @AsmMixin(OWNER, priority = 1500)
    object MergedStore {
        @JvmStatic @ModifyExpressionValue(method = MERGE, at = At(InjectionPoint.STORE), require = 1)
        fun change(value: String) = "$value!"
    }

    @AsmMixin(OWNER, priority = 1500)
    object RedirectMergedStore {
        @JvmStatic @Redirect(method = MERGE, at = At(InjectionPoint.STORE), require = 1)
        fun change(value: String) = "$value!"
    }

    @AsmMixin(OWNER, priority = 1500)
    object WrapMergedStore {
        @JvmStatic @WrapOperation(method = MERGE, at = At(InjectionPoint.STORE), require = 1)
        fun change(value: String, original: Operation<String>) = original.call("$value!")
    }

    @AsmMixin(OWNER, priority = 1500)
    object InstanceMergedStore {
        @ModifyExpressionValue(method = MERGE, at = At(InjectionPoint.STORE), require = 1)
        fun change(value: String) = "$value!"
    }

    @AsmMixin(OWNER, priority = 1500)
    object InstanceRedirectStore {
        @Redirect(method = MERGE, at = At(InjectionPoint.STORE), require = 1)
        fun change(value: String) = "$value!"
    }

    @AsmMixin(OWNER, priority = 1500)
    object InstanceWrapStore {
        @WrapOperation(method = MERGE, at = At(InjectionPoint.STORE), require = 1)
        fun change(value: String, original: Operation<String>) = original.call("$value!")
    }

    @AsmMixin(OWNER, priority = 1500)
    object ConditionalWrite {
        @WrapWithCondition(method = REPEAT, at = At(InjectionPoint.STORE), require = 1)
        fun accept(value: String) = value.isNotEmpty()
    }

    @AsmMixin(OWNER, priority = 500)
    object ReadAfterCondition {
        // 第一次 LOAD 是 newValue，后两次是待拼接的 oldValue。
        @Redirect(method = REPEAT, at = At(InjectionPoint.LOAD), ordinal = 2, require = 1)
        fun change(value: String) = "$value?"
    }

    @AsmMixin(OWNER, priority = 500)
    object SecondRead {
        @JvmStatic @Redirect(method = MERGE, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1)
        fun change(value: String) = "$value?"
    }

    @AsmMixin(OWNER)
    object SkipFirst {
        @JvmStatic @WrapWithCondition(method = "firstStore()Ljava/lang/String;", at = At(InjectionPoint.STORE), require = 1)
        fun skip(value: String) = value.isEmpty()
    }

    @AsmMixin(OWNER)
    object Filter {
        @JvmStatic @WrapWithCondition(method = "choose(Z)Ljava/lang/String;", at = At(InjectionPoint.LOAD), require = 1, allow = 1)
        fun accept(value: String) = value != "right"
    }

    @AsmMixin(OWNER)
    object Keep {
        @JvmStatic
        @WrapWithCondition(method = "assign(Ljava/lang/String;Z)Ljava/lang/String;", at = At(InjectionPoint.STORE), require = 1)
        fun accept(value: String, previous: String) = value == "updated" && previous != "keep"
    }

    @AsmMixin(OWNER)
    object Named {
        @JvmStatic
        @Redirect(method = SIZE, at = At(InjectionPoint.STORE, args = ["var=1", "name=text"]), require = 1)
        fun change(value: String) = "$value!"
    }

    @AsmMixin(OWNER)
    object ReplaceNull {
        @JvmStatic
        @ModifyExpressionValue(method = NULLABLE, at = At(InjectionPoint.LOAD), require = 1)
        fun change(value: String?): Any = value ?: "empty"
    }

    @AsmMixin(OWNER)
    object GenericNullLoad {
        @Redirect(method = NULLABLE, at = At(InjectionPoint.LOAD), require = 1)
        fun change(value: Any?): Any = value ?: "empty"
    }

    @AsmMixin(OWNER)
    object GenericNullStore {
        @ModifyVariable(method = NULLABLE, at = At(InjectionPoint.STORE), index = 0, require = 1)
        fun change(value: Any?): Any = value ?: "empty"
    }

    @AsmMixin(OWNER)
    object LocalNullLoad {
        @Redirect(method = "localNull()Ljava/lang/String;", at = At(InjectionPoint.LOAD), require = 1)
        fun change(value: Any?): Any = value ?: "empty"
    }

    @AsmMixin(OWNER)
    object LocalNullStore {
        @ModifyVariable(method = "localNull()Ljava/lang/String;", at = At(InjectionPoint.STORE), index = 0, require = 1)
        fun change(value: Any?): Any = value ?: "empty"
    }

    @AsmMixin(OWNER)
    object MergedNullStore {
        @ModifyVariable(method = "mergedNull(Z)Ljava/lang/String;", at = At(InjectionPoint.STORE), index = 1, require = 2)
        fun change(value: Any?): Any = if (value == null) "empty" else "$value!"
    }

    @AsmMixin(OWNER)
    object NullCalls {
        @ModifyVariable(method = "nullReceiver()I", at = At(InjectionPoint.STORE), index = 0, require = 1)
        fun receiver(value: Any?): Any = value ?: "empty"

        @Redirect(method = "nullArgument()Ljava/lang/String;", at = At(InjectionPoint.LOAD), require = 1)
        fun argument(value: Any?): Any = value ?: "empty"
    }

    @AsmMixin(OWNER)
    object FirstUse {
        @ModifyVariable(method = MULTIPLE_USES, at = At(InjectionPoint.LOAD), ordinal = 0, require = 1, allow = 1)
        fun change(value: Any?): Any = value ?: " text "
    }

    @AsmMixin(OWNER)
    object BeforeUses {
        @ModifyVariable(method = MULTIPLE_USES, at = At(InjectionPoint.STORE), index = 0, require = 1)
        fun change(value: Any?): Any = value ?: " text "
    }

    @AsmMixin(OWNER)
    object NullFields {
        @ModifyVariable(method = NULL_FIELDS, at = At(InjectionPoint.STORE), index = 1, require = 1)
        fun holder(value: Any?, instance: Any): Any = value ?: instance

        @ModifyVariable(method = NULL_FIELDS, at = At(InjectionPoint.STORE), index = 2, require = 1)
        fun label(value: Any?): Any = value ?: "set"
    }

    @AsmMixin(OWNER)
    object BranchStore {
        @ModifyVariable(method = "branch(Z)Ljava/lang/String;", at = At(InjectionPoint.STORE), index = 1, require = 2)
        fun change(value: Any): Any = "$value!"
    }

    @AsmMixin(OWNER)
    object Overwrite {
        @JvmStatic
        @ModifyVariable(
            method = "overwritten(Ljava/util/List;I)Ljava/lang/String;",
            at = At(InjectionPoint.STORE), index = 2, require = 2, allow = 2,
        )
        fun change(value: Any, observed: MutableList<Any>): Any {
            observed.add(value)
            return "$value!"
        }
    }

    @AsmMixin(OWNER)
    object RedirectNumberLoads {
        @Redirect(method = NUMBERS, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1, allow = 1)
        fun changeInt(value: Int) = value + 1

        @Redirect(method = NUMBERS, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1, allow = 1)
        fun changeLong(value: Long) = value + 2L

        @Redirect(method = NUMBERS, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1, allow = 1)
        fun changeFloat(value: Float) = value + 3f

        @Redirect(method = NUMBERS, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1, allow = 1)
        fun changeDouble(value: Double) = value + 4.0
    }

    @AsmMixin(OWNER)
    object RedirectNumberStores {
        @Redirect(method = NUMBERS, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun changeInt(value: Int) = value + 1

        @Redirect(method = NUMBERS, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun changeLong(value: Long) = value + 2L

        @Redirect(method = NUMBERS, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun changeFloat(value: Float) = value + 3f

        @Redirect(method = NUMBERS, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun changeDouble(value: Double) = value + 4.0
    }

    @AsmMixin(OWNER)
    object ExpressionNumberLoads {
        @ModifyExpressionValue(method = NUMBERS, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1, allow = 1)
        fun changeInt(value: Int) = value + 1

        @ModifyExpressionValue(method = NUMBERS, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1, allow = 1)
        fun changeLong(value: Long) = value + 2L

        @ModifyExpressionValue(method = NUMBERS, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1, allow = 1)
        fun changeFloat(value: Float) = value + 3f

        @ModifyExpressionValue(method = NUMBERS, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1, allow = 1)
        fun changeDouble(value: Double) = value + 4.0
    }

    @AsmMixin(OWNER)
    object ExpressionNumberStores {
        @ModifyExpressionValue(method = NUMBERS, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun changeInt(value: Int) = value + 1

        @ModifyExpressionValue(method = NUMBERS, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun changeLong(value: Long) = value + 2L

        @ModifyExpressionValue(method = NUMBERS, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun changeFloat(value: Float) = value + 3f

        @ModifyExpressionValue(method = NUMBERS, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun changeDouble(value: Double) = value + 4.0
    }

    @AsmMixin(OWNER)
    object OperationNumberLoads {
        @WrapOperation(method = NUMBERS, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1, allow = 1)
        fun changeInt(value: Int, original: Operation<Int>) = original.call(value + 1)

        @WrapOperation(method = NUMBERS, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1, allow = 1)
        fun changeLong(value: Long, original: Operation<Long>) = original.call(value + 2L)

        @WrapOperation(method = NUMBERS, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1, allow = 1)
        fun changeFloat(value: Float, original: Operation<Float>) = original.call(value + 3f)

        @WrapOperation(method = NUMBERS, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1, allow = 1)
        fun changeDouble(value: Double, original: Operation<Double>) = original.call(value + 4.0)
    }

    @AsmMixin(OWNER)
    object OperationNumberStores {
        @WrapOperation(method = NUMBERS, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun changeInt(value: Int, original: Operation<Int>) = original.call(value + 1)

        @WrapOperation(method = NUMBERS, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun changeLong(value: Long, original: Operation<Long>) = original.call(value + 2L)

        @WrapOperation(method = NUMBERS, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun changeFloat(value: Float, original: Operation<Float>) = original.call(value + 3f)

        @WrapOperation(method = NUMBERS, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun changeDouble(value: Double, original: Operation<Double>) = original.call(value + 4.0)
    }

    @AsmMixin(OWNER)
    object ConditionNumberLoads {
        @WrapWithCondition(method = NUMBERS, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1, allow = 1)
        fun changeInt(value: Int) = value >= 0

        @WrapWithCondition(method = NUMBERS, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1, allow = 1)
        fun changeLong(value: Long) = value >= 0

        @WrapWithCondition(method = NUMBERS, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1, allow = 1)
        fun changeFloat(value: Float) = value >= 0

        @WrapWithCondition(method = NUMBERS, at = At(InjectionPoint.LOAD), ordinal = 1, require = 1, allow = 1)
        fun changeDouble(value: Double) = value >= 0
    }

    @AsmMixin(OWNER)
    object ConditionNumberStores {
        @WrapWithCondition(method = NUMBERS, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun changeInt(value: Int) = value >= 0

        @WrapWithCondition(method = NUMBERS, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun changeLong(value: Long) = value >= 0

        @WrapWithCondition(method = NUMBERS, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun changeFloat(value: Float) = value >= 0

        @WrapWithCondition(method = NUMBERS, at = At(InjectionPoint.STORE), require = 1, allow = 1)
        fun changeDouble(value: Double) = value >= 0
    }

    companion object {
        private const val OWNER = "kim/der/relaycn/asm/fixture/LocalExpressionTarget"
        private const val SIZE = "size(Z)I"
        private const val MERGE = "merge(Z)Ljava/lang/String;"
        private const val REPEAT = "repeat(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"
        private const val NULLABLE = "nullable(Ljava/lang/String;)Ljava/lang/String;"
        private const val MULTIPLE_USES = "multipleUses()Ljava/lang/String;"
        private const val NULL_FIELDS = "nullFields(L$OWNER;)Ljava/lang/String;"
        private const val NUMBERS = "numbers(IJFDLjava/lang/String;)Ljava/lang/String;"

        @JvmStatic
        fun rewrites() = withAndWithoutDebug(
            RedirectLoad::class.java, RedirectStore::class.java, ModifyLoad::class.java,
            ModifyStore::class.java, WrapLoad::class.java, WrapStore::class.java,
            VariableLoad::class.java, VariableStore::class.java,
        )

        @JvmStatic
        fun mergedStores() = withAndWithoutDebug(
            MergedStore::class.java, RedirectMergedStore::class.java, WrapMergedStore::class.java,
            InstanceMergedStore::class.java, InstanceRedirectStore::class.java, InstanceWrapStore::class.java,
        )

        @JvmStatic
        fun genericNullMixins() = withAndWithoutDebug(GenericNullLoad::class.java, GenericNullStore::class.java)

        @JvmStatic
        fun localNullMixins() = withAndWithoutDebug(LocalNullLoad::class.java, LocalNullStore::class.java)

        @JvmStatic
        fun multipleUseMixins() = withAndWithoutDebug(FirstUse::class.java, BeforeUses::class.java)

        @JvmStatic
        fun slotFilters() = listOf(
            RedirectLoad::class.java, RedirectStore::class.java, ModifyLoad::class.java,
            ModifyStore::class.java, WrapLoad::class.java, WrapStore::class.java, Filter::class.java,
        )

        @JvmStatic
        fun invalidFilters() = (slotFilters() + Keep::class.java).flatMap { mixin ->
            listOf(
                arrayOf(mixin, listOf("index=1", "var=1"), "only one local variable slot filter"),
                arrayOf(mixin, listOf("name=text", "name=buffer"), "only one local variable name filter"),
                arrayOf(mixin, listOf("var=abc"), "slot filter must be an integer: abc"),
                arrayOf(mixin, listOf("index=-1"), "slot filter must be non-negative: -1"),
                arrayOf(mixin, listOf("name=  "), "name filter must not be blank"),
            )
        }

        @JvmStatic
        fun numericMixins() = withAndWithoutDebug(
            RedirectNumberLoads::class.java, RedirectNumberStores::class.java,
            ExpressionNumberLoads::class.java, ExpressionNumberStores::class.java,
            OperationNumberLoads::class.java, OperationNumberStores::class.java,
        )

        @JvmStatic
        fun conditionMixins() = listOf(false, true).flatMap { strip ->
            listOf(
                arrayOf(ConditionNumberLoads::class.java, strip, "id/0/0/0.0/0.0"),
                arrayOf(ConditionNumberStores::class.java, strip, "id/-1/-2/-3.0/-4.0"),
            )
        }

        private fun withAndWithoutDebug(vararg mixins: Class<*>) =
            mixins.flatMap { mixin -> listOf(arrayOf(mixin, false), arrayOf(mixin, true)) }
    }
}
