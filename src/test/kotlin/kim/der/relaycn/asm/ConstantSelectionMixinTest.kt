/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.fixture.ConstantSelectionTarget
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

/** 用真实重载检查省略 method 的选择结果，同时调用落选方法验证它没有被改写。 */
class ConstantSelectionMixinTest {
    @ParameterizedTest
    @MethodSource("textMixins")
    fun textIsNotABoolean(mixin: Class<*>) {
        val target = transform(mixin)
        assertEquals("changed:true", target.getMethod("enabled").invoke(null))
        assertEquals("changed:false", target.getMethod("disabled").invoke(null))
        assertEquals(true, target.getMethod("enabled", Int::class.javaPrimitiveType).invoke(null, 0))
        assertEquals(false, target.getMethod("disabled", Int::class.javaPrimitiveType).invoke(null, 0))
    }

    @ParameterizedTest
    @MethodSource("booleanMixins")
    fun booleansKeepTheirTypeAndLeaveTextAlone(mixin: Class<*>) {
        val target = transform(mixin)
        assertEquals(false, target.getMethod("enabled", Int::class.javaPrimitiveType).invoke(null, 0))
        assertEquals(true, target.getMethod("disabled", Int::class.javaPrimitiveType).invoke(null, 0))
        assertEquals("true", target.getMethod("enabled").invoke(null))
        assertEquals("false", target.getMethod("disabled").invoke(null))
    }

    @ParameterizedTest
    @ValueSource(classes = [MixedWrap::class, MixedExpression::class, MixedRedirect::class, MixedCondition::class])
    fun explicitTargetDistinguishesBooleanAndStringInOneMethod(mixin: Class<*>) {
        assertEquals("false/", transform(mixin).getMethod("mixed").invoke(null))
    }

    @ParameterizedTest
    @ValueSource(classes = [SecondInt::class, SecondRedirect::class, SecondExpression::class, SecondWrap::class, SecondCondition::class])
    fun secondIntExcludesSingleHitOverloadAndSameTextLong(mixin: Class<*>) {
        val target = transform(mixin)
        val retry = target.getMethod("retry", Boolean::class.javaPrimitiveType)
        assertEquals("7/7/0", retry.invoke(null, true))
        assertEquals("7/7", retry.invoke(null, false))
        assertEquals("7", target.getMethod("retry").invoke(null))
    }

    @Test
    fun outOfRangeOrdinalReportsTheMissingHitEvenWithAnIncompatibleLong() {
        val error = assertThrows(AsmTransformException::class.java) { transform(ThirdRedirect::class.java) }
        assertThat(error.cause).hasMessageContaining("@Redirect handler third requires at least 1 injection(s), actual 0")
            .hasMessageContaining(RETRY)
    }

    @Test
    fun genericReturnDoesNotMakeAClassLiteralCompatibleWithAStringParameter() {
        val target = transform(TypedText::class.java)
        assertEquals("String:changed", target.getMethod("describe").invoke(null))
    }

    @Test
    fun plainMixinInstanceIsReusedWhenHandlingWideValues() {
        val target = transform(Stateful::class.java)
        val limit = target.getMethod("limit", Double::class.javaPrimitiveType)
        assertEquals(3.5, limit.invoke(null, 0.0))
        assertEquals(4.5, limit.invoke(null, 0.0))
    }

    @Test
    fun invalidReceiverIsNotTreatedAsAnIncompatibleOverload() {
        val error = assertThrows(AsmTransformException::class.java) { transform(InvalidReceiver::class.java) }
        assertThat(error.cause).hasMessageContaining("Redirect handler one must be static")
    }

    @Test
    fun inferredCallDoesNotHideAnInvalidRedirectReceiver() {
        val error = assertThrows(AsmTransformException::class.java) { transform(InvalidCallReceiver::class.java) }
        assertThat(error.cause).hasMessageContaining("Redirect handler format must be static")
    }

    @Test
    fun nullReplacementRestoresTheParameterTypeAfterAnInterfaceReturn() {
        val target = transform(NullableText::class.java)
        assertEquals("present", target.getMethod("missing").invoke(null))
    }

    @ParameterizedTest
    @ValueSource(classes = [RedirectNull::class, ExpressionNull::class, ModifyNull::class, WrapNull::class])
    fun objectParameterKeepsTheConcreteReturnTypeForNull(mixin: Class<*>) {
        assertEquals("present", transform(mixin).getMethod("missing").invoke(null))
    }

    @ParameterizedTest
    @ValueSource(classes = [TypedRedirectNull::class, TypedExpressionNull::class])
    fun typedParameterCanReceiveNull(mixin: Class<*>) {
        assertEquals("present", transform(mixin).getMethod("missing").invoke(null))
    }

    @ParameterizedTest
    @ValueSource(
        classes = [
            GenericRedirectNull::class, GenericExpressionNull::class, GenericModifyNull::class, GenericWrapNull::class, ReplaceNull::class,
        ],
    )
    fun genericReplacementOfDirectlyReturnedNullRestoresTheMethodReturnType(mixin: Class<*>) {
        assertEquals("present", transform(mixin).getMethod("missing").invoke(null))
    }

    @Test
    fun nullUsesTheReturnTypeOnlyWhenReturnedDirectly() {
        val target = transform(NullConsumers::class.java)
        assertArrayEquals(arrayOf("ok"), target.getMethod("missingArray").invoke(null) as Array<*>)
        val format = target.getMethod("formatNull", Boolean::class.javaPrimitiveType)
        assertEquals("present", format.invoke(null, true))
        assertEquals("42", format.invoke(null, false))
    }

    @Test
    fun unrelatedReplacementOfDirectlyReturnedNullFailsDuringTransformation() {
        val error = assertThrows(AsmTransformException::class.java) { transform(WrongReplaceNull::class.java) }
        assertThat(error.cause).isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("Ljava/lang/Integer; cannot replace null returned by $MISSING")
    }

