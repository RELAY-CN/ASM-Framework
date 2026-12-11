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
