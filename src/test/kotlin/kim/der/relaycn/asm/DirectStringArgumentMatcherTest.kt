/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.ModifyExpressionValue
import kim.der.relaycn.asm.injector.impl.ModifyArgInjector
import kim.der.relaycn.asm.injector.util.DirectStringArgumentMatcher
import kim.der.relaycn.asm.support.TestBytecode
import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.analysis.AnalyzerException

class DirectStringArgumentMatcherTest {
    @AsmMixin("JoinedStringTarget")
    object FirstLiteral {
        @JvmStatic
        @ModifyExpressionValue(
            method = "run(ZLjava/lang/String;)Ljava/lang/String;",
            at = At(InjectionPoint.INVOKE, target = "java/lang/String.valueOf(Ljava/lang/Object;)Ljava/lang/String;", args = ["ldc=match"]),
            ordinal = 0,
            require = 1,
        )
        fun change(value: String): String = "[$value]"
    }

    enum class OtherSource { DIFFERENT, LOCAL, RESULT, SAME, EXCEPTION }

    @ParameterizedTest
    @EnumSource(OtherSource::class)
    fun ordinalCountsOnlyArgumentsFixedAcrossEveryIncomingPath(other: OtherSource) {
        val registry = MixinRegistry()
        registry.register(FirstLiteral::class.java)
        val bytes = AsmProcessor(registry).transform("JoinedStringTarget", joinedTarget(other), TestMixins.source(javaClass))
        val run = TestReflection.method(TestBytecode.verifyAndLoad(bytes), "run(ZLjava/lang/String;)Ljava/lang/String;")
        if (other == OtherSource.SAME) {
            assertEquals("[match]match", run.invoke(null, false, "local"))
            assertEquals("[match]match", run.invoke(null, true, "local"))
        } else {
            val text = when (other) {
                OtherSource.LOCAL -> "local"
                OtherSource.EXCEPTION -> "java.lang.IllegalStateException"
                else -> "other"
            }
            assertEquals("${text}[match]", run.invoke(null, false, "local"))
            assertEquals("match[match]", run.invoke(null, true, "local"))
        }
    }