    @Test
    fun returningObjectDoesNotRequireTheReplacementToMatchTheNullParameter() {
        assertEquals(42, transform(ObjectReturn::class.java).getMethod("payload").invoke(null))
    }

    @Test
    fun typedArrayParameterReceivesNullAndPreservesTheArrayType() {
        val result = transform(TypedArrayNull::class.java).getMethod("missingArray").invoke(null)
        assertArrayEquals(arrayOf("array"), result as Array<*>)
    }

    @Test
    fun shortConstantsPreserveValuesAndJvmTypesInOneMethod() {
        val result = transform(ShortValues::class.java).getMethod("shortValues").invoke(null)
        assertEquals("null|1234567|34|4.05.06.0|5.06.0", result)
    }

    @Test
    fun conditionalNullReplacementUsesTheDeclaredReturnDefault() {
        val target = transform(ConditionNull::class.java)
        assertEquals("", target.getMethod("missing").invoke(null))
        assertNull(target.getMethod("missing", String::class.java).invoke(null, "keep"))
    }

    @ParameterizedTest
    @ValueSource(classes = [InferNull::class, InferRedirectNull::class, InferExpressionNull::class, InferWrapNull::class])
    fun nullReplacementDoesNotChooseAnOverloadWithAnUnrelatedReturnType(mixin: Class<*>) {
        val target = transform(mixin)
        assertEquals("present", target.getMethod("absent").invoke(null))
        assertNull(target.getMethod("absent", Int::class.javaPrimitiveType).invoke(null, 0))
    }

    @Test
    fun explicitConstantWithMissingArgumentPreservesItsSignatureError() {
        val error = assertThrows(AsmTransformException::class.java) { transform(MissingArgument::class.java) }
        assertThat(error.cause).isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("first parameter must accept constant type I")
    }

    @Test
    fun groupCannotHideAMissingConstantParameter() {
        val error = assertThrows(AsmTransformException::class.java) { transform(InvalidGroup::class.java) }
        assertThat(error.cause).isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("ASM method missing first parameter must accept constant type I")
    }

    @Test
    fun groupCannotHideAnInvalidTargetParameterOfAConstantExpression() {
        val error = assertThrows(AsmTransformException::class.java) { transform(InvalidExpressionGroup::class.java) }
        assertThat(error.cause).isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("@ModifyExpressionValue handler broken requests 1 target parameter(s)")
            .hasMessageContaining("one()I has only 0")
    }

    @Test
    fun groupCannotHideAMissingExpressionValue() {
        val error = assertThrows(AsmTransformException::class.java) { transform(MissingExpressionValue::class.java) }
        assertThat(error.cause).isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("@ModifyExpressionValue handler broken first parameter must be I")
    }

    @Test
    fun groupAllowsMissingConstantTypesWhenAnotherHandlerMatches() {
        assertEquals(2, transform(OptionalGroup::class.java).getMethod("one").invoke(null))
    }

    @Test
    fun ordinalRestartsAfterSliceBoundaryWhenChoosingAnOverload() {
        val target = transform(InWindow::class.java)
        assertEquals("xbegin79end", target.getMethod("window", String::class.java).invoke(null, "x"))
        assertEquals("7begin7end7", target.getMethod("window").invoke(null))
    }

    @Test
    fun multipleActualMatchesStillRequireAnExplicitMethod() {
        val error = assertThrows(AsmTransformException::class.java) { transform(Ambiguous::class.java) }
        assertThat(error.cause).hasMessageContaining("@ModifyConstant handler retry matches multiple target methods")
            .hasMessageContaining("retry()Ljava/lang/String;").hasMessageContaining("retry(Z)Ljava/lang/String;")
    }

    @Test
    fun invalidSliceIsNotReportedAsAnAbsentOverload() {
        val error = assertThrows(AsmTransformException::class.java) { transform(InvalidBoundary::class.java) }
        assertThat(error.cause).isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("slice boundary")
    }

    @Test
    fun unsupportedSliceKindIsAConfigurationError() {
        val error = assertThrows(AsmTransformException::class.java) { transform(UnsupportedBoundary::class.java) }
        assertThat(error.cause).isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("slice boundaries").hasMessageContaining("RETURN")
    }

    @Test
    fun explicitMethodKeepsItsSignatureDiagnostic() {
        val error = assertThrows(AsmTransformException::class.java) { transform(WrongType::class.java) }
        assertThat(error.cause).isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("Redirect CONSTANT handler wrong parameter #0 mismatch")
    }

    @ParameterizedTest
    @ValueSource(classes = [ModifyReferences::class, WrapReferences::class])
    fun referenceParametersChooseOverloadsAndPreserveCasts(mixin: Class<*>) {
        val target = transform(mixin)
        assertEquals("label:abc", target.getMethod("label", String::class.java).invoke(null, "abc"))
        assertEquals("label", target.getMethod("label", Int::class.javaPrimitiveType).invoke(null, 42))
        assertEquals("abc", target.getMethod("missing", String::class.java).invoke(null, "abc"))
        assertNull(target.getMethod("missing").invoke(null))
        assertEquals(CharSequence::class.java, target.getMethod("kind").invoke(null))
        assertEquals(Int::class.javaObjectType, target.getMethod("kind", Int::class.javaPrimitiveType).invoke(null, 1))
    }

    @ParameterizedTest
    @ValueSource(classes = [ModifyNumbers::class, WrapNumbers::class, RedirectNumbers::class])
    fun sameNameWideValuesUseTheRightParameterSlots(mixin: Class<*>) {
        val target = transform(mixin)
        assertEquals(2, target.getMethod("one").invoke(null))
        assertEquals(5.5, target.getMethod("limit", Double::class.javaPrimitiveType).invoke(null, 3.0))
        val limit = target.getMethod("limit", Long::class.javaPrimitiveType, Double::class.javaPrimitiveType, String::class.java)
        assertEquals(5_000_000_009L, limit.invoke(null, 3L, 2.0, "abc"))
    }

