/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.Copy
import kim.der.relaycn.asm.api.annotation.Overwrite
import kim.der.relaycn.asm.support.TestBytecode
import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.transformer.AsmProcessor
import kim.der.relaycn.asm.utils.transformer.ClassFileSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationTargetException

private const val TARGET = "kim/der/relaycn/asm/CopiedMethodReturnTest\$Target"
private const val STRING_METHOD = "text(Ljava/lang/Object;)Ljava/lang/String;"
private const val ARRAY_METHOD = "strings(Ljava/lang/Object;)[Ljava/lang/String;"
private const val WIDEN_METHOD = "widen(Lkim/der/relaycn/asm/ReturnSubtype;)Lkim/der/relaycn/asm/HiddenReturnType;"

// 转换后的目标由子加载器定义，与包私有的返回类型处于不同的 JVM 运行时包。
private open class HiddenReturnType
private class ReturnSubtype : HiddenReturnType()

class CopiedMethodReturnTest {
    class Target {
        fun text(value: Any?): String = "original: $value"
        fun count(): Long = -1
        fun ratio(): Double = -1.0
        fun size(): Int = -1
        fun weight(): Float = -1f
        fun name(): String? = "original"
        fun dropInt() { error("original") }
        fun dropDouble() { error("original") }
    }

    @AsmMixin(TARGET)
    private class Replacement {
        @Overwrite(STRING_METHOD)
        fun text(value: Any?): Any? = value

        @Copy(ARRAY_METHOD)
        fun strings(value: Any?): Any? = value
    }

    @AsmMixin(TARGET)
    private class WideningCopy {
        @Copy(WIDEN_METHOD)
        fun widen(value: ReturnSubtype?): ReturnSubtype? = value
    }

    @AsmMixin(TARGET)
    object Defaults {
        @Copy("copiedCount()J") fun copyLong() = Unit
        @Copy("copiedRatio()D") fun copyDouble() = Unit
        @Copy("copiedSize()I") fun copyInt() = Unit
        @Copy("copiedWeight()F") fun copyFloat() = Unit
        @Copy("copiedName()[I") fun copyArray() = Unit
        @Copy("copiedDropInt()V") fun copyDropInt() = 42
        @Copy("copiedDropDouble()V") fun copyDropDouble() = 2.5
    }

    @AsmMixin(TARGET)
    object OverwriteDefaults {
        @Overwrite("count()J") fun count() = Unit
        @Overwrite("ratio()D") fun ratio() = Unit
        @Overwrite("size()I") fun size() = Unit
        @Overwrite("weight()F") fun weight() = Unit
        @Overwrite("name()Ljava/lang/String;") fun name() = Unit
        @Overwrite("dropInt()V") fun dropInt() = 42
        @Overwrite("dropDouble()V") fun dropDouble() = 2.5
    }

    @Test
    fun copyAdaptsEmptyBodiesAndDiscardsSingleAndDoubleSlotValues() {
        val instance = transform(Defaults::class.java)
        assertEquals(0L, TestReflection.invoke(instance, "copiedCount()J"))
        assertEquals(0.0, TestReflection.invoke(instance, "copiedRatio()D"))
        assertEquals(0, TestReflection.invoke(instance, "copiedSize()I"))
        assertEquals(0f, TestReflection.invoke(instance, "copiedWeight()F"))
        assertNull(TestReflection.invoke(instance, "copiedName()[I"))
        assertNull(TestReflection.invoke(instance, "copiedDropInt()V"))
        assertNull(TestReflection.invoke(instance, "copiedDropDouble()V"))
    }

    @Test
    fun overwriteAdaptsEmptyBodiesAndDiscardsSingleAndDoubleSlotValues() {
        val instance = transform(OverwriteDefaults::class.java)
        assertEquals(0L, TestReflection.invoke(instance, "count()J"))
        assertEquals(0.0, TestReflection.invoke(instance, "ratio()D"))
        assertEquals(0, TestReflection.invoke(instance, "size()I"))
        assertEquals(0f, TestReflection.invoke(instance, "weight()F"))
        assertNull(TestReflection.invoke(instance, "name()Ljava/lang/String;"))
        assertNull(TestReflection.invoke(instance, "dropInt()V"))
        assertNull(TestReflection.invoke(instance, "dropDouble()V"))
    }

    @Test
    fun narrowedReturnsAcceptMatchingValuesAndRejectWrongRuntimeTypes() {
        val instance = transform(Replacement::class.java, ClassFileSource { null })
        val strings = arrayOf("copy")
        assertEquals("overwrite", TestReflection.invoke(instance, STRING_METHOD, "overwrite"))
        assertSame(strings, TestReflection.invoke(instance, ARRAY_METHOD, strings))
        for (method in listOf(STRING_METHOD, ARRAY_METHOD)) {
            assertNull(TestReflection.invoke(instance, method, null))
            val thrown = assertThrows(InvocationTargetException::class.java) {
                TestReflection.invoke(instance, method, 42)
            }
            assertInstanceOf(ClassCastException::class.java, thrown.cause)
        }
    }

    @Test
    fun wideningToPackagePrivateSupertypePreservesValueAcrossLoaders() {
        val instance = transform(WideningCopy::class.java)
        val value = ReturnSubtype()
        assertSame(value, TestReflection.invoke(instance, WIDEN_METHOD, value))
    }

    private fun transform(mixin: Class<*>, source: ClassFileSource = TestMixins.source(Target::class.java)): Any {
        val registry = MixinRegistry()
        registry.register(mixin)
        val target = Target::class.java
        val bytes = AsmProcessor(registry).transform(TARGET, TestMixins.bytes(target), source)
        return TestReflection.newInstance(TestBytecode.verifyAndLoad(bytes))
    }
}
