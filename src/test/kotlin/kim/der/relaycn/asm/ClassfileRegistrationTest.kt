package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.Overwrite
import kim.der.relaycn.asm.data.MixinAnnotations
import kim.der.relaycn.asm.support.TestBytecode
import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.transformer.AsmProcessor
import kim.der.relaycn.asm.utils.transformer.ClassFileSource
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.ByteArrayInputStream
import kotlin.test.*

/** 使用 JVM 中不存在的 Mixin 与签名依赖，从注册一直验证到转换后方法的实际执行。 */
class ClassfileRegistrationTest {
    @BeforeEach @AfterEach
    fun clear() = AsmRegistry.clear()

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun registersAndTransformsWithoutLoadingOrInitializingMixin(resourceLoader: Boolean) {
        val files = files()
        val loader = object : ClassLoader(null) {
            var loads = 0
            override fun getResourceAsStream(name: String) = files[name.removeSuffix(".class")]?.let(::ByteArrayInputStream)
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                loads++
                error("Registration and transformation must not load $name")
            }
        }
        val source = if (resourceLoader) ClassFileSource.fromLoader(loader) else ClassFileSource(files::get)
        val bytes = files.getValue(HANDLER)
        AsmRegistry.register(bytes, source)
        AsmRegistry.register(bytes.copyOf(), source)
        assertEquals(1, AsmRegistry.getForTarget(TARGET).size)
        bytes.fill(0)
        val metadata = AsmRegistry.getForTarget(TARGET).single().asmClass
        metadata.bytes().fill(0)
        assertEquals("(Lmissing/Signature;)V", metadata.methods.single { it.name == "unrelated" }.descriptor)
        val output = AsmProcessor().transform(TARGET, targetBytes(), source)
        assertEquals(0, loader.loads)
        // 仅加载转换结果；Mixin 的 <clinit> 会抛错，其不存在的签名依赖也无需定义。
        val target = TestBytecode.verifyAndLoad(output)
        assertEquals(42, TestReflection.method(target, "value()I").invoke(null))
    }

    @Test
    fun sameNamedMixinsRemainSeparateAcrossExplicitSources() {
        val files = files()
        val first = ClassFileSource(files::get)
        val second = ClassFileSource(files::get)
        AsmRegistry.register(files.getValue(HANDLER), first)
        AsmRegistry.register(files.getValue(HANDLER), second)
        val entries = AsmRegistry.getForTarget(TARGET)
        assertEquals(2, entries.size)
        assertSame(first, entries[0].asmClass.source)
        assertSame(second, entries[1].asmClass.source)
    }

    @Test
    fun rejectsMismatchedTargetNameBeforeWritingOutput() {
        val files = files()
        val source = ClassFileSource(files::get)
        AsmRegistry.register(files.getValue(HANDLER), source)
        val wrongBytes = ClassWriter(0).apply {
            visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "offline/Other", null, "java/lang/Object", null)
        }.toByteArray()
        val failure = assertFailsWith<IllegalArgumentException> { AsmProcessor().transform(TARGET, wrongBytes, source) }
        assertTrue(failure.message.orEmpty().contains("offline/Other"))
    }

    private fun files(): Map<String, ByteArray> = mapOf(
        HANDLER to handlerBytes(),
        "kim/der/relaycn/asm/api/annotation/AsmMixin" to TestMixins.bytes(AsmMixin::class.java),
        "kim/der/relaycn/asm/api/annotation/Overwrite" to TestMixins.bytes(Overwrite::class.java),
        "java/lang/Object" to requireNotNull(TestMixins.source(javaClass).read("java/lang/Object")),
    )

    private fun handlerBytes(): ByteArray = ClassWriter(0).apply {
        visit(Opcodes.V11, Opcodes.ACC_PUBLIC, HANDLER, null, "java/lang/Object", null)
        visitAnnotation(MixinAnnotations.ASM_MIXIN.descriptor, false).visit("value", TARGET)
        visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "value", "()I", null, null).apply {
            visitAnnotation(MixinAnnotations.OVERWRITE.descriptor, false).visit("method", "value()I")
            visitCode()
            visitIntInsn(Opcodes.BIPUSH, 42)
            visitInsn(Opcodes.IRETURN)
            visitMaxs(1, 0)
        }
        visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "unrelated", "(Lmissing/Signature;)V", null, null).apply {
            visitCode()
            visitInsn(Opcodes.RETURN)
            visitMaxs(0, 1)
        }
        visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null).apply {
            visitCode()
            visitInsn(Opcodes.ACONST_NULL)
            visitInsn(Opcodes.ATHROW)
            visitMaxs(1, 0)
        }
    }.toByteArray()

    private fun targetBytes(): ByteArray = ClassWriter(0).apply {
        visit(Opcodes.V11, Opcodes.ACC_PUBLIC, TARGET, null, "java/lang/Object", null)
        visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "value", "()I", null, null).apply {
            visitCode()
            visitInsn(Opcodes.ICONST_0)
            visitInsn(Opcodes.IRETURN)
            visitMaxs(1, 0)
        }
    }.toByteArray()

    companion object {
        private const val HANDLER = "offline/Handler"
        private const val TARGET = "offline/Target"
    }
}