    @Test
    fun deniedAndAllowedConstantsKeepTheirJvmTypes() {
        val target = transform(Conditions::class.java)
        val flag = target.getMethod("enabled", Int::class.javaPrimitiveType)
        assertEquals(true, flag.invoke(null, 1))
        assertEquals(false, flag.invoke(null, -1))
        assertEquals("true", target.getMethod("enabled").invoke(null))
        val wide = target.getMethod("limit", Long::class.javaPrimitiveType, Double::class.javaPrimitiveType, String::class.java)
        assertEquals(0L, wide.invoke(null, 1L, -2.0, "test"))
        assertEquals(5_000_000_000L, wide.invoke(null, 1L, 2.0, "test"))
        assertEquals(2.5, target.getMethod("limit", Double::class.javaPrimitiveType).invoke(null, 3.0))
        assertEquals("", target.getMethod("label", String::class.java).invoke(null, "hide"))
        assertEquals("label", target.getMethod("label", String::class.java).invoke(null, "show"))
        assertEquals("label", target.getMethod("label", Int::class.javaPrimitiveType).invoke(null, 0))
    }

    @Test
    fun laterMixinChangesBothNumericInputsOfEachWrapperExactlyOnce() {
        val target = transform(ChangeNumbers::class.java, WrapNumbers::class.java)
        assertEquals(5, target.getMethod("one").invoke(null))
        assertEquals(6.5, target.getMethod("limit", Double::class.javaPrimitiveType).invoke(null, 3.0))
    }

    @Test
    fun laterMixinChangesTheOnlyStringSharedByHandlerAndOperation() {
        val target = transform(WrapText::class.java, ChangeText::class.java)
        assertEquals("changed:yes", target.getMethod("enabled").invoke(null))
    }

    @Test
    fun laterMixinOnlySeesTheOriginalClassLiteralWhenWrappingAString() {
        val target = transform(WrapDescription::class.java, ChangeClassLiteral::class.java)
        assertEquals("Integer:wrapped:java.lang.String", target.getMethod("describe").invoke(null))
    }

    @Test
    fun inferredMethodsIgnoreClassMetadataEvenWhenTheCandidateIsCopied() {
        val target = transform(WrapText::class.java, ChangeOnlyClass::class.java)
        assertEquals("changed:true", target.getMethod("enabled").invoke(null))
        assertEquals("Integer", target.getMethod("enabled", String::class.java).invoke(null, "id"))
    }

    @Test
    fun sliceStartsAfterTheRealClassLiteralAndSkipsTheWrapperType() {
        val target = transform(WrapBoundary::class.java, SliceAfterClass::class.java)
        assertEquals("[wrap]7String8", target.getMethod("boundary").invoke(null))
    }

    @Test
    fun castOperationMetadataDoesNotCountAsClassOrStringLiterals() {
        val target = transform(WrapCast::class.java, ChangeCastMarkers::class.java)
        assertEquals("[ok]-Integer", target.getMethod("castMarker", Any::class.java).invoke(null, "ok"))
    }

    @Test
    fun fieldOperationMetadataDoesNotCountAsStringOrBooleanLiterals() {
        val target = transform(WrapField::class.java, ChangeFieldMarkers::class.java)
        assertEquals("[field]-false", target.getMethod("fieldMarker").invoke(null))
    }

    @ParameterizedTest
    @ValueSource(classes = [BoundArguments::class, ModifyMarkedArguments::class])
    fun argumentContainerSizesAndIndicesDoNotCountAsIntegerLiterals(mixin: Class<*>) {
        val target = transform(mixin, ChangeMarkedNumbers::class.java)
        val expected = if (mixin == ModifyMarkedArguments::class.java) "idX23" else "idx23"
        assertEquals(expected, target.getMethod("marked", String::class.java).invoke(null, "id"))
    }

    @ParameterizedTest
    @ValueSource(classes = [WrapBranch::class, RedirectBranch::class, ModifyBranch::class, ConditionalBranch::class])
    fun branchFlagsAreNotCountedAsTheTwoSourceConstants(mixin: Class<*>) {
        val method = transform(mixin, ChangeBranchValues::class.java).getMethod("branch", Boolean::class.javaPrimitiveType)
        assertEquals(11, method.invoke(null, true))
        assertEquals(10, method.invoke(null, false))
    }

    @Test
    fun conditionalDefaultIsNotModifiedByTheLaterMixin() {
        val method = transform(SuppressOne::class.java, ChangeBranchValues::class.java)
            .getMethod("branch", Boolean::class.javaPrimitiveType)
        assertEquals(0, method.invoke(null, true))
        assertEquals(10, method.invoke(null, false))
    }

    @Test
    fun laterMixinsLeaveCallbackInitializationAndCancellationDefaultsAlone() {
        val target = transform(Callbacks::class.java, ChangeBranchValues::class.java, GenericModifyNull::class.java)
        val method = target.getMethod("branch", Boolean::class.javaPrimitiveType)
        assertEquals(0, method.invoke(null, true))
        assertEquals(10, method.invoke(null, false))
        assertEquals("present", target.getMethod("missing").invoke(null))
    }

    @Test
    fun inferredBooleanDoesNotMatchTheCallbackFlagInACopiedOverload() {
        val target = transform(Callbacks::class.java, EnableFlag::class.java)
        assertEquals("false", target.getMethod("disabled").invoke(null))
        assertEquals(true, target.getMethod("disabled", Int::class.javaPrimitiveType).invoke(null, 0))
    }

    @Test
    fun bothArgumentAndReceiverMixinsRespectTargetPrefixAndDirectLiteral() {
        val target = transform(Receiver::class.java, Arguments::class.java)
        val text = target.getMethod("format", String::class.java, Long::class.javaPrimitiveType)
        val number = target.getMethod("format", Int::class.javaPrimitiveType, Long::class.javaPrimitiveType)
        assertEquals("[id]idskip5000000000item:id", text.invoke(null, "id", 5_000_000_000L))
        assertEquals("3skip42item", number.invoke(null, 3, 42L))
    }