    // 固定生成两个分支共用的调用点，避免编译器将相同的字面量折叠或把调用拆入两侧。
    private fun joinedTarget(other: OtherSource): ByteArray {
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "JoinedStringTarget", null, "java/lang/Object", null)
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "run", "(ZLjava/lang/String;)Ljava/lang/String;", null, null).apply {
            val alternate = Label()
            val join = Label()
            visitCode()
            if (other == OtherSource.EXCEPTION) {
                visitTryCatchBlock(alternate, join, join, "java/lang/IllegalStateException")
            }
            visitVarInsn(Opcodes.ILOAD, 0)
            visitJumpInsn(Opcodes.IFEQ, alternate)
            visitLdcInsn("match")
            visitJumpInsn(Opcodes.GOTO, join)
            visitLabel(alternate)
            when (other) {
                OtherSource.SAME -> visitLdcInsn("match")
                OtherSource.DIFFERENT -> visitLdcInsn("other")
                OtherSource.LOCAL -> visitVarInsn(Opcodes.ALOAD, 1)
                OtherSource.EXCEPTION -> {
                    visitTypeInsn(Opcodes.NEW, "java/lang/IllegalStateException")
                    visitInsn(Opcodes.DUP)
                    visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/IllegalStateException", "<init>", "()V", false)
                    visitInsn(Opcodes.ATHROW)
                }
                OtherSource.RESULT -> {
                    visitLdcInsn(" other ")
                    visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "trim", "()Ljava/lang/String;", false)
                }
            }
            visitLabel(join)
            visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/String", "valueOf", "(Ljava/lang/Object;)Ljava/lang/String;", false)
            visitLdcInsn("match")
            visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/String", "valueOf", "(Ljava/lang/Object;)Ljava/lang/String;", false)
            visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false)
            visitInsn(Opcodes.ARETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun injector(filter: String = "string=match"): ModifyArgInjector {
        val type = FirstLiteral::class.java
        return ModifyArgInjector(
            TestMixins.method(type, "change(Ljava/lang/String;)Ljava/lang/String;"),
            TestMixins.info(type, listOf("JoinedStringTarget")),
            TestMixins.hierarchy(type),
            0,
            At(InjectionPoint.INVOKE, target = "java/lang/String.concat(Ljava/lang/String;)Ljava/lang/String;", args = arrayOf(filter)),
        )
    }

    @Test
    fun absentCandidatePreservesMaxs() {
        val method = MethodNode(Opcodes.ACC_STATIC, "run", "()V", null, null)
        method.visitInsn(Opcodes.RETURN)
        method.visitMaxs(4, 2)
        assertEquals(0, injector().injectCount(method))
        assertEquals(4, method.maxStack)
        assertEquals(2, method.maxLocals)
    }

    @Test
    fun absentCandidateStillValidatesFilterSyntax() {
        val method = MethodNode(Opcodes.ACC_STATIC, "run", "()V", null, null)
        method.visitInsn(Opcodes.RETURN)
        assertThrows(IllegalArgumentException::class.java) { injector("bad=match").injectCount(method) }
        val info = TestMixins.info(FirstLiteral::class.java, emptyList())
        assertThrows(IllegalArgumentException::class.java) {
            DirectStringArgumentMatcher.optional(info, method, arrayOf("ldc=a", "string=b"), "@ModifyArg")
        }
    }

    @Test
    fun twoMatchesUseOriginalIndicesAfterFirstInsertionAndSkipDeadCode() {
        val method = MethodNode(Opcodes.ACC_STATIC, "run", "()V", null, null)
        repeat(3) { index ->
            if (index == 2) method.visitInsn(Opcodes.RETURN)
            method.visitLdcInsn("base")
            method.visitLdcInsn("match")
            method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false)
            method.visitInsn(Opcodes.POP)
        }
        method.visitInsn(Opcodes.RETURN)
        assertEquals(2, injector().injectCount(method))
    }

    @Test
    fun dynamicCallsMatchOnlyStackArgumentsAndIgnoreBootstrapConstants() {
        val bootstrap = Handle(
            Opcodes.H_INVOKESTATIC, "java/lang/invoke/StringConcatFactory", "makeConcatWithConstants",
            "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;" +
                "Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;", false,
        )
        val method = MethodNode(Opcodes.ACC_STATIC, "run", "()V", null, null)
        method.visitInvokeDynamicInsn("makeConcatWithConstants", "()Ljava/lang/String;", bootstrap, "match")
        method.visitInsn(Opcodes.POP)
        for (argument in listOf("other", "match")) {
            method.visitLdcInsn(argument)
            method.visitInvokeDynamicInsn("makeConcatWithConstants", "(Ljava/lang/String;)Ljava/lang/String;", bootstrap, "\u0001")
            method.visitInsn(Opcodes.POP)
        }
        method.visitInsn(Opcodes.RETURN)
        val filter = DirectStringArgumentMatcher.required(
            TestMixins.info(FirstLiteral::class.java, emptyList()), method, arrayOf("string=match"), "@ModifyArg",
        )
        val instructions = method.instructions.toArray()
        assertEquals(listOf(6), instructions.indices.filter { filter.matches(it, instructions[it]) })
    }

    @Test
    fun invalidCandidateKeepsAnalyzerFailureAndTargetSignature() {
        val method = MethodNode(Opcodes.ACC_STATIC, "run", "()V", null, null)
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false)
        method.visitInsn(Opcodes.RETURN)
        val error = assertThrows(IllegalStateException::class.java) { injector().injectCount(method) }
        assertEquals("@ModifyArg(INVOKE) cannot analyze target method run()V", error.message)
        assertInstanceOf(AnalyzerException::class.java, error.cause)
    }
}
