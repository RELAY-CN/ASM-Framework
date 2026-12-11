/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.CallbackInfoReturnable
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.ReplaceAllMethods
import kim.der.relaycn.asm.api.annotation.WrapWithCondition
import kim.der.relaycn.asm.injector.impl.DefaultReturnValueProvider
import kim.der.relaycn.asm.support.TestBytecode
import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.transformer.AsmProcessor
import kim.der.relaycn.asm.utils.transformer.AsmUtil
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledForJreRange
import org.junit.jupiter.api.condition.JRE
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Type
import java.net.URI
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse

private const val HEADER_TARGET = "kim/der/relaycn/asm/CoverageGapsTest\$HeaderTarget"
private const val READ_HEADERS = "read(Ljava/net/http/HttpRequest;)Ljava/net/http/HttpHeaders;"

/** 覆盖率补齐：AsmUtil 读写、CallbackInfoReturnable 类型化读取、DefaultReturnValueProvider 默认值策略。 */
class CoverageGapsTest {
    class Sample {
        fun value(flag: Boolean): String = if (flag) "a" else "b"
    }

    interface Probe {
        fun number(): Int
        fun text(): String
        fun nested(): Probe
        fun headers(): HttpHeaders?
    }

    class NoDefaultCtor(val i: Int, val j: Long)

    abstract class AbstractType

    enum class SampleEnum {
        VALUE {
            override fun toString() = name
        },
    }

    class HeaderTarget {
        fun read(request: HttpRequest): HttpHeaders? = request.headers()
    }

    @AsmMixin(HEADER_TARGET)
    @ReplaceAllMethods
    object ReplaceHeaders

    @AsmMixin(HEADER_TARGET)
    object SkipHeaders {
        @JvmStatic
        @WrapWithCondition(
            method = READ_HEADERS,
            at = At(InjectionPoint.INVOKE, target = "java/net/http/HttpRequest.headers()Ljava/net/http/HttpHeaders;"),
        )
        fun allow(request: HttpRequest): Boolean = request.headers().firstValue("allow").isPresent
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
        assertNull(p.defaultValue(SampleEnum.VALUE.javaClass))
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
    fun emptyArrayDefaultsKeepTheirExactTypeAtMaximumJvmRank() {
        val dimensions = "[".repeat(255)
        for (component in listOf("I", "Ljava.lang.String;")) {
            val type = Class.forName(dimensions + component)
            val value = DefaultReturnValueProvider.defaultValue(type) as Array<*>
            assertEquals(type, value.javaClass)
            assertEquals(0, value.size)
        }
    }

    @Test
    fun closedModuleConstructorsReturnNull() {
        assertNull(DefaultReturnValueProvider.defaultValue(HttpResponse.BodyHandlers::class.java))
        assertNull(DefaultReturnValueProvider.defaultValue(HttpHeaders::class.java))
    }

    @Test
    @EnabledForJreRange(min = JRE.JAVA_17)
    fun sealedInterfaceReturnsNull() {
        val sealedInterface = Class.forName("java.lang.constant.ConstantDesc")
        assertNull(DefaultReturnValueProvider.defaultValue(sealedInterface))
    }

    @ParameterizedTest
    @ValueSource(classes = [ReplaceHeaders::class, SkipHeaders::class])
    fun transformedMethodsReturnNullForClosedModuleType(mixin: Class<*>) {
        val registry = MixinRegistry()
        registry.register(mixin)
        val target = HeaderTarget::class.java
        val bytes = AsmProcessor(registry).transform(HEADER_TARGET, TestMixins.bytes(target), TestMixins.source(target))
        val instance = TestReflection.newInstance(TestBytecode.verifyAndLoad(bytes))
        val request = HttpRequest.newBuilder(URI.create("https://example.org/")).build()
        assertNull(TestReflection.invoke(instance, READ_HEADERS, request))
    }

    @Test
    fun interfaceProxyReturnsDefaultsAndIdentitySemantics() {
        val probe = DefaultReturnValueProvider.defaultValue(Probe::class.java) as Probe
        assertEquals(0, probe.number())
        assertEquals("", probe.text())
        assertNotNull(probe.nested())
        assertNull(probe.headers())
        assertTrue(probe == probe)
        assertNotEquals(probe, probe.nested())
        assertEquals(System.identityHashCode(probe), probe.hashCode())
        assertTrue(probe.toString().startsWith(Probe::class.java.name + "@"))
    }
}