    @Test
    fun redirectChoosesTheOverloadWhoseFirstParameterTheHandlerAccepts() {
        val target = transform(RedirectCall::class.java)
        val text = target.getMethod("format", String::class.java, Long::class.javaPrimitiveType)
        val number = target.getMethod("format", Int::class.javaPrimitiveType, Long::class.javaPrimitiveType)
        assertEquals("idskip42item:id", text.invoke(null, "id", 42L))
        assertEquals("3skip42item", number.invoke(null, 3, 42L))
    }

    private fun transform(vararg mixins: Class<*>): Class<*> {
        val registry = MixinRegistry()
        mixins.forEach { registry.register(it) }
        val bytes = TestMixins.bytes(ConstantSelectionTarget::class.java)
        return TestBytecode.verifyAndLoad(AsmProcessor(registry).transform(OWNER, bytes, TestMixins.source(javaClass)))
    }

    @AsmMixin(OWNER)
    object ModifyText {
        @ModifyConstant(constant = "true", require = 1, allow = 1)
        fun enabled(value: String) = "changed:$value"

        @ModifyConstant(constant = "false", require = 1, allow = 1)
        fun disabled(value: String) = "changed:$value"
    }

    @AsmMixin(OWNER, priority = 1500)
    object WrapText {
        @WrapOperation(at = At(InjectionPoint.CONSTANT, target = "true"), require = 1)
        fun enabled(value: String, original: Operation<String>) = "changed:" + original.call().also { check(it == value) }

        @WrapOperation(at = At(InjectionPoint.CONSTANT, target = "false"), require = 1)
        fun disabled(value: String, original: Operation<String>) = "changed:" + original.call().also { check(it == value) }
    }

    @AsmMixin(OWNER)
    object MixedWrap {
        @WrapOperation(method = MIXED, at = At(InjectionPoint.CONSTANT, target = "true"), require = 1, allow = 1)
        fun flag(value: Boolean, original: Operation<Boolean>) = !original.call().also { check(it == value) }

        @WrapOperation(method = MIXED, at = At(InjectionPoint.CONSTANT, target = "true"), require = 1, allow = 1)
        fun text(value: String, original: Operation<String>) = original.call().removePrefix(value)
    }

    @AsmMixin(OWNER)
    object MixedExpression {
        @ModifyExpressionValue(method = MIXED, at = At(InjectionPoint.CONSTANT, target = "true"), require = 1, allow = 1)
        fun flag(value: Boolean) = !value

        @ModifyExpressionValue(method = MIXED, at = At(InjectionPoint.CONSTANT, target = "true"), require = 1, allow = 1)
        fun text(value: String) = value.removePrefix("true")
    }

    @AsmMixin(OWNER)
    object MixedRedirect {
        @Redirect(method = MIXED, at = At(InjectionPoint.CONSTANT, target = "true"), require = 1, allow = 1)
        fun flag(value: Boolean) = !value

        @Redirect(method = MIXED, at = At(InjectionPoint.CONSTANT, target = "true"), require = 1, allow = 1)
        fun text(value: String) = value.removePrefix("true")
    }

    @AsmMixin(OWNER)
    object MixedCondition {
        @WrapWithCondition(method = MIXED, at = At(InjectionPoint.CONSTANT, target = "true"), require = 1, allow = 1)
        fun flag(value: Boolean) = !value

        @WrapWithCondition(method = MIXED, at = At(InjectionPoint.CONSTANT, target = "true"), require = 1, allow = 1)
        fun text(value: String) = value.isEmpty()
    }

    @AsmMixin(OWNER)
    object ModifyFlag {
        @JvmStatic @ModifyConstant(constant = "true", require = 1)
        fun enabled(value: Boolean) = !value

        @JvmStatic @ModifyConstant(constant = "false", require = 1)
        fun disabled(value: Boolean) = !value
    }

    @AsmMixin(OWNER)
    object WrapFlag {
        @WrapOperation(at = At(InjectionPoint.CONSTANT, target = "true"), require = 1)
        fun enabled(value: Boolean, original: Operation<Boolean>) = !original.call().also { check(it == value) }

        @WrapOperation(at = At(InjectionPoint.CONSTANT, target = "false"), require = 1)
        fun disabled(value: Boolean, original: Operation<Boolean>) = !original.call().also { check(it == value) }
    }

    @AsmMixin(OWNER)
    object ExpressionFlag {
        @ModifyExpressionValue(at = At(InjectionPoint.CONSTANT, target = "true"), require = 1)
        fun enabled(value: Boolean) = !value

        @ModifyExpressionValue(at = At(InjectionPoint.CONSTANT, target = "false"), require = 1)
        fun disabled(value: Boolean) = !value
    }

    @AsmMixin(OWNER)
    object RedirectFlag {
        @Redirect(at = At(InjectionPoint.CONSTANT, target = "true"), require = 1)
        fun enabled(value: Boolean) = !value

        @Redirect(at = At(InjectionPoint.CONSTANT, target = "false"), require = 1)
        fun disabled(value: Boolean) = !value
    }

    @AsmMixin(OWNER)
    object SecondInt {
        @JvmStatic @ModifyConstant(constant = "7", ordinal = 1, require = 1, allow = 1)
        fun retry(value: Int) = value - 7
    }

    @AsmMixin(OWNER)
    object SecondRedirect {
        @Redirect(method = RETRY, at = At(InjectionPoint.CONSTANT, target = "7"), ordinal = 1, require = 1, allow = 1)
        fun second(value: Int) = value - 7
    }

    @AsmMixin(OWNER)
    object SecondExpression {
        @ModifyExpressionValue(method = RETRY, at = At(InjectionPoint.CONSTANT, target = "7"), ordinal = 1, require = 1, allow = 1)
        fun second(value: Int) = value - 7
    }

