/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.CallbackInfoReturnable
import kim.der.relaycn.asm.injector.impl.DefaultReturnValueProvider
import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.utils.transformer.AsmUtil
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Type

/** 覆盖率补齐：AsmUtil 读写、CallbackInfoReturnable 类型化读取、DefaultReturnValueProvider 默认值策略。 */
class CoverageGapsTest {
    class Sample {
        fun value(flag: Boolean): String = if (flag) "a" else "b"
    }

    interface Probe {
        fun number(): Int
        fun text(): String
        fun nested(): Probe
    }

    class NoDefaultCtor(val i: Int, val j: Long)

    abstract class AbstractType

    enum class SampleEnum {
        VALUE,
    }

    @Test
    fun asmUtilRoundTripsClassfile() {
        val bytes = TestMixins.bytes(Sample::class.java)
        val node = AsmUtil.read(bytes, ClassReader.SKIP_DEBUG, ClassReader.EXPAND_FRAMES)
        assertEquals(Type.getInternalName(Sample::class.java), node.name)
        val written = AsmUtil.write(TestMixins.source(javaClass), node, ClassWriter.COMPUTE_MAXS, ClassWriter.COMPUTE_FRAMES)
        val reread = AsmUtil.read(written)
        assertEquals(node.name, reread.name)
        assertEquals(node.methods.map { it.name + it.desc }, reread.methods.map { it.name + it.desc })
    }

    @Test
    fun callbackInfoReturnableTypedAccessors() {
        val callback = CallbackInfoReturnable<Any>(42)
        assertEquals(42, callback.value)
        assertEquals(42, callback.getReturnValueI())
        assertEquals(42L, callback.getReturnValueJ())
        assertEquals(42.toShort(), callback.getReturnValueS())
        assertEquals(42.toByte(), callback.getReturnValueB())
        assertEquals(42.0, callback.getReturnValueD())
        assertEquals(42.0f, callback.getReturnValueF())
        assertEquals('*', callback.getReturnValueC())
        assertFalse(callback.getReturnValueZ())

        callback.value = true
        assertTrue(callback.getReturnValueZ())
        callback.setTypedReturnValue('x')
        assertEquals('x', callback.getReturnValueC())
        assertEquals(0, callback.getReturnValueI())

        val empty = CallbackInfoReturnable<String>()
        assertNull(empty.getTypedReturnValue())
        assertEquals(0, empty.getReturnValueI())
        assertEquals(0L, empty.getReturnValueJ())
        assertEquals(0.toShort(), empty.getReturnValueS())
        assertEquals(0.toByte(), empty.getReturnValueB())
        assertEquals(0.0, empty.getReturnValueD())
        assertEquals(0.0f, empty.getReturnValueF())
        assertEquals(0.toChar(), empty.getReturnValueC())
        assertFalse(empty.getReturnValueZ())
    }

    @Test
    fun defaultValuesForPrimitivesAndSpecialTypes() {
        val p = DefaultReturnValueProvider
        assertNull(p.defaultValue(Void.TYPE))
        assertEquals(false, p.defaultValue(Boolean::class.javaPrimitiveType!!))
        assertEquals(0.toByte(), p.defaultValue(Byte::class.javaPrimitiveType!!))
        assertEquals(0.toShort(), p.defaultValue(Short::class.javaPrimitiveType!!))
        assertEquals(0, p.defaultValue(Int::class.javaPrimitiveType!!))
        assertEquals(0L, p.defaultValue(Long::class.javaPrimitiveType!!))
        assertEquals(0.0f, p.defaultValue(Float::class.javaPrimitiveType!!))
        assertEquals(0.0, p.defaultValue(Double::class.javaPrimitiveType!!))
        assertEquals(0.toChar(), p.defaultValue(Char::class.javaPrimitiveType!!))
        assertNull(p.defaultValue(SampleEnum::class.java))
        assertEquals("", p.defaultValue(String::class.java))
        assertEquals("", p.defaultValue(CharSequence::class.java))
        assertNull(p.defaultValue(AbstractType::class.java))
        assertArrayEquals(IntArray(0), p.defaultValue(IntArray::class.java) as IntArray)
        assertEquals(0, (p.defaultValue(Array<IntArray>::class.java) as Array<*>).size)
        assertNotNull(p.defaultValue(Sample::class.java))
        val built = p.defaultValue(NoDefaultCtor::class.java) as NoDefaultCtor
        assertEquals(0, built.i)
        assertEquals(0L, built.j)
    }

    @Test
    fun interfaceProxyReturnsDefaultsAndIdentitySemantics() {
        val probe = DefaultReturnValueProvider.defaultValue(Probe::class.java) as Probe
        assertEquals(0, probe.number())
        assertEquals("", probe.text())
        assertNotNull(probe.nested())
        assertTrue(probe == probe)
        assertNotEquals(probe, probe.nested())
        assertEquals(System.identityHashCode(probe), probe.hashCode())
        assertTrue(probe.toString().startsWith(Probe::class.java.name + "@"))
    }
}
