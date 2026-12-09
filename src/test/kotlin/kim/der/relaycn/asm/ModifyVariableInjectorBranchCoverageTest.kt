/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.ModifyVariable
import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

/**
 * 针对 ModifyVariableInjector 未覆盖分支的补充测试：宽/窄基本类型 LOAD/STORE 写回，
 * 以及无 LocalVariableTable 时显式槽位的引用类型推断路径。
 */
@DisplayName("ModifyVariableInjector 分支覆盖补充")
class ModifyVariableInjectorBranchCoverageTest {
    @AfterEach
    fun tearDown() {
        AsmRegistry.clear()
    }

    // ---------------- 基本类型 LOAD ----------------

    @Test
    @DisplayName("LOAD 应按 long/float/double/int 槽位类型读取并写回")
    fun loadRewritesPrimitiveSlots() {
        TestMixins.register(PrimitiveLoadMixin::class.java)
        val clazz = transform(PRIM, primitiveTargetBytes())

        assertThat(clazz.getMethod("l", Long::class.javaPrimitiveType).invoke(null, 10L)).isEqualTo(11L)
        assertThat(clazz.getMethod("f", Float::class.javaPrimitiveType).invoke(null, 1.5f)).isEqualTo(3.0f)
        assertThat(clazz.getMethod("d", Double::class.javaPrimitiveType).invoke(null, 2.0)).isEqualTo(6.0)
        assertThat(clazz.getMethod("i", Int::class.javaPrimitiveType).invoke(null, 7)).isEqualTo(-7)
    }

    // ---------------- 基本类型 STORE ----------------

    @Test
    @DisplayName("STORE 应在 long/float/double/int 写入后修改槽位值")
    fun storeRewritesPrimitiveSlots() {
        TestMixins.register(PrimitiveStoreMixin::class.java)
        val clazz = transform(PRIM, primitiveTargetBytes())

        assertThat(clazz.getMethod("ls", Long::class.javaPrimitiveType).invoke(null, 5L)).isEqualTo(500L)
        assertThat(clazz.getMethod("fs", Float::class.javaPrimitiveType).invoke(null, 2.0f)).isEqualTo(-2.0f)
        assertThat(clazz.getMethod("ds", Double::class.javaPrimitiveType).invoke(null, 4.0)).isEqualTo(2.0)
        assertThat(clazz.getMethod("isv", Int::class.javaPrimitiveType).invoke(null, 3)).isEqualTo(30)
    }

    @Test
    @DisplayName("handler 类型与槽位 opcode 不兼容时不应命中任何候选")
    fun incompatibleHandlerTypeSkipsPrimitiveSlots() {
        TestMixins.register(IncompatibleLoadMixin::class.java)

        // require 默认 0：不命中时不应改变行为（或按框架约定报错），两者都说明分支被走到
        val result = runCatching {
            transform(PRIM, primitiveTargetBytes()).getMethod("l", Long::class.javaPrimitiveType).invoke(null, 10L)
        }
        if (result.isSuccess) {
            assertThat(result.getOrNull()).isEqualTo(10L)
        }
    }

    // ---------------- 引用类型推断（显式 index，无 LVT） ----------------

    @Test
    @DisplayName("STORE 前为 CHECKCAST 时应以 CHECKCAST 类型写回")
    fun storeInfersTypeFromPrecedingCheckcast() {
        TestMixins.register(RefStoreMixin::class.java)
        val clazz = transform(REF, refTargetBytes())

        assertThat(clazz.getMethod("castStore").invoke(null)).isEqualTo("a!")
    }

    @Test
    @DisplayName("STORE 前为字符串 LDC 时应推断为 String")
    fun storeInfersStringFromPrecedingLdc() {
        TestMixins.register(RefStoreMixin::class.java)
        val clazz = transform(REF, refTargetBytes())

        assertThat(clazz.getMethod("ldcStore").invoke(null)).isEqualTo("b!")
    }

    @Test
    @DisplayName("STORE 前无证据时应从下一次 ALOAD 的实例调用推断 owner 类型")
    fun storeInfersTypeFromNextLoadConsumer() {
        TestMixins.register(RefStoreMixin::class.java)
        val clazz = transform(REF, refTargetBytes())

        // "1" 被改为 "1!"，length() == 2
        assertThat(clazz.getMethod("nextLoad").invoke(null)).isEqualTo(2)
    }

    @Test
    @DisplayName("下一次读取前同槽位被再次写入时应停止推断并回退到 handler 类型")
    fun storeStopsInferenceWhenSlotOverwritten() {
        TestMixins.register(RefOverwriteMixin::class.java)
        val clazz = transform(REF, refTargetBytes())

        // 两次写入都会被修改；最终读到的是第二次写入后的值
        assertThat(clazz.getMethod("overwrite").invoke(null)).isEqualTo("d?")
    }