    @AsmMixin(OWNER)
    object SecondWrap {
        @WrapOperation(method = RETRY, at = At(InjectionPoint.CONSTANT, target = "7"), ordinal = 1, require = 1, allow = 1)
        fun second(value: Int, original: Operation<Int>) = original.call() - value
    }

    @AsmMixin(OWNER)
    object SecondCondition {
        @WrapWithCondition(method = RETRY, at = At(InjectionPoint.CONSTANT, target = "7"), ordinal = 1, require = 1, allow = 1)
        fun second(value: Int) = value != 7
    }

    @AsmMixin(OWNER)
    object ThirdRedirect {
        @Redirect(method = RETRY, at = At(InjectionPoint.CONSTANT, target = "7"), ordinal = 2, require = 1)
        fun third(value: Int) = value + 2
    }

    @AsmMixin(OWNER)
    object TypedText {
        @ModifyConstant(constant = "java.lang.String", ordinal = 0, require = 1, allow = 1)
        fun describe(value: String): Any = value.replace("java.lang.String", "changed")
    }

    @AsmMixin(OWNER)
    class Stateful {
        private var calls = 0

        @ModifyConstant(constant = "2.5", require = 1)
        fun limit(value: Double) = value + ++calls
    }

    @AsmMixin(OWNER)
    class InvalidReceiver {
        @Redirect(at = At(InjectionPoint.CONSTANT, target = "1"))
        fun one(value: Int) = value + 2
    }

    @AsmMixin(OWNER)
    class InvalidCallReceiver {
        @Redirect(at = At(InjectionPoint.INVOKE))
        fun format(receiver: StringBuilder, value: String) = receiver.append(value)
    }

    @AsmMixin(OWNER)
    object NullableText {
        @ModifyConstant(method = MISSING, constant = "null", require = 1)
        fun replace(value: String?): CharSequence = value ?: "present"
    }

    @AsmMixin(OWNER)
    object RedirectNull {
        @Redirect(method = MISSING, at = At(InjectionPoint.CONSTANT, target = "null"), require = 1)
        fun replace(value: Any?): String = value?.toString() ?: "present"
    }

    @AsmMixin(OWNER)
    object ExpressionNull {
        @ModifyExpressionValue(method = MISSING, at = At(InjectionPoint.CONSTANT, target = "null"), require = 1)
        fun replace(value: Any?): String = value?.toString() ?: "present"
    }

    @AsmMixin(OWNER)
    object ModifyNull {
        @ModifyConstant(method = MISSING, constant = "null", require = 1)
        fun replace(value: Any?): String = value?.toString() ?: "present"
    }

    @AsmMixin(OWNER)
    object WrapNull {
        @WrapOperation(method = MISSING, at = At(InjectionPoint.CONSTANT, target = "null"), require = 1)
        fun replace(value: Any?, original: Operation<Any?>): String {
            check(value == original.call())
            return value?.toString() ?: "present"
        }
    }

    @AsmMixin(OWNER)
    object TypedRedirectNull {
        @Redirect(method = MISSING, at = At(InjectionPoint.CONSTANT, target = "null"), require = 1)
        fun replace(value: String?) = value ?: "present"
    }

    @AsmMixin(OWNER)
    object TypedExpressionNull {
        @ModifyExpressionValue(method = MISSING, at = At(InjectionPoint.CONSTANT, target = "null"), require = 1)
        fun replace(value: String?) = value ?: "present"
    }

    @AsmMixin(OWNER)
    object GenericRedirectNull {
        @Redirect(method = MISSING, at = At(InjectionPoint.CONSTANT, target = "null"), require = 1)
        fun replace(value: Any?): Any = value ?: "present"
    }

    @AsmMixin(OWNER)
    object ReplaceNull {
        @AsmInject(
            method = MISSING, target = InjectionPoint.CONSTANT,
            at = At(InjectionPoint.CONSTANT, target = "null", shift = Shift.REPLACE), require = 1, allow = 1,
        )
        fun replace(): Any = "present"
    }

    @AsmMixin(OWNER)
    object WrongReplaceNull {
        @AsmInject(
            method = MISSING, target = InjectionPoint.CONSTANT,
            at = At(InjectionPoint.CONSTANT, target = "null", shift = Shift.REPLACE), require = 1,
        )
        fun wrong(): Int? = 42
    }

    @AsmMixin(OWNER)
    object ObjectReturn {
        @ModifyConstant(constant = "null", require = 1)
        fun payload(value: String?): Any = value ?: 42
    }

    @AsmMixin(OWNER)
    object TypedArrayNull {
        @ModifyExpressionValue(at = At(InjectionPoint.CONSTANT, target = "null"), require = 1)
        fun missingArray(value: Array<String>?): Any = value ?: arrayOf("array")
    }

    @AsmMixin(OWNER)
    object ShortValues {
        @ModifyConstant(require = 7, allow = 7)
        fun shortValues(value: Int) = value + 2

        @ModifyConstant(require = 2, allow = 2)
        fun shortValues(value: Long) = value + 3

        @ModifyConstant(require = 3, allow = 3)
        fun shortValues(value: Float) = value + 4

        @ModifyConstant(require = 2, allow = 2)
        fun shortValues(value: Double) = value + 5
    }

    @AsmMixin(OWNER)
    object InferNull {
        @ModifyConstant(constant = "null", require = 1)
        fun absent(value: Any?) = value?.toString() ?: "present"
    }

    @AsmMixin(OWNER)
    object InferRedirectNull {
        @Redirect(at = At(InjectionPoint.CONSTANT, target = "null"), require = 1)
        fun absent(value: Any?) = value?.toString() ?: "present"
    }

    @AsmMixin(OWNER)
    object InferExpressionNull {
        @ModifyExpressionValue(at = At(InjectionPoint.CONSTANT, target = "null"), require = 1)
        fun absent(value: Any?) = value?.toString() ?: "present"
    }

