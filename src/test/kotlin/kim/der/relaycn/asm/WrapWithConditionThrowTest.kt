package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Slice
import kim.der.relaycn.asm.api.annotation.WrapWithCondition
import kim.der.relaycn.asm.injector.AsmInjectorFactory
import kim.der.relaycn.asm.support.TestBytecode
import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.transformer.AsmProcessor
import kim.der.relaycn.asm.transformer.AsmTransformException
import kim.der.relaycn.asm.utils.transformer.ClassFileSource
import kim.der.relaycn.asm.utils.transformer.ClassHierarchy
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.analysis.AnalyzerException
import java.lang.reflect.InvocationTargetException
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame

private const val THROW_FIXTURE = "kim/der/relaycn/asm/WrapWithConditionThrowTest\$"
private const val CHOOSE = "choose(ZLjava/lang/Throwable;)Ljava/lang/String;"
private const val FAIL = "fail(Ljava/lang/Throwable;)Ljava/lang/String;"
private const val EITHER = "either(ZLjava/lang/Throwable;Ljava/lang/Throwable;)V"
private const val RANGE = "range(I)Ljava/lang/String;"
private const val STATE = "java.lang.IllegalStateException"

@Suppress("UNUSED_PARAMETER")
class WrapWithConditionThrowTest {
    open class ExceptionSource {
        fun problem(): Throwable = IllegalStateException("factory")
    }

    class Branch : ExceptionSource() {
        fun choose(allow: Boolean, failure: Throwable?): String {
            if (failure != null) {
                throw failure
            }
            return "after"
        }

        fun range(index: Int): String {
            if (index < 0) throw IllegalStateException("before")
            if (index == 0) throw IllegalStateException("inside")
            if (index == 1) throw IllegalStateException("also inside")
            if (index == 2) return "end"
            throw IllegalStateException("last")
        }

        fun fromFactory(index: Int): String {
            if (index == 0) throw super.problem()
            if (index == 1) throw problem()
            if (index == 2) throw IllegalStateException("direct")
            return "after"
        }
    }

    class Terminal {
        fun fail(failure: Throwable): String = throw failure

        fun either(useFirst: Boolean, first: Throwable, last: Throwable) {
            if (useFirst) throw first
            throw last
        }
    }

    @AsmMixin(THROW_FIXTURE + "Terminal")
    object TerminalFilter {
        @JvmStatic
        @WrapWithCondition(method = FAIL, at = At(InjectionPoint.THROW), require = 1)
        fun keep(thrown: Throwable): Boolean = false
    }

    @AsmMixin(THROW_FIXTURE + "Terminal")
    object FirstOnly {
        @JvmStatic
        @WrapWithCondition(method = EITHER, at = At(InjectionPoint.THROW), ordinal = 0, require = 1, allow = 1)
        fun keep(thrown: Throwable): Boolean = false
    }

    @AsmMixin(THROW_FIXTURE + "Branch")
    object SliceFilter {
        @JvmStatic
        @WrapWithCondition(
            method = RANGE,
            at = At(InjectionPoint.THROW, target = STATE),
            slice = Slice(
                from = At(InjectionPoint.CONSTANT, target = "inside"),
                to = At(InjectionPoint.CONSTANT, target = "end"),
            ),
            require = 2,
            allow = 2,
        )
        fun keep(thrown: Throwable): Boolean = false
    }

    object Handlers {
        fun wrongReturn(thrown: Throwable) = 0
        fun noThrowable() = false
        fun wrongThrowable(value: Int) = false
        fun tooMany(thrown: Throwable, index: Int, extra: Int) = false
        fun wrongPrefix(thrown: Throwable, index: Long) = false
        fun acceptsParent(thrown: java.io.Serializable) = false
    }

    object StaticBranch {
        @JvmStatic
        fun choose(fail: Boolean): String {
            if (fail) throw IllegalStateException("original")
            return "after"
        }
    }

    @AsmMixin(THROW_FIXTURE + "Branch")
    object Filter {
        @JvmStatic
        @WrapWithCondition(
            method = CHOOSE,
            at = At(InjectionPoint.THROW),
            require = 1,
            allow = 1,
        )
        fun shouldThrow(thrown: Throwable, allow: Boolean, original: Throwable): Boolean {
            check(thrown === original)
            return allow
        }
    }

    private fun readNode(type: Class<*>): ClassNode = ClassNode().also {
        ClassReader(TestMixins.bytes(type)).accept(it, 0)
    }

    private fun verifyNode(node: ClassNode): Class<*> {
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        node.accept(writer)
        return TestBytecode.verifyAndLoad(writer.toByteArray())
    }

    private fun transform(target: Class<*>, mixin: Class<*>, bytes: ByteArray = TestMixins.bytes(target)): ByteArray {
        val registry = MixinRegistry()
        registry.register(mixin)
        return AsmProcessor(registry).transform(Type.getInternalName(target), bytes, TestMixins.source(target))
    }