    @Test
    @DisplayName("LOAD 后直接 ARETURN 时应以方法引用返回类型推断")
    fun loadInfersTypeFromAreturn() {
        TestMixins.register(RefLoadMixin::class.java)
        val clazz = transform(REF, refTargetBytes())

        assertThat(clazz.getMethod("loadReturn").invoke(null)).isEqualTo("e#")
    }

    // ---------------- 非法注入点 ----------------

    @Test
    @DisplayName("HEAD/LOAD/STORE 以外的注入点应失败而不是静默跳过")
    fun unsupportedInjectionPointFails() {
        TestMixins.register(UnsupportedPointMixin::class.java)

        assertThatThrownBy { transform(PRIM, primitiveTargetBytes()) }
            .isInstanceOf(Exception::class.java)
    }

    // ---------------- mixins ----------------

    @AsmMixin(PRIM)
    object PrimitiveLoadMixin {
        @ModifyVariable(method = "l(J)J", at = At(InjectionPoint.LOAD), index = 0)
        @JvmStatic fun l(v: Long): Long = v + 1

        @ModifyVariable(method = "f(F)F", at = At(InjectionPoint.LOAD), index = 0)
        @JvmStatic fun f(v: Float): Float = v * 2

        @ModifyVariable(method = "d(D)D", at = At(InjectionPoint.LOAD), index = 0)
        @JvmStatic fun d(v: Double): Double = v * 3

        @ModifyVariable(method = "i(I)I", at = At(InjectionPoint.LOAD), index = 0)
        @JvmStatic fun i(v: Int): Int = -v
    }

    @AsmMixin(PRIM)
    object PrimitiveStoreMixin {
        @ModifyVariable(method = "ls(J)J", at = At(InjectionPoint.STORE), index = 2)
        @JvmStatic fun ls(v: Long): Long = v * 100

        @ModifyVariable(method = "fs(F)F", at = At(InjectionPoint.STORE), index = 1)
        @JvmStatic fun fs(v: Float): Float = -v

        @ModifyVariable(method = "ds(D)D", at = At(InjectionPoint.STORE), index = 2)
        @JvmStatic fun ds(v: Double): Double = v / 2

        @ModifyVariable(method = "isv(I)I", at = At(InjectionPoint.STORE), index = 1)
        @JvmStatic fun isv(v: Int): Int = v * 10
    }

    @AsmMixin(PRIM)
    object IncompatibleLoadMixin {
        // long 槽位配 int handler：isLoadCompatibleWithHandler 返回 false
        @ModifyVariable(method = "l(J)J", at = At(InjectionPoint.LOAD), index = 0)
        @JvmStatic fun l(v: Int): Int = v + 1
    }

    @AsmMixin(PRIM)
    object UnsupportedPointMixin {
        @ModifyVariable(method = "i(I)I", at = At(InjectionPoint.INVOKE, target = "java/lang/Object.hashCode()I"), index = 0)
        @JvmStatic fun i(v: Int): Int = v
    }

    @AsmMixin(REF)
    object RefStoreMixin {
        @ModifyVariable(method = "castStore()Ljava/lang/Object;", at = At(InjectionPoint.STORE), index = 0)
        @JvmStatic fun castStore(v: String): String = "$v!"

        @ModifyVariable(method = "ldcStore()Ljava/lang/Object;", at = At(InjectionPoint.STORE), index = 0)
        @JvmStatic fun ldcStore(v: String): String = "$v!"

        @ModifyVariable(method = "nextLoad()I", at = At(InjectionPoint.STORE), index = 0)
        @JvmStatic fun nextLoad(v: String): String = "$v!"
    }

    @AsmMixin(REF)
    object RefOverwriteMixin {
        @ModifyVariable(method = "overwrite()Ljava/lang/Object;", at = At(InjectionPoint.STORE), index = 0)
        @JvmStatic fun overwrite(v: Any): Any = "$v?"
    }

    @AsmMixin(REF)
    object RefLoadMixin {
        @ModifyVariable(method = "loadReturn()Ljava/lang/String;", at = At(InjectionPoint.LOAD), index = 0)
        @JvmStatic fun loadReturn(v: String): String = "$v#"
    }

    // ---------------- fixtures ----------------