    @AsmMixin(OWNER)
    object InferWrapNull {
        @WrapOperation(at = At(InjectionPoint.CONSTANT, target = "null"), require = 1)
        fun absent(value: Any?, original: Operation<Any?>): String {
            check(value == original.call())
            return value?.toString() ?: "present"
        }
    }

    @AsmMixin(OWNER)
    object GenericExpressionNull {
        @ModifyExpressionValue(method = MISSING, at = At(InjectionPoint.CONSTANT, target = "null"), require = 1)
        fun replace(value: Any?): Any = value ?: "present"
    }

    @AsmMixin(OWNER, priority = 500)
    object GenericModifyNull {
        @ModifyConstant(method = MISSING, constant = "null", require = 1, allow = 1)
        fun replace(value: Any?): Any = value ?: "present"
    }

    @AsmMixin(OWNER)
    object GenericWrapNull {
        @WrapOperation(method = MISSING, at = At(InjectionPoint.CONSTANT, target = "null"), require = 1)
        fun replace(value: Any?, original: Operation<Any?>): Any {
            check(value == original.call())
            return value ?: "present"
        }
    }

    @AsmMixin(OWNER)
    object NullConsumers {
        @ModifyConstant(constant = "null", require = 1)
        fun missingArray(value: Any?): Any = value ?: arrayOf("ok")

        @ModifyConstant(constant = "null", require = 2, allow = 2)
        fun formatNull(value: Any?, direct: Boolean): Any = value ?: if (direct) "present" else 42
    }

    @AsmMixin(OWNER)
    object ConditionNull {
        @WrapWithCondition(method = MISSING, at = At(InjectionPoint.CONSTANT, target = "null"), require = 1)
        fun drop(value: Any?) = value != null

        @WrapWithCondition(
            method = "missing(Ljava/lang/String;)Ljava/lang/String;", at = At(InjectionPoint.CONSTANT, target = "null"), require = 1,
        )
        fun keep(value: Any?, id: String) = value == null && id == "keep"
    }

    @AsmMixin(OWNER)
    object MissingArgument {
        @ModifyConstant(method = "one()I", constant = "1")
        fun missing() = 2
    }

    @AsmMixin(OWNER)
    object InvalidGroup {
        @Group(name = "version", max = 1)
        @ModifyConstant(method = "one()I")
        fun missing() = 2

        @Group(name = "version", max = 1)
        @ModifyConstant(method = "one()I")
        fun current(value: Int) = value + 1
    }

    @AsmMixin(OWNER)
    object InvalidExpressionGroup {
        @Group(name = "version", max = 1)
        @ModifyExpressionValue(method = "one()I", at = At(InjectionPoint.CONSTANT))
        fun broken(value: Int, extra: String) = value + extra.length

        @Group(name = "version", max = 1)
        @ModifyConstant(method = "one()I")
        fun current(value: Int) = value + 1
    }

    @AsmMixin(OWNER)
    object MissingExpressionValue {
        @Group(name = "version", max = 1)
        @ModifyExpressionValue(method = "one()I", at = At(InjectionPoint.CONSTANT))
        fun broken() = 42

        @Group(name = "version", max = 1)
        @ModifyConstant(method = "one()I")
        fun current(value: Int) = value + 1
    }

    @AsmMixin(OWNER)
    object OptionalGroup {
        @Group(name = "version", max = 1)
        @ModifyConstant(method = "one()I")
        fun legacy(value: Long) = value + 1L

        @Group(name = "version", max = 1)
        @Redirect(method = "one()I", at = At(InjectionPoint.CONSTANT))
        fun optional(value: String) = value.uppercase()

        @Group(name = "version", max = 1)
        @ModifyExpressionValue(method = "one()I", at = At(InjectionPoint.CONSTANT))
        fun optionalExpression(value: String) = value.uppercase()

        @Group(name = "version", max = 1)
        @ModifyConstant(method = "one()I")
        fun current(value: Int) = value + 1
    }

    @AsmMixin(OWNER)
    object InWindow {
        @ModifyConstant(
            constant = "7", ordinal = 1, require = 1,
            slice = Slice(from = At(InjectionPoint.CONSTANT, target = "begin"), to = At(InjectionPoint.CONSTANT, target = "end")),
        )
        fun window(value: Int) = value + 2
    }

    @AsmMixin(OWNER)
    object Ambiguous {
        @ModifyConstant(constant = "7", ordinal = 0)
        fun retry(value: Int) = value + 2
    }

    @AsmMixin(OWNER)
    object InvalidBoundary {
        @ModifyConstant(slice = Slice(from = At(InjectionPoint.CONSTANT)))
        fun retry(value: Int) = value + 2
    }

    @AsmMixin(OWNER)
    object UnsupportedBoundary {
        @ModifyConstant(slice = Slice(from = At(InjectionPoint.RETURN)))
        fun retry(value: Int) = value + 2
    }

    @AsmMixin(OWNER)
    object WrongType {
        @Redirect(method = "enabled()Ljava/lang/String;", at = At(InjectionPoint.CONSTANT, target = "true"))
        fun wrong(value: Boolean) = !value
    }

    @AsmMixin(OWNER)
    object ModifyReferences {
        @ModifyConstant(constant = "label", require = 1)
        fun label(value: CharSequence, id: CharSequence): Any = "$value:$id"

        @ModifyConstant(constant = "null", require = 1)
        fun missing(value: String?, id: Any): Any = value ?: id

        @ModifyConstant(constant = "java.lang.String", require = 1)
        fun kind(value: Class<*>): Any = value.interfaces.single { it == CharSequence::class.java }
    }

    @AsmMixin(OWNER)
    object WrapReferences {
        @WrapOperation(at = At(InjectionPoint.CONSTANT, target = "label"), require = 1)
        fun label(value: CharSequence, original: Operation<String>, id: CharSequence): Any {
            check(value == original.call())
            return "$value:$id"
        }

