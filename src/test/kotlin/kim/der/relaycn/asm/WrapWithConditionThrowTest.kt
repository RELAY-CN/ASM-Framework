package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.WrapWithCondition
import kim.der.relaycn.asm.support.TestBytecode
import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.transformer.AsmProcessor
import kim.der.relaycn.asm.transformer.AsmTransformException
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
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

@Suppress("UNUSED_PARAMETER")
class WrapWithConditionThrowTest {
    class Branch {
        fun choose(allow: Boolean, failure: Throwable?): String {
            if (failure != null) {
                throw failure
            }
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
        val target = Terminal::class.java
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, Type.getInternalName(target), null, "java/lang/Object", null)
        writer.visitMethod(Opcodes.ACC_PUBLIC, "either", EITHER.substringAfter("either"), null, null).apply {
            val missing = Label()
            visitCode()
            visitVarInsn(Opcodes.ALOAD, 2)
            visitInsn(Opcodes.DUP)
            visitJumpInsn(Opcodes.IFNULL, missing)
            visitInsn(Opcodes.ATHROW)
            visitLabel(missing)
            visitInsn(Opcodes.POP)
            visitVarInsn(Opcodes.ALOAD, 3)
            visitInsn(Opcodes.ATHROW)
            visitMaxs(0, 0)
            visitEnd()
        }
        writer.visitEnd()
        val original = writer.toByteArray()
        TestBytecode.verifyAndLoad(original)
        val failure = assertFailsWith<AsmTransformException> { transform(target, FirstOnly::class.java, original) }
        val cause = assertIs<IllegalArgumentException>(failure.cause)
        assertIs<AnalyzerException>(cause.cause)
        assertContains(cause.message.orEmpty(), EITHER)
    }
}
