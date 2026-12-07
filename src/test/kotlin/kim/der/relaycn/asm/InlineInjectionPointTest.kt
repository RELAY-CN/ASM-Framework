/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.support.TestMixins

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.transformer.AsmProcessor
import kim.der.relaycn.asm.transformer.AsmTransformException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes

class InlineInjectionPointTest {
    @BeforeEach
    @AfterEach
    fun clearRegistry() = AsmRegistry.clear()

    /** 模拟 Slick 的早退与正常清理分支，同时检查栈上的原返回值未被内联体破坏。 */
    @ParameterizedTest
    @MethodSource("returnMixins")
    fun selectsOnlyTheRequestedReturnAndBindsPrivateStaticShadow(mixin: Class<*>, ordinal: Int, kotlinTarget: Boolean) {
        val target = transform(mixin, kotlinTarget)
        val field = target.getDeclaredField("lastUsed").apply { isAccessible = true }
        val marker = Any()
        for (normalExit in listOf(false, true)) {
            field.set(null, marker)
            assertEquals(if (normalExit) 42 else 7, target.getMethod("leave", Boolean::class.javaPrimitiveType).invoke(null, normalExit))
            val selected = ordinal < 0 || ordinal == if (normalExit) 1 else 0
            if (selected) assertNull(field.get(null)) else assertSame(marker, field.get(null))
        }
    }

    @Test
    fun outOfRangeOrdinalFailsTheRequiredMatchCount() {
        val failure = assertThrows(AsmTransformException::class.java) { transform(MissingReturn::class.java) }
        assertTrue(failure.cause?.message.orEmpty().contains("0"), failure.toString() + failure.cause)
    }

    @Test
    fun optionalGroupAllowsAnUnmatchedOrdinalWithoutChangingTheMethod() {
        val target = transform(OptionalReturn::class.java)
        val field = target.getDeclaredField("lastUsed").apply { isAccessible = true }
        val marker = Any()
        field.set(null, marker)
        assertEquals(42, target.getMethod("leave", Boolean::class.javaPrimitiveType).invoke(null, true))
        assertSame(marker, field.get(null))
    }

    @ParameterizedTest
    @ValueSource(classes = [InlineField::class, InlineInvoke::class])
    fun rejectsUnsupportedInlinePointsBeforeAutomaticTargetInference(mixin: Class<*>) {
        val failure = assertThrows(AsmTransformException::class.java) { transform(mixin) }
        assertTrue(failure.cause?.message.orEmpty().contains("does not support inline"), failure.toString() + failure.cause)
    }

    private fun transform(mixin: Class<*>, kotlinTarget: Boolean = false): Class<*> {
        val name = if (kotlinTarget) KOTLIN_TARGET else TARGET
        val original = if (kotlinTarget) {
            javaClass.classLoader.getResourceAsStream("$name.class")!!.use { it.readBytes() }
        } else {
            generatedTarget()
        }
        TestMixins.register(mixin)
        val bytes = AsmProcessor().transform(name, original, TestMixins.source(javaClass))
        return object : ClassLoader(javaClass.classLoader) {
            fun define(): Class<*> = defineClass(name.replace('/', '.'), bytes, 0, bytes.size)
        }.define()
    }

    private fun generatedTarget(): ByteArray {
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, TARGET, null, "java/lang/Object", null)
        writer.visitField(Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC, "lastUsed", "Ljava/lang/Object;", null, null).visitEnd()
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "leave", "(Z)I", null, null).apply {
            visitCode()
            val normalExit = Label()
            visitVarInsn(Opcodes.ILOAD, 0)
            visitJumpInsn(Opcodes.IFNE, normalExit)
            visitIntInsn(Opcodes.BIPUSH, 7)
            visitInsn(Opcodes.IRETURN)
            visitLabel(normalExit)
            visitIntInsn(Opcodes.BIPUSH, 42)
            visitInsn(Opcodes.IRETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        writer.visitEnd()
        return writer.toByteArray()
    }

    companion object {
        private const val TARGET = "kim/der/relaycn/asm/fixture/InlineReturnTarget"
        private const val KOTLIN_TARGET = "kim/der/relaycn/asm/InlineReturnKotlinTarget"
        private const val METHOD = "leave(Z)I"

        @JvmStatic
        fun returnMixins() = listOf(
            arrayOf(FirstReturn::class.java, 0),
            arrayOf(SecondReturn::class.java, 1),
            arrayOf(AllReturns::class.java, -1),
        ).flatMap { case -> listOf(case + false, case + true) }
    }

    @AsmMixin(targets = [TARGET, KOTLIN_TARGET])
    object FirstReturn {
        @JvmField @Shadow var lastUsed: Any? = null
        @JvmStatic @AsmInject(method = METHOD, target = InjectionPoint.RETURN, ordinal = 0, inline = true, require = 1, allow = 1)
        fun clear() { lastUsed = null }
    }

    @AsmMixin(targets = [TARGET, KOTLIN_TARGET])
    object SecondReturn {
        @JvmField @Shadow var lastUsed: Any? = null
        @JvmStatic @AsmInject(method = METHOD, target = InjectionPoint.RETURN, ordinal = 1, inline = true, require = 1, allow = 1)
        fun clear() { lastUsed = null }
    }

    @AsmMixin(targets = [TARGET, KOTLIN_TARGET])
    object AllReturns {
        @JvmField @Shadow var lastUsed: Any? = null
        @JvmStatic @AsmInject(method = METHOD, target = InjectionPoint.RETURN, inline = true, require = 2, allow = 2)
        fun clear() { lastUsed = null }
    }

    @AsmMixin(TARGET)
    object MissingReturn {
        @JvmStatic @AsmInject(method = METHOD, target = InjectionPoint.RETURN, ordinal = 2, inline = true, require = 1)
        fun clear() = Unit
    }

    @AsmMixin(TARGET)
    object OptionalReturn {
        @JvmField @Shadow var lastUsed: Any? = null
        @Group(name = "optional", min = 0)
        @JvmStatic @AsmInject(method = METHOD, target = InjectionPoint.RETURN, ordinal = 2, inline = true)
        fun clear() { lastUsed = null }
    }

    @AsmMixin(TARGET)
    object InlineField {
        @JvmStatic @AsmInject(target = InjectionPoint.FIELD_ASSIGN, inline = true)
        fun leave() = Unit
    }

    @AsmMixin(TARGET)
    object InlineInvoke {
        @JvmStatic @AsmInject(target = InjectionPoint.INVOKE, inline = true)
        fun leave() = Unit
    }
}

/** 真实 Kotlin 编译的目标无需框架注解；这里用 JVM 标记生成与 Slick 相同的静态入口和字段。 */
object InlineReturnKotlinTarget {
    @JvmField var lastUsed: Any? = null

    @JvmStatic
    fun leave(normalExit: Boolean): Int {
        if (!normalExit) return 7
        return 42
    }
}