        @WrapOperation(at = At(InjectionPoint.CONSTANT, target = "null"), require = 1)
        fun missing(value: String?, original: Operation<String?>, id: Any): Any {
            check(value == null && original.call() == null)
            return id
        }

        @WrapOperation(at = At(InjectionPoint.CONSTANT, target = "java/lang/String"), require = 1)
        fun kind(value: Class<*>, original: Operation<Class<*>>): Any {
            check(value === original.call() && value == String::class.java)
            return CharSequence::class.java
        }
    }

    @AsmMixin(OWNER)
    object ModifyNumbers {
        @ModifyConstant(constant = "1", require = 1)
        fun one(value: Int) = value + 1

        @ModifyConstant(constant = "2.5", require = 1)
        fun limit(value: Double, offset: Double) = value + offset

        @ModifyConstant(constant = "5000000000", require = 1)
        fun limit(value: Long, offset: Long, factor: Double, id: CharSequence) = value + (offset * factor).toLong() + id.length
    }

    @AsmMixin(OWNER, priority = 1500)
    object WrapNumbers {
        @JvmStatic @WrapOperation(at = At(InjectionPoint.CONSTANT, target = "1"), require = 1)
        fun one(value: Int, original: Operation<Int>): Int {
            check(value == original.call())
            return value + 1
        }

        @WrapOperation(at = At(InjectionPoint.CONSTANT, target = "2.5"), require = 1)
        fun limit(value: Double, original: Operation<Double>, offset: Double): Double {
            check(value == original.call())
            return original.call() + offset
        }

        @WrapOperation(at = At(InjectionPoint.CONSTANT, target = "5000000000"), require = 1)
        fun limit(value: Long, original: Operation<Long>, offset: Long, factor: Double, id: Any): Long {
            check(value == original.call())
            return original.call() + (offset * factor).toLong() + id.toString().length
        }
    }

    @AsmMixin(OWNER)
    object RedirectNumbers {
        @Redirect(at = At(InjectionPoint.CONSTANT, target = "1"), require = 1)
        fun one(value: Int) = value + 1

        @Redirect(at = At(InjectionPoint.CONSTANT, target = "2.5"), require = 1)
        fun limit(value: Double, offset: Double) = value + offset

        @Redirect(at = At(InjectionPoint.CONSTANT, target = "5000000000"), require = 1)
        fun limit(value: Long, offset: Long, factor: Double, id: CharSequence) = value + (offset * factor).toLong() + id.length
    }

    @AsmMixin(OWNER)
    object Conditions {
        @WrapWithCondition(at = At(InjectionPoint.CONSTANT, target = "true"), require = 1)
        fun enabled(value: Boolean, permission: Int) = value && permission > 0

        @WrapWithCondition(at = At(InjectionPoint.CONSTANT), require = 1)
        fun limit(value: Long, offset: Long, factor: Double) = value > offset && factor > 0

        @WrapWithCondition(at = At(InjectionPoint.CONSTANT, target = "label"), require = 1)
        fun label(value: CharSequence, id: CharSequence) = value.isNotEmpty() && id == "show"
    }

    @AsmMixin(OWNER, priority = 500)
    object ChangeNumbers {
        @ModifyConstant(constant = "1", require = 1, allow = 1)
        fun one(value: Int) = value + 3

        @ModifyConstant(constant = "2.5", require = 1, allow = 1)
        fun limit(value: Double) = value + 1.0
    }

    @AsmMixin(OWNER, priority = 500)
    object ChangeText {
        @ModifyConstant(constant = "true", require = 1, allow = 1)
        fun enabled(value: String) = if (value == "true") "yes" else "no"
    }

    @AsmMixin(OWNER, priority = 1500)
    object WrapDescription {
        @WrapOperation(method = DESCRIBE, at = At(InjectionPoint.CONSTANT, target = "java.lang.String"), require = 1, allow = 1)
        fun wrap(value: String, original: Operation<String>) = "wrapped:" + original.call().also { check(it == value) }
    }

    @AsmMixin(OWNER, priority = 500)
    object ChangeClassLiteral {
        @ModifyConstant(method = DESCRIBE, constant = "java.lang.String", require = 1, allow = 1)
        fun change(value: Class<*>): Class<*> {
            check(value == String::class.java)
            return Int::class.javaObjectType
        }
    }

    @AsmMixin(OWNER, priority = 500)
    object ChangeOnlyClass {
        @ModifyExpressionValue(at = At(InjectionPoint.CONSTANT, target = "java.lang.String"), require = 1, allow = 1)
        fun enabled(value: Class<*>): Class<*> {
            check(value == String::class.java)
            return Int::class.javaObjectType
        }
    }

    @AsmMixin(OWNER, priority = 1500)
    object WrapBoundary {
        @WrapOperation(at = At(InjectionPoint.CONSTANT, target = "wrap"), require = 1)
        fun boundary(value: String, original: Operation<String>) = "[" + original.call().also { check(it == value) } + "]"
    }

    @AsmMixin(OWNER, priority = 500)
    object SliceAfterClass {
        @ModifyConstant(
            constant = "7", slice = Slice(from = At(InjectionPoint.CONSTANT, target = "java.lang.String")), require = 1, allow = 1,
        )
        fun boundary(value: Int) = value + 1
    }

    @AsmMixin(OWNER, priority = 1500)
    object WrapCast {
        @WrapOperation(at = At(InjectionPoint.CAST, target = "java/lang/String"), require = 1)
        fun castMarker(value: Any, original: Operation<String>) = "[" + original.call(value) + "]"
    }

    @AsmMixin(OWNER, priority = 500)
    object ChangeCastMarkers {
        @ModifyConstant(constant = "java.lang.String", require = 1, allow = 1)
        fun castMarker(value: Class<*>) = Int::class.javaObjectType.also { check(value == String::class.java) }

