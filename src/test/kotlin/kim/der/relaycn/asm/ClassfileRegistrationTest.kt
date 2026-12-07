package kim.der.relaycn.asm

import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.Overwrite
import kim.der.relaycn.asm.data.MixinAnnotations
import kim.der.relaycn.asm.data.MixinClass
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
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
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
    fun independentRegistriesTransformTheSameTargetWithTheirOwnMixin() {
        val files = files()
        val firstRegistry = MixinRegistry()
        val secondRegistry = MixinRegistry()
        val firstSource = ClassFileSource { name -> files[name] }
        val secondFiles = files.toMutableMap().apply { put(HANDLER, handlerBytes(43)) }
        val secondSource = ClassFileSource { name -> secondFiles[name] }

        firstRegistry.register(files.getValue(HANDLER), firstSource)
        secondRegistry.register(secondFiles.getValue(HANDLER), secondSource)

        val firstOutput = AsmProcessor(firstRegistry).transform(TARGET, targetBytes(), firstSource)
        val secondOutput = AsmProcessor(secondRegistry).transform(TARGET, targetBytes(), secondSource)

        assertEquals(42, TestReflection.method(TestBytecode.verifyAndLoad(firstOutput), "value()I").invoke(null))
        assertEquals(43, TestReflection.method(TestBytecode.verifyAndLoad(secondOutput), "value()I").invoke(null))
        assertEquals(1, firstRegistry.getForTarget(TARGET).size)
        assertEquals(1, secondRegistry.getForTarget(TARGET).size)
        assertTrue(AsmRegistry.getForTarget(TARGET).isEmpty())
    }

    @Test
    fun processorQueriesAndPathMatcherCachesBelongToTheirRegistry() {
        val files = files()
        val source = ClassFileSource(files::get)
        val first = MixinRegistry()
        val second = MixinRegistry()
        var firstMatches = 0
        var secondMatches = 0
        first.registerWithPathMatcher(handlerBytes(42), source) { firstMatches++; it == TARGET }
        second.registerWithPathMatcher(handlerBytes(43), source) { secondMatches++; it == TARGET }
        val firstProcessor = AsmProcessor(first)
        val secondProcessor = AsmProcessor(second)
        assertTrue(firstProcessor.shouldTransform(TARGET))
        assertTrue(secondProcessor.shouldTransform(TARGET))
        val node = ClassNode().also { ClassReader(targetBytes()).accept(it, 0) }
        assertTrue(secondProcessor.applyAsms(TARGET, node, source))
        val output = ClassWriter(0).also(node::accept).toByteArray()
        assertEquals(43, TestReflection.method(TestBytecode.verifyAndLoad(output), "value()I").invoke(null))
        assertEquals(1, firstMatches)
        assertEquals(1, secondMatches)
        first.clear()
        assertFalse(firstProcessor.shouldTransform(TARGET))
        val original = targetBytes()
        assertSame(original, firstProcessor.transform(TARGET, original, source))
        assertTrue(secondProcessor.shouldTransform(TARGET))
        assertEquals(1, secondMatches, "清理其他表不能使该表缓存失效")
        assertTrue(AsmRegistry.getForTarget(TARGET).isEmpty())
    }

    @Test
    fun loadedClassEntryDoesNotResolveMembersOrInitializeAndDeduplicatesRegistration() {
        val loader = DefinedResourceLoader(files().toMutableMap())
        val type = loader.defineHandler()
        val metadata = MixinClass.read(type)
        assertEquals("(Lmissing/Signature;)V", metadata.methods.single { it.name == "unrelated" }.descriptor)
        assertEquals("Lmissing/Field;", metadata.fields.single().descriptor)
        AsmRegistry.register(type)
        AsmRegistry.register(type)
        val entry = AsmRegistry.getForTarget(TARGET).single()
        assertSame(metadata.source, entry.asmClass.source)
        val output = AsmProcessor().transform(TARGET, targetBytes(), metadata.source)
        assertEquals(42, TestReflection.method(TestBytecode.verifyAndLoad(output), "value()I").invoke(null))
        assertEquals(0, loader.loadsAfterDefinition)
        AsmRegistry.clear()
        AsmRegistry.register(type)
        assertEquals(1, AsmRegistry.getForTarget(TARGET).size)
        assertEquals(0, loader.loadsAfterDefinition)
    }

    @Test
    fun sameNamedLoadedClassesUseTheirDefiningLoaderResources() {
        val firstFiles = files().toMutableMap()
        val secondFiles = files().toMutableMap().apply { put(HANDLER, handlerBytes(43)) }
        val first = DefinedResourceLoader(firstFiles).defineHandler()
        val second = DefinedResourceLoader(secondFiles).defineHandler()
        AsmRegistry.register(first)
        AsmRegistry.register(second)
        val entries = AsmRegistry.getForTarget(TARGET)
        assertEquals(2, entries.size)
        assertNotSame(entries[0].asmClass.source, entries[1].asmClass.source)
        assertContentEquals(firstFiles.getValue(HANDLER), entries[0].asmClass.bytes())
        assertContentEquals(secondFiles.getValue(HANDLER), entries[1].asmClass.bytes())
    }

    @Test
    fun loadedClassEntryDoesNotFallBackWhenDefiningLoaderHidesClassfile() {
        val loader = DefinedResourceLoader(files().toMutableMap())
        val type = loader.defineHandler()
        val savedBytes = requireNotNull(loader.resources.remove(HANDLER))
        var fallbackReads = 0
        val original = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = object : ClassLoader(null) {
            override fun getResourceAsStream(name: String): ByteArrayInputStream? {
                fallbackReads++
                return files()[name.removeSuffix(".class")]?.let(::ByteArrayInputStream)
            }
        }
        try {
            val failure = assertFailsWith<IllegalStateException> { AsmRegistry.register(type) }
            assertTrue(failure.message.orEmpty().contains(HANDLER))
            assertTrue(failure.message.orEmpty().contains("classfile"))
            // 房间 loader 可在 defineClass 后回收资源；保留的原始字节仍能显式注册。
            val source = ClassFileSource.fromLoader(loader)
            AsmRegistry.register(savedBytes, source)
            val output = AsmProcessor().transform(TARGET, targetBytes(), source)
            assertEquals(42, TestReflection.method(TestBytecode.verifyAndLoad(output), "value()I").invoke(null))
            assertEquals(0, fallbackReads)
            assertEquals(0, loader.loadsAfterDefinition)
        } finally {
            Thread.currentThread().contextClassLoader = original
        }
    }

    @Test
    fun loadedClassEntryRejectsResourceNameMismatchAndPreservesReadFailure() {
        val loader = DefinedResourceLoader(files().toMutableMap())
        val type = loader.defineHandler()
        loader.resources[HANDLER] = targetBytes()
        val mismatch = assertFailsWith<IllegalArgumentException> { MixinClass.read(type) }
        assertTrue(mismatch.message.orEmpty().contains(HANDLER))
        assertTrue(mismatch.message.orEmpty().contains(TARGET))
        val denied = IOException("resource denied")
        loader.resourceFailure = denied
        assertSame(denied, assertFailsWith<IOException> { AsmRegistry.register(type) })
        assertEquals(0, loader.loadsAfterDefinition)
    }

    @Test
    fun loadedClassEntryReadsResourceViewRatherThanPretendingToRecoverDefinedBytes() {
        val loader = DefinedResourceLoader(files().toMutableMap())
        val type = loader.defineHandler()
        // Class 无法恢复 defineClass 原始字节；加载器随后公开的同名资源可以不同。
        loader.resources[HANDLER] = handlerBytes(43)
        val metadata = MixinClass.read(type)
        assertContentEquals(handlerBytes(43), metadata.bytes())
        assertEquals(0, loader.loadsAfterDefinition)
    }

    @Test
    fun loadedUnmarkedCandidateSkipsMemberAnnotationResources() {
        val loader = DefinedResourceLoader(mutableMapOf(HANDLER to handlerBytes(annotated = false)))
        val type = loader.defineHandler()
        AsmRegistry.register(type)
        assertTrue(AsmRegistry.getForTarget(TARGET).isEmpty())
        assertEquals(listOf("$HANDLER.class"), loader.resourceReads)
        assertEquals(0, loader.loadsAfterDefinition)
    }

    @Test
    fun loadedClassPathMatcherUsesSameMetadataBoundary() {
        val loader = DefinedResourceLoader(files().toMutableMap().apply {
            put(HANDLER, handlerBytes(annotated = false))
        })
        val type = loader.defineHandler()
        AsmRegistry.registerWithPathMatcher(type) { it == TARGET }
        val entry = AsmRegistry.getForTarget(TARGET).single()
        val output = AsmProcessor().transform(TARGET, targetBytes(), entry.asmClass.source)
        assertEquals(42, TestReflection.method(TestBytecode.verifyAndLoad(output), "value()I").invoke(null))
        assertEquals(0, loader.loadsAfterDefinition)
    }

    @Test
    fun bootstrapClassEntryReadsPlatformResourcesAndSkipsUnmarkedClass() {
        assertNull(String::class.java.classLoader)
        assertEquals("java/lang/String", MixinClass.read(String::class.java).internalName)
        AsmRegistry.register(String::class.java)
        assertTrue(AsmRegistry.getForTarget(TARGET).isEmpty())
    }

    @Test
    fun loadedClassEntryClosesFailingResourceStreamAndPreservesCause() {
        val loader = DefinedResourceLoader(files().toMutableMap())
        val type = loader.defineHandler()
        val failure = IOException("interrupted classfile read")
        var closed = false
        loader.openStream = {
            object : InputStream() {
                override fun read(): Int = throw failure
                override fun close() { closed = true }
            }
        }
        assertSame(failure, assertFailsWith<IOException> { AsmRegistry.register(type) })
        assertTrue(closed)
        assertEquals(0, loader.loadsAfterDefinition)
        assertTrue(AsmRegistry.getForTarget(TARGET).isEmpty())
    }

    @Test
    fun concurrentClassRegistrationsShareIdentityWithoutHoldingRegistryLockDuringReads() {
        val loader = DefinedResourceLoader(files().toMutableMap())
        val type = loader.defineHandler()
        val entered = CountDownLatch(2)
        val release = CountDownLatch(1)
        loader.beforeRead = { name ->
            if (name == "$HANDLER.class") {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS)) { "Registration resource read was not released" }
            }
        }
        val tasks = List(2) { FutureTask { AsmRegistry.register(type) } }
        val threads = tasks.mapIndexed { index, task ->
            thread(name = "class-registration-$index", isDaemon = true) { task.run() }
        }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS), "读取 classfile 时不能持有注册锁")
            release.countDown()
            tasks.forEach { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, AsmRegistry.getForTarget(TARGET).size)
            assertEquals(0, loader.loadsAfterDefinition)
        } finally {
            release.countDown()
            threads.forEach { it.join(1_000) }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun changedTargetsDoNotDuplicateAnExistingRegistration(loadedClassEntry: Boolean) {
        val first = handlerBytes(targets = listOf(TARGET, "offline/Shared"))
        val replacement = handlerBytes(value = 43, targets = listOf("offline/New", "offline/Shared"))
        val loader = DefinedResourceLoader(files().toMutableMap().apply { put(HANDLER, first) })
        val type = loader.defineHandler()
        val source = ClassFileSource.fromLoader(loader)
        fun register(bytes: ByteArray) {
            if (loadedClassEntry) AsmRegistry.register(type) else AsmRegistry.register(bytes, source)
        }
        register(first)
        loader.resources[HANDLER] = replacement
        register(replacement)
        assertEquals(1, AsmRegistry.getForTarget("offline/Shared").size)
        assertTrue(AsmRegistry.getForTarget("offline/New").isEmpty())
        assertContentEquals(first, AsmRegistry.getForTarget(TARGET).single().asmClass.bytes())
        AsmRegistry.clear()
        register(replacement)
        assertContentEquals(replacement, AsmRegistry.getForTarget("offline/New").single().asmClass.bytes())
        assertTrue(AsmRegistry.getForTarget(TARGET).isEmpty())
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

    private fun handlerBytes(
        value: Int = 42,
        annotated: Boolean = true,
        targets: List<String> = emptyList(),
    ): ByteArray = ClassWriter(0).apply {
        visit(Opcodes.V11, Opcodes.ACC_PUBLIC, HANDLER, null, "java/lang/Object", null)
        if (annotated) visitAnnotation(MixinAnnotations.ASM_MIXIN.descriptor, false).apply {
            visit("value", TARGET)
            if (targets.isNotEmpty()) visitArray("targets").apply {
                targets.forEach { visit(null, it) }
                visitEnd()
            }
            visitEnd()
        }
        visitField(Opcodes.ACC_PUBLIC, "unrelatedField", "Lmissing/Field;", null, null).visitEnd()
        visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "value", "()I", null, null).apply {
            visitAnnotation(MixinAnnotations.OVERWRITE.descriptor, false).visit("method", "value()I")
            visitCode()
            visitIntInsn(Opcodes.BIPUSH, value)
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

    /** 先由调用方定义 Class，再禁止框架触发任何后续加载；只开放显式给出的资源。 */
    private class DefinedResourceLoader(val resources: MutableMap<String, ByteArray>) : ClassLoader(null) {
        private var defined = false
        var loadsAfterDefinition = 0
        val resourceReads: MutableList<String> = Collections.synchronizedList(mutableListOf())
        var resourceFailure: IOException? = null
        var openStream: (ByteArray) -> InputStream = ::ByteArrayInputStream
        var beforeRead: (String) -> Unit = {}

        fun defineHandler(): Class<*> {
            val bytes = resources.getValue(HANDLER)
            return defineClass(HANDLER.replace('/', '.'), bytes, 0, bytes.size).also { defined = true }
        }

        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (!defined) return super.loadClass(name, resolve)
            loadsAfterDefinition++
            error("Metadata must not request another class load: $name")
        }

        override fun getResourceAsStream(name: String): InputStream? {
            resourceReads += name
            beforeRead(name)
            resourceFailure?.let { throw it }
            return resources[name.removeSuffix(".class")]?.let(openStream)
        }
    }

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