    @Test
    fun inferredThrowCanFallThroughOrRethrowTheSameException() {
        val bytes = transform(Branch::class.java, Filter::class.java)
        val instance = TestReflection.newInstance(TestBytecode.verifyAndLoad(bytes))
        val failure = IllegalStateException("original")
        assertEquals("after", TestReflection.invoke(instance, CHOOSE, false, failure))
        assertEquals("after", TestReflection.invoke(instance, CHOOSE, true, null))
        val thrown = assertFailsWith<InvocationTargetException> { TestReflection.invoke(instance, CHOOSE, true, failure) }
        assertSame(failure, thrown.cause)
    }

    @Test
    fun ordinalCanExcludeTheTerminalThrow() {
        val bytes = transform(Terminal::class.java, FirstOnly::class.java)
        val instance = TestReflection.newInstance(TestBytecode.verifyAndLoad(bytes))
        val last = IllegalStateException("last")
        val thrown = assertFailsWith<InvocationTargetException> {
            TestReflection.invoke(instance, EITHER, true, IllegalArgumentException("first"), last)
        }
        assertSame(last, thrown.cause)
    }

    @Test
    fun sliceLeavesThrowsOutsideBothBoundariesUntouched() {
        val bytes = transform(Branch::class.java, SliceFilter::class.java)
        val instance = TestReflection.newInstance(TestBytecode.verifyAndLoad(bytes))
        assertEquals("end", TestReflection.invoke(instance, RANGE, 2))
        for ((index, expected) in listOf(-1 to "before", 0 to "last", 1 to "last", 3 to "last")) {
            val thrown = assertFailsWith<InvocationTargetException> { TestReflection.invoke(instance, RANGE, index) }
            assertEquals(expected, assertIs<IllegalStateException>(thrown.cause).message)
        }
    }

    @Test
    fun incompatibleSignaturesAreIgnoredOnlyForInferredTargets() {
        val node = readNode(Branch::class.java)
        val method = node.methods.single { it.name + it.desc == RANGE }
        val original = method.instructions.toArray().toList()
        val info = TestMixins.info(Handlers::class.java, listOf(node.name))
        val hierarchy = TestMixins.hierarchy(javaClass)
        val cases = mapOf(
            "wrongReturn" to "must return boolean",
            "noThrowable" to "must receive original throwable",
            "wrongThrowable" to "parameter #0 mismatch",
            "tooMany" to "has only 1",
            "wrongPrefix" to "target parameter #0 mismatch",
        )
        for ((name, message) in cases) {
            val handler = info.asmClass.methods.single { it.name == name }
            fun inject(type: String) = AsmInjectorFactory.createWrapWithConditionInjector(
                handler, info, hierarchy, At(InjectionPoint.THROW, target = type),
            ).injectCount(method)
            assertEquals(0, inject(""), name)
            val failure = assertFailsWith<IllegalArgumentException>(name) { inject(STATE) }
            assertContains(failure.message.orEmpty(), message)
            assertEquals(original, method.instructions.toArray().toList(), name)
        }
    }

    @Test
    fun inferredHandlerDoesNotHideMissingClassfiles() {
        val node = readNode(Branch::class.java)
        val info = TestMixins.info(Handlers::class.java, listOf(node.name))
        val injector = AsmInjectorFactory.createWrapWithConditionInjector(
            info.asmClass.methods.single { it.name == "acceptsParent" }, info,
            ClassHierarchy(ClassFileSource { null }, node), At(InjectionPoint.THROW),
        )
        val failure = assertFailsWith<IllegalStateException> {
            injector.injectCount(node.methods.single { it.name + it.desc == RANGE })
        }
        assertContains(failure.message.orEmpty(), "java/lang/Throwable")
    }

    @Test
    fun directFactoryRequiresAnUnambiguousOwnerOnlyForMatchedInstanceMethods() {
        val node = readNode(Branch::class.java)
        val method = node.methods.single { it.name + it.desc == CHOOSE }
        val original = method.instructions.toArray().toList()
        val info = TestMixins.info(FirstOnly::class.java, emptyList())
        val handler = info.asmClass.methods.single { it.name == "keep" }
        val hierarchy = TestMixins.hierarchy(javaClass)
        fun injector(targets: List<String>, type: String = "") =
            AsmInjectorFactory.createWrapWithConditionInjector(
                handler, info.copy(targets = targets), hierarchy, At(InjectionPoint.THROW, target = type),
            )

        assertEquals(0, injector(emptyList(), STATE).injectCount(method))
        val noOwner = injector(emptyList())
        val failure = assertFailsWith<IllegalArgumentException> { noOwner.injectCount(method) }
        assertContains(failure.message.orEmpty(), CHOOSE)
        assertEquals(original, method.instructions.toArray().toList())
        assertEquals(1, injector(listOf(node.name)).injectCount(method))
        val instance = TestReflection.newInstance(verifyNode(node))
        assertEquals("after", TestReflection.invoke(instance, CHOOSE, true, IllegalStateException()))
    }