        @ModifyConstant(constant = "<checkcast>", require = 1, allow = 1)
        fun castMarker(value: String) = value.replace("<checkcast>", "-")
    }

    @AsmMixin(OWNER, priority = 1500)
    object WrapField {
        @WrapOperation(at = At(InjectionPoint.FIELD, target = "token:Ljava/lang/String;"), require = 1)
        fun fieldMarker(original: Operation<String>) = "[" + original.call() + "]"
    }

    @AsmMixin(OWNER, priority = 500)
    object ChangeFieldMarkers {
        @ModifyConstant(constant = "token", require = 1, allow = 1)
        fun fieldMarker(value: String) = value.replace("token", "-")

        @ModifyConstant(constant = "true", require = 1, allow = 1)
        fun fieldMarker(value: Boolean) = !value
    }

    @AsmMixin(OWNER, priority = 1500)
    object BoundArguments {
        @JvmStatic
        @AsmInject(method = "marked(Ljava/lang/String;)Ljava/lang/String;", require = 1)
        fun observe(@AllArguments args: Array<Any?>, @Origin signature: String) {
            check(args.single() == "id")
            check(signature.endsWith(".marked(Ljava/lang/String;)Ljava/lang/String;"))
        }
    }

    @AsmMixin(OWNER, priority = 1500)
    object ModifyMarkedArguments {
        @ModifyArgs(at = At(InjectionPoint.INVOKE, target = APPEND), require = 1)
        fun marked(args: Args) { args[0] = args.get<String>(0).uppercase() }
    }

    @AsmMixin(OWNER, priority = 500)
    object ChangeMarkedNumbers {
        @ModifyConstant(require = 2, allow = 2)
        fun marked(value: Int) = value + 2
    }

    @AsmMixin(OWNER, priority = 1500)
    object WrapBranch {
        @WrapOperation(at = At(InjectionPoint.JUMP), require = 1)
        fun branch(value: Boolean, original: Operation<Boolean>) = original.call(value)
    }

    @AsmMixin(OWNER, priority = 1500)
    object RedirectBranch {
        @Redirect(at = At(InjectionPoint.JUMP), require = 1)
        fun branch(value: Boolean) = value
    }

    @AsmMixin(OWNER, priority = 1500)
    object ModifyBranch {
        @ModifyExpressionValue(at = At(InjectionPoint.JUMP), require = 1)
        fun branch(value: Boolean) = value
    }

    @AsmMixin(OWNER, priority = 1500)
    object ConditionalBranch {
        @WrapWithCondition(at = At(InjectionPoint.JUMP), require = 1)
        fun branch(value: Boolean) = value
    }

    @AsmMixin(OWNER, priority = 1500)
    object Callbacks {
        @JvmStatic @AsmInject(method = "branch(Z)I", cancellable = true, require = 1)
        fun cancel(callback: CallbackInfo, left: Boolean) {
            check(callback.isCancellable())
            if (left) callback.cancel()
        }

        @JvmStatic @AsmInject(method = MISSING, require = 1)
        fun observe(callback: CallbackInfo) { check(callback.getReturnValue<Any>() == null) }

        @JvmStatic @AsmInject(method = "disabled()Ljava/lang/String;", require = 1)
        fun flag(callback: CallbackInfo) { check(!callback.isCancellable()) }
    }

    @AsmMixin(OWNER, priority = 500)
    object EnableFlag {
        @ModifyExpressionValue(at = At(InjectionPoint.CONSTANT, target = "false"), require = 1, allow = 1)
        fun disabled(value: Boolean) = !value
    }

    @AsmMixin(OWNER, priority = 1500)
    object SuppressOne {
        @WrapWithCondition(at = At(InjectionPoint.CONSTANT, target = "1"), require = 1)
        fun branch(value: Int) = value == 0
    }

    @AsmMixin(OWNER, priority = 500)
    object ChangeBranchValues {
        @ModifyConstant(require = 2, allow = 2)
        fun branch(value: Int) = value + 10
    }

    @AsmMixin(OWNER, priority = 1500)
    object Receiver {
        @ModifyReceiver(at = At(InjectionPoint.INVOKE, target = APPEND, args = ["ldc=item"]), require = 1, allow = 1)
        fun format(receiver: CharSequence, prefix: CharSequence): Any = StringBuilder("[$prefix]").append(receiver)
    }

    @AsmMixin(OWNER, priority = 500)
    object Arguments {
        @ModifyArgs(at = At(InjectionPoint.INVOKE, target = APPEND), ordinal = 1, require = 1)
        fun format(args: Args, prefix: CharSequence, count: Long) {
            check(count == 5_000_000_000L)
            args[0] = args.get<String>(0) + ":" + prefix
        }
    }

    @AsmMixin(OWNER)
    object RedirectCall {
        @Redirect(at = At(InjectionPoint.INVOKE, target = APPEND), ordinal = 1, require = 1, allow = 1)
        fun format(receiver: StringBuilder, value: String, prefix: CharSequence): StringBuilder =
            receiver.append(value).append(':').append(prefix)
    }

    companion object {
        private const val OWNER = "kim/der/relaycn/asm/fixture/ConstantSelectionTarget"
        private const val MISSING = "missing()Ljava/lang/String;"
        private const val DESCRIBE = "describe()Ljava/lang/String;"
        private const val MIXED = "mixed()Ljava/lang/String;"
        private const val RETRY = "retry(Z)Ljava/lang/String;"
        private const val APPEND = "java/lang/StringBuilder.append(Ljava/lang/String;)Ljava/lang/StringBuilder;"

        @JvmStatic fun textMixins() = listOf(ModifyText::class.java, WrapText::class.java)
        @JvmStatic fun booleanMixins() = listOf(
            ModifyFlag::class.java, WrapFlag::class.java, ExpressionFlag::class.java, RedirectFlag::class.java,
        )
    }
}
