/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm

import kim.der.relaycn.asm.support.TestMixins

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.support.TestBytecode
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode

/** 不用耗时阈值判断性能：多返回点只能申请一组临时槽，且 catch 返回必须重新写入。 */
class ReturnSlotReuseTest {
    @BeforeEach @AfterEach
    fun reset() { AsmRegistry.clear(); throwOnce = false }

    @ParameterizedTest
    @ValueSource(classes = [ReturnMixin::class, TailMixin::class])
    fun reusesWideReturnAndCallbackSlotsAcrossBranchesAndCaughtHandlerFailure(mixin: Class<*>) {
        val original = targetBytes()
        TestMixins.register(mixin)
        val bytes = AsmProcessor().transform(TARGET, original, TestMixins.source(javaClass))
        val type = TestBytecode.verifyAndLoad(bytes)
        val method = TestReflection.method(type, "run(I)J")
        repeat(64) { assertEquals(it.toLong() + 1, method.invoke(null, it)) }
        throwOnce = true
        assertEquals(1009L, method.invoke(null, 0), "handler 抛错后，catch 的返回不能读到旧回调或覆盖业务槽")
        fun locals(input: ByteArray) = ClassNode().also { ClassReader(input).accept(it, 0) }.methods.single().maxLocals
        assertEquals(locals(original) + 3, locals(bytes), "long 两槽加 CallbackInfo 一槽，不随 RETURN 数量增长")
    }

    private fun targetBytes(): ByteArray = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS).apply {
        visit(Opcodes.V11, Opcodes.ACC_PUBLIC, TARGET, null, "java/lang/Object", null)
        visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "run", "(I)J", null, null).apply {
            visitCode()
            visitIntInsn(Opcodes.BIPUSH, 7)
            visitVarInsn(Opcodes.ISTORE, 10)
            visitLdcInsn(1000L)
            visitVarInsn(Opcodes.LSTORE, 20)
            val start = Label()
            val end = Label()
            val handler = Label()
            visitTryCatchBlock(start, end, handler, "java/lang/IllegalStateException")
            visitLabel(start)
            val exits = Array(64) { Label() }
            visitVarInsn(Opcodes.ILOAD, 0)
            visitTableSwitchInsn(0, 63, exits[0], *exits)
            exits.forEachIndexed { index, label ->
                visitLabel(label)
                visitLdcInsn(index.toLong())
                visitInsn(Opcodes.LRETURN)
            }
            visitLabel(end)
            visitLabel(handler)
            visitVarInsn(Opcodes.ASTORE, 22)
            visitIincInsn(10, 1)
            visitVarInsn(Opcodes.LLOAD, 20)
            visitVarInsn(Opcodes.ILOAD, 10)
            visitInsn(Opcodes.I2L)
            visitInsn(Opcodes.LADD)
            visitInsn(Opcodes.LRETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        visitEnd()
    }.toByteArray()

    companion object {
        private const val TARGET = "kim/der/relaycn/asm/fixture/ReturnSlotsTarget"
        private var throwOnce = false

        private fun change(callback: CallbackInfo) {
            if (throwOnce) {
                throwOnce = false
                throw IllegalStateException("enter original catch")
            }
            callback.setReturnValue(checkNotNull(callback.getReturnValue<Long>()) + 1)
        }
    }

    @AsmMixin(TARGET)
    object ReturnMixin {
        @JvmStatic @AsmInject(method = "run(I)J", target = InjectionPoint.RETURN)
        fun returned(callback: CallbackInfo) = change(callback)
    }

    @AsmMixin(TARGET)
    object TailMixin {
        @JvmStatic @AsmInject(method = "run(I)J", target = InjectionPoint.TAIL)
        fun returned(callback: CallbackInfo) = change(callback)
    }
}