    @Test
    fun staticMethodDoesNotNeedAnOwnerForVerification() {
        val info = TestMixins.info(FirstOnly::class.java, emptyList())
        val noOwner = AsmInjectorFactory.createWrapWithConditionInjector(
            info.asmClass.methods.single { it.name == "keep" }, info, TestMixins.hierarchy(javaClass),
            At(InjectionPoint.THROW),
        )
        val staticNode = readNode(StaticBranch::class.java)
        assertEquals(1, noOwner.injectCount(staticNode.methods.single { it.name == "choose" }))
        val choose = TestReflection.method(verifyNode(staticNode), "choose(Z)Ljava/lang/String;")
        assertEquals("after", choose.invoke(null, true))
    }

    @Test
    fun pathMatchedOwnerFiltersOutFactoryResultsIncludingSuperCalls() {
        val node = readNode(Branch::class.java)
        val registry = MixinRegistry()
        registry.registerWithPathMatcher(FirstOnly::class.java) { it == node.name }
        val info = registry.getForTarget(node.name).single()
        val injector = AsmInjectorFactory.createWrapWithConditionInjector(
            info.asmClass.methods.single { it.name == "keep" }, info, TestMixins.hierarchy(javaClass),
            At(InjectionPoint.THROW, target = STATE),
        )
        val signature = "fromFactory(I)Ljava/lang/String;"
        assertEquals(1, injector.injectCount(node.methods.single { it.name + it.desc == signature }))
        val instance = TestReflection.newInstance(verifyNode(node))
        assertEquals("after", TestReflection.invoke(instance, signature, 2))
        for (index in 0..1) {
            val thrown = assertFailsWith<InvocationTargetException> { TestReflection.invoke(instance, signature, index) }
            assertEquals("factory", assertIs<IllegalStateException>(thrown.cause).message)
        }
    }

    @Test
    fun rejectsSkippingTheLastInstructionDuringTransformation() {
        val failure = assertFailsWith<AsmTransformException> {
            transform(Terminal::class.java, TerminalFilter::class.java)
        }
        val cause = assertIs<IllegalArgumentException>(failure.cause)
        assertIs<AnalyzerException>(cause.cause)
        assertContains(cause.message.orEmpty(), "cannot skip ATHROW")
        assertContains(cause.message.orEmpty(), FAIL)
    }

    @Test
    fun rejectsFallThroughIntoABranchThatNeedsAnOperand() {
        // 固定 Kotlin 可空判断的 DUP / IFNULL 形态，避免依赖编译器是否保留这项优化。
        assertInvalidContinuation {
            val missing = Label()
            visitVarInsn(Opcodes.ALOAD, 2)
            visitInsn(Opcodes.DUP)
            visitJumpInsn(Opcodes.IFNULL, missing)
            visitInsn(Opcodes.ATHROW)
            visitLabel(missing)
            visitInsn(Opcodes.POP)
        }
    }

    @Test
    fun rejectsFallThroughWhenTheNextThrowWouldReceiveAString() {
        // 原路径允许在抛出前复用槽 3。跳过 ATHROW 后，String 和 Throwable 会合流为 Object。
        assertInvalidContinuation {
            val last = Label()
            visitVarInsn(Opcodes.ILOAD, 1)
            visitJumpInsn(Opcodes.IFEQ, last)
            visitLdcInsn("not a throwable")
            visitVarInsn(Opcodes.ASTORE, 3)
            visitVarInsn(Opcodes.ALOAD, 2)
            visitInsn(Opcodes.ATHROW)
            visitLabel(last)
        }
    }

    private fun assertInvalidContinuation(firstBranch: MethodVisitor.() -> Unit) {
        val target = Terminal::class.java
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, Type.getInternalName(target), null, "java/lang/Object", null)
        writer.visitMethod(Opcodes.ACC_PUBLIC, "either", EITHER.substringAfter("either"), null, null).apply {
            visitCode()
            firstBranch()
            visitVarInsn(Opcodes.ALOAD, 3)
            visitInsn(Opcodes.ATHROW)
            visitMaxs(0, 0)
            visitEnd()
        }
        writer.visitEnd()
        val original = writer.toByteArray()
        TestReflection.method(TestBytecode.verifyAndLoad(original), EITHER)
        val failure = assertFailsWith<AsmTransformException> { transform(target, FirstOnly::class.java, original) }
        val cause = assertIs<IllegalArgumentException>(failure.cause)
        assertIs<AnalyzerException>(cause.cause)
        assertContains(cause.message.orEmpty(), EITHER)
    }
}