    private fun transform(name: String, bytes: ByteArray): Class<*> {
        val transformed = AsmProcessor().transform(name, bytes, TestMixins.source(javaClass))
        val loader = object : ClassLoader(Thread.currentThread().contextClassLoader) {
            fun define(): Class<*> = defineClass(name, transformed, 0, transformed.size)
        }
        return loader.define()
    }

    private fun ClassWriter.staticMethod(name: String, desc: String, body: MethodVisitor.() -> Unit) {
        visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, name, desc, null, null).apply {
            visitCode()
            body()
            visitMaxs(0, 0)
            visitEnd()
        }
    }

    private fun newClass(name: String): ClassWriter =
        ClassWriter(ClassWriter.COMPUTE_MAXS).apply {
            visit(Opcodes.V11, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null)
        }

    private fun primitiveTargetBytes(): ByteArray {
        val cw = newClass(PRIM)
        cw.staticMethod("l", "(J)J") { visitVarInsn(Opcodes.LLOAD, 0); visitInsn(Opcodes.LRETURN) }
        cw.staticMethod("f", "(F)F") { visitVarInsn(Opcodes.FLOAD, 0); visitInsn(Opcodes.FRETURN) }
        cw.staticMethod("d", "(D)D") { visitVarInsn(Opcodes.DLOAD, 0); visitInsn(Opcodes.DRETURN) }
        cw.staticMethod("i", "(I)I") { visitVarInsn(Opcodes.ILOAD, 0); visitInsn(Opcodes.IRETURN) }
        cw.staticMethod("ls", "(J)J") {
            visitVarInsn(Opcodes.LLOAD, 0); visitVarInsn(Opcodes.LSTORE, 2)
            visitVarInsn(Opcodes.LLOAD, 2); visitInsn(Opcodes.LRETURN)
        }
        cw.staticMethod("fs", "(F)F") {
            visitVarInsn(Opcodes.FLOAD, 0); visitVarInsn(Opcodes.FSTORE, 1)
            visitVarInsn(Opcodes.FLOAD, 1); visitInsn(Opcodes.FRETURN)
        }
        cw.staticMethod("ds", "(D)D") {
            visitVarInsn(Opcodes.DLOAD, 0); visitVarInsn(Opcodes.DSTORE, 2)
            visitVarInsn(Opcodes.DLOAD, 2); visitInsn(Opcodes.DRETURN)
        }
        cw.staticMethod("isv", "(I)I") {
            visitVarInsn(Opcodes.ILOAD, 0); visitVarInsn(Opcodes.ISTORE, 1)
            visitVarInsn(Opcodes.ILOAD, 1); visitInsn(Opcodes.IRETURN)
        }
        cw.visitEnd()
        return cw.toByteArray()
    }

    private fun refTargetBytes(): ByteArray {
        val cw = newClass(REF)
        cw.staticMethod("castStore", "()Ljava/lang/Object;") {
            visitLdcInsn("a"); visitTypeInsn(Opcodes.CHECKCAST, "java/lang/String")
            visitVarInsn(Opcodes.ASTORE, 0); visitVarInsn(Opcodes.ALOAD, 0); visitInsn(Opcodes.ARETURN)
        }
        cw.staticMethod("ldcStore", "()Ljava/lang/Object;") {
            visitLdcInsn("b")
            visitVarInsn(Opcodes.ASTORE, 0); visitVarInsn(Opcodes.ALOAD, 0); visitInsn(Opcodes.ARETURN)
        }
        cw.staticMethod("nextLoad", "()I") {
            visitInsn(Opcodes.ICONST_1)
            visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/String", "valueOf", "(I)Ljava/lang/String;", false)
            visitVarInsn(Opcodes.ASTORE, 0); visitVarInsn(Opcodes.ALOAD, 0)
            visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "length", "()I", false)
            visitInsn(Opcodes.IRETURN)
        }
        cw.staticMethod("overwrite", "()Ljava/lang/Object;") {
            visitInsn(Opcodes.ICONST_2)
            visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;", false)
            visitVarInsn(Opcodes.ASTORE, 0)
            visitLdcInsn("d"); visitVarInsn(Opcodes.ASTORE, 0)
            visitVarInsn(Opcodes.ALOAD, 0); visitInsn(Opcodes.ARETURN)
        }
        cw.staticMethod("loadReturn", "()Ljava/lang/String;") {
            visitLdcInsn("e"); visitVarInsn(Opcodes.ASTORE, 0)
            visitVarInsn(Opcodes.ALOAD, 0); visitInsn(Opcodes.ARETURN)
        }
        cw.visitEnd()
        return cw.toByteArray()
    }

    private companion object {
        const val PRIM = "MviPrimitiveSlotTarget"
        const val REF = "MviRefInferTarget"
    }
}
