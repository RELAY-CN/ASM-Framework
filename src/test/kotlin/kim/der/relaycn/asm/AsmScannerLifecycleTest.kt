/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.utils.transformer.ClassFileSource

import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.Copy
import kim.der.relaycn.asm.api.annotation.Overwrite
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AsmScannerLifecycleTest {
    @TempDir
    lateinit var directory: Path

    @BeforeEach
    @AfterEach
    fun clearRegistry() {
        AsmRegistry.clear()
    }

    @Test
    fun scannedJarReleasesHandlesBeforeRegistryClears() {
        assertNull(javaClass.classLoader.getResource("$MIXIN.class"))
        val jar = createJar(mixinBytes(42))
        val result = AsmScanner.scanJarWithResult(jar.toFile(), "lifecycle.external")

        assertEquals(listOf(MIXIN.replace('/', '.')), result.registeredClasses)
        assertTrue(result.failures.isEmpty(), result.failures.toString())

        val target = transformAndLoad()
        assertEquals(42, target.getMethod("value").invoke(null))
        assertEquals(21, target.getMethod("copiedValue").invoke(null))
        assertEquals(1, target.getMethod("inlineValue").invoke(null))
        assertEquals(1, target.getField("touches").getInt(null))

        // 注册仍有效时也不能持有 JAR 句柄，Windows 下必须可删除。
        Files.delete(jar)
        AsmRegistry.clear()
        assertTrue(AsmRegistry.getForTarget(TARGET).isEmpty())
    }

    @Test
    fun scannedBytesTakePrecedenceOverSameNamedParentResource() {
        val parentBytes = mixinBytes(7)
        val parent = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> =
                error("Scanning must not load $name")

            override fun getResourceAsStream(name: String): InputStream? =
                if (name == "$MIXIN.class") ByteArrayInputStream(parentBytes) else super.getResourceAsStream(name)
        }
        val jar = createJar(mixinBytes(42))
        val result = scanWithParent(jar, parent)

        assertTrue(result.failures.isEmpty(), result.failures.toString())
        assertTrue(AsmRegistry.getForTarget(TARGET).single().asmClass.bytes().contentEquals(mixinBytes(42)))
        assertEquals(42, transformAndLoad().getMethod("value").invoke(null))
        Files.delete(jar)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "lifecycle.external"])
    fun multiReleaseJarUsesRuntimeSelectedBytecode(packageName: String) {
        val jar = createJar(mixinBytes(42), mixinBytes(7))
        val result = AsmScanner.scanJarWithResult(jar.toFile(), packageName)

        assertTrue(result.failures.isEmpty(), result.failures.toString())
        assertEquals(listOf(MIXIN.replace('/', '.')), result.registeredClasses)
        val mixin = AsmRegistry.getForTarget(TARGET).single().asmClass
        assertTrue(mixin.bytes().contentEquals(mixinBytes(7)))
        assertEquals(7, transformAndLoad().getMethod("value").invoke(null))
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "lifecycle.external"])
    fun multiReleaseJarFindsVersionOnlyMixin(packageName: String) {
        val jar = createJar(null, mixinBytes(7))
        val result = AsmScanner.scanJarWithResult(jar.toFile(), packageName)

        assertTrue(result.failures.isEmpty(), result.failures.toString())
        assertEquals(listOf(MIXIN.replace('/', '.')), result.registeredClasses)
        assertEquals(7, transformAndLoad().getMethod("value").invoke(null))
    }

    @Test
    fun multiReleaseJarIgnoresFutureVersions() {
        val futureVersion = Runtime.version().feature() + 1
        val jar = createJar(
            mixinBytes(42), mixinBytes(7),
            extraClasses = mapOf(
                "META-INF/versions/$futureVersion/$MIXIN.class" to byteArrayOf(0),
                "META-INF/versions/$futureVersion/lifecycle/external/FutureOnly.class" to byteArrayOf(0),
            ),
        )
        val result = AsmScanner.scanJarWithResult(jar.toFile(), "")

        assertTrue(result.failures.isEmpty(), result.failures.toString())
        assertEquals(listOf(MIXIN.replace('/', '.')), result.registeredClasses)
        assertEquals(7, transformAndLoad().getMethod("value").invoke(null))
    }

    @Test
    fun ordinaryJarIgnoresVersionedClassesAndMetadata() {
        val jar = createJar(
            mixinBytes(42), mixinBytes(7),
            extraClasses = mapOf("META-INF/tools/Hidden.class" to byteArrayOf(0)),
            multiRelease = false,
        )
        val result = AsmScanner.scanJarWithResult(jar.toFile(), "")

        assertTrue(result.failures.isEmpty(), result.failures.toString())
        assertEquals(listOf(MIXIN.replace('/', '.')), result.registeredClasses)
        assertTrue(result.skippedClasses.isEmpty())
        assertEquals(42, transformAndLoad().getMethod("value").invoke(null))
    }

    @Test
    fun moduleDescriptorIsNotLoadedAsAClass() {
        val jar = createJar(mixinBytes(42), extraClasses = mapOf("module-info.class" to moduleDescriptorBytes()))
        val result = AsmScanner.scanJarWithResult(jar.toFile(), "")

        assertTrue(result.failures.isEmpty(), result.failures.toString())
        assertEquals(listOf(MIXIN.replace('/', '.')), result.registeredClasses)
        assertTrue(result.skippedClasses.isEmpty())
    }

    @Test
    fun emptyDirectoryPackageScansRootAndNestedClasses() {
        val nestedClass = directory.resolve("$MIXIN.class")
        Files.createDirectories(nestedClass.parent)
        Files.write(nestedClass, mixinBytes(42))
        Files.write(directory.resolve("RootMixin.class"), mixinBytes(7, mixinName = "RootMixin"))
        Files.write(directory.resolve("module-info.class"), moduleDescriptorBytes())
        val metadataClass = directory.resolve("META-INF/versions/11/$MIXIN.class")
        Files.createDirectories(metadataClass.parent)
        Files.write(metadataClass, byteArrayOf(0))
        URLClassLoader(arrayOf(directory.toUri().toURL()), javaClass.classLoader).use { loader ->
            val thread = Thread.currentThread()
            val originalLoader = thread.contextClassLoader
            val result = try {
                thread.contextClassLoader = loader
                AsmScanner.scanDirectoryWithResult(directory.toFile(), "")
            } finally {
                thread.contextClassLoader = originalLoader
            }

            assertTrue(result.failures.isEmpty(), result.failures.toString())
            assertEquals(setOf("RootMixin", MIXIN.replace('/', '.')), result.registeredClasses.toSet())
            assertTrue(result.skippedClasses.isEmpty())
            assertEquals(2, AsmRegistry.getForTarget(TARGET).size)
        }
    }

    @Test
    fun relativePackageDirectoryUsesAnAbsoluteClasspathRoot() {
        val folder = Files.createTempDirectory(Path.of("").toAbsolutePath(), "scannerRelative")
        val packageName = folder.fileName.toString()
        val classfile = folder.resolve("Handler.class")
        try {
            Files.write(classfile, mixinBytes(42, mixinName = "$packageName/Handler"))
            val result = AsmScanner.scanDirectoryWithResult(Path.of(packageName).toFile(), packageName)
            assertTrue(result.failures.isEmpty(), result.failures.toString())
            assertEquals(listOf("$packageName.Handler"), result.registeredClasses)
            assertEquals(42, transformAndLoad().getMethod("value").invoke(null))
        } finally {
            Files.deleteIfExists(classfile)
            Files.delete(folder)
        }
    }

    @Test
    fun pathMatcherCanWaitForJarScanOnAnotherThread() {
        val jar = createJar(mixinBytes(42))
        val executor = Executors.newSingleThreadExecutor()
        TestMixins.registerWithPathMatcher(javaClass) {
            // 使用有超时的等待暴露状态锁被回调占用的问题，失败时仍能释放测试线程。
            val scan = executor.submit<AsmScanResult> {
                AsmScanner.scanJarWithResult(jar.toFile(), "lifecycle.external")
            }.get(5, TimeUnit.SECONDS)
            assertTrue(scan.failures.isEmpty(), scan.failures.toString())
            false
        }
        try {
            assertTrue(AsmRegistry.getForTarget(TARGET).isEmpty())
            assertEquals(listOf(MIXIN.replace('/', '.')), AsmRegistry.getForTarget(TARGET).map { it.asmClass.name })
            assertEquals(42, transformAndLoad().getMethod("value").invoke(null))
        } finally {
            executor.shutdown()
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun scanningSameJarTwiceKeepsOneRegistration() {
        val jar = createJar(mixinBytes(42))
        var firstSource: ClassFileSource? = null
        repeat(2) { index ->
            val source = if (index == 0) jar else directory.resolve(".").resolve(jar.fileName)
            val result = AsmScanner.scanJarWithResult(source.toFile(), "lifecycle.external")
            assertTrue(result.failures.isEmpty(), result.failures.toString())
            val registeredSource = AsmRegistry.getForTarget(TARGET).single().asmClass.source
            if (index == 0) firstSource = registeredSource else assertSame(firstSource, registeredSource)
        }

        assertEquals(1, AsmRegistry.getForTarget(TARGET).size)
        val target = transformAndLoad()
        assertEquals(1, target.getMethod("inlineValue").invoke(null))
        assertEquals(1, target.getField("touches").getInt(null))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun scanningAndClearingOneRegistryDoesNotChangeAnother(fromJar: Boolean) {
        val first = MixinRegistry()
        val second = MixinRegistry()
        val classfile = directory.resolve("$MIXIN.class")
        Files.createDirectories(classfile.parent)
        fun write(value: Int) {
            if (fromJar) createJar(mixinBytes(value)) else Files.write(classfile, mixinBytes(value))
        }
        fun scan(registry: MixinRegistry): AsmScanResult = if (fromJar) {
            AsmScanner.scanJarWithResult(directory.resolve("mixin.jar").toFile(), "lifecycle.external", registry)
        } else {
            AsmScanner.scanDirectoryWithResult(classfile.parent.toFile(), "lifecycle.external", registry)
        }
        write(42)
        for (registry in listOf(first, first, second)) {
            assertTrue(scan(registry).failures.isEmpty())
            assertEquals(1, registry.getForTarget(TARGET).size)
        }
        val secondSource = second.getForTarget(TARGET).single().asmClass.source
        assertNotSame(first.getForTarget(TARGET).single().asmClass.source, secondSource)
        first.clear()
        assertTrue(first.getForTarget(TARGET).isEmpty())
        assertSame(secondSource, second.getForTarget(TARGET).single().asmClass.source)
        write(7)
        assertTrue(scan(first).failures.isEmpty())
        assertEquals(7, transformAndLoad(registry = first).getMethod("value").invoke(null))
        assertEquals(42, transformAndLoad(registry = second).getMethod("value").invoke(null))
        val target = transformAndLoad(registry = second)
        assertEquals(1, target.getMethod("inlineValue").invoke(null))
        assertEquals(1, target.getField("touches").getInt(null), "重复扫描不能叠加 handler")
        assertTrue(AsmRegistry.getForTarget(TARGET).isEmpty())
    }

    @Test
    fun scannedMixinResolvesDependenciesOutsideScannedPackage() {
        val jar = createJar(
            mixinBytes(42, withDependencies = true),
            extraClasses = dependencyClasses(),
        )
        val result = AsmScanner.scanJarWithResult(jar.toFile(), "lifecycle.external")

        assertEquals(listOf(MIXIN.replace('/', '.')), result.registeredClasses)
        assertTrue(result.failures.isEmpty(), result.failures.toString())
        // 扫描只读取资源；执行生成代码时，由宿主显式提供 handler 的运行时加载器。
        URLClassLoader(arrayOf(jar.toUri().toURL()), javaClass.classLoader).use { runtime ->
            val target = transformAndLoad(runtime)
            assertEquals(42, target.getMethod("value").invoke(null))
            assertEquals(1, target.getMethod("dependencyValue").invoke(null))
            val runtimeHelper = runtime.loadClass(RUNTIME_HELPER.replace('/', '.'))
            assertEquals(1, TestReflection.staticField(runtimeHelper, "calls"))
            val mixin = runtime.loadClass(MIXIN.replace('/', '.'))
            assertEquals(73, TestReflection.method(mixin, "dependentValue()I").invoke(null))
        }
    }

    @Test
    fun clearingRegistryAllowsReloadingUpdatedJar() {
        val jar = createJar(mixinBytes(42))
        AsmScanner.scanJarWithResult(jar.toFile(), "lifecycle.external")
        val original = AsmRegistry.getForTarget(TARGET).single().asmClass

        AsmRegistry.clear()
        assertTrue(AsmRegistry.getForTarget(TARGET).isEmpty())
        createJar(mixinBytes(7))
        val result = AsmScanner.scanJarWithResult(jar.toFile(), "lifecycle.external")

        assertTrue(result.failures.isEmpty(), result.failures.toString())
        assertNotSame(original.source, AsmRegistry.getForTarget(TARGET).single().asmClass.source)
        assertEquals(7, transformAndLoad().getMethod("value").invoke(null))
    }

    @Test
    fun differentParentsRemainIsolatedAndAreNotClosedByRegistry() {
        val jar = createJar(mixinBytes(42))
        TrackingParent(javaClass.classLoader).use { first ->
            TrackingParent(javaClass.classLoader).use { second ->
                assertTrue(scanWithParent(jar, first).failures.isEmpty())
                assertTrue(scanWithParent(jar, second).failures.isEmpty())
                val entries = AsmRegistry.getForTarget(TARGET)
                assertEquals(2, entries.size)
                assertNotSame(entries[0].asmClass, entries[1].asmClass)
                assertNotSame(entries[0].asmClass.source, entries[1].asmClass.source)

                AsmRegistry.clear()
                assertFalse(first.closed)
                assertFalse(second.closed)
                assertTrue(AsmRegistry.getForTarget(TARGET).isEmpty())
            }
        }
    }

    @Test
    fun scanWithoutMatchesDoesNotRetainLoader() {
        val jar = createJar(mixinBytes(42))
        repeat(5) {
            val result = AsmScanner.scanJarWithResult(jar.toFile(), "lifecycle.missing")
            assertTrue(result.registeredClasses.isEmpty())
            assertTrue(result.failures.isEmpty())
        }

        assertEquals(0, scannerSourceCount())
        Files.delete(jar)
    }

    @Test
    fun retriesFailedScanAfterAnnotationDependencyBecomesAvailable() {
        val jar = createJar(mixinBytes(42))
        var dependencyAvailable = false
        val parent = object : ClassLoader(javaClass.classLoader) {
            override fun getResourceAsStream(name: String): InputStream? =
                if (!dependencyAvailable && name == "kim/der/relaycn/asm/api/annotation/Overwrite.class") {
                    null
                } else {
                    super.getResourceAsStream(name)
                }

            override fun loadClass(name: String, resolve: Boolean): Class<*> = error("Unexpected loadClass: $name")
        }
        val failed = scanWithParent(jar, parent)
        assertEquals(MIXIN.replace('/', '.'), failed.failures.single().className)
        assertTrue(failed.registeredClasses.isEmpty())
        assertTrue(AsmRegistry.getForTarget(TARGET).isEmpty())
        assertEquals(0, scannerSourceCount())

        // 沿用同一路径和入口 loader，失败后不 clear，恢复依赖即可重试且不能叠加 handler。
        dependencyAvailable = true
        repeat(2) {
            val retried = scanWithParent(jar, parent)
            assertTrue(retried.failures.isEmpty(), retried.failures.toString())
            assertEquals(listOf(MIXIN.replace('/', '.')), retried.registeredClasses)
        }
        assertEquals(1, scannerSourceCount())
        assertEquals(1, AsmRegistry.getForTarget(TARGET).size)
        val target = transformAndLoad()
        assertEquals(42, target.getMethod("value").invoke(null))
        assertEquals(1, target.getMethod("inlineValue").invoke(null))
        assertEquals(1, target.getField("touches").getInt(null))
    }

    @Test
    fun unmarkedClassDoesNotReadMemberAnnotationDependencies() {
        val bytes = ClassWriter(0).apply {
            visit(Opcodes.V11, Opcodes.ACC_PUBLIC, MIXIN, null, "java/lang/Object", null)
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "unused", "(I)V", null, null).apply {
                visitParameterAnnotation(0, "Lkim/der/relaycn/asm/api/annotation/Argument;", false).visit("index", 0)
                visitCode()
                visitInsn(Opcodes.RETURN)
                visitMaxs(0, 1)
            }
        }.toByteArray()
        val parent = object : ClassLoader(null) {
            override fun getResourceAsStream(name: String): InputStream? = error("Unmarked class must not read $name")
            override fun loadClass(name: String, resolve: Boolean): Class<*> = error("Unexpected loadClass: $name")
        }
        val result = scanWithParent(createJar(bytes), parent)
        assertTrue(result.failures.isEmpty(), result.failures.toString())
        assertEquals(listOf(MIXIN.replace('/', '.')), result.skippedClasses)
        assertTrue(result.registeredClasses.isEmpty())
        AsmRegistry.register(bytes, ClassFileSource { error("Unmarked class must not read $it") })
        assertTrue(AsmRegistry.getForTarget(TARGET).isEmpty())
    }

    @Test
    fun resourceReadingDoesNotBlockRegistryQueriesOnAnotherThread() {
        val jar = createJar(mixinBytes(42))
        val executor = Executors.newSingleThreadExecutor()
        var read = false
        val parent = object : ClassLoader(javaClass.classLoader) {
            override fun getResourceAsStream(name: String): InputStream? {
                if (name == "kim/der/relaycn/asm/api/annotation/AsmMixin.class") {
                    read = true
                    // 资源回调可能间接触发另一个 agent 线程查询注册表。
                    executor.submit<Boolean> { AsmRegistry.getForTarget(TARGET).isEmpty() }.get(5, TimeUnit.SECONDS)
                }
                return super.getResourceAsStream(name)
            }
            override fun loadClass(name: String, resolve: Boolean): Class<*> = error("Unexpected loadClass: $name")
        }

        val result = try {
            scanWithParent(jar, parent)
        } finally {
            executor.shutdown()
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        }
        assertTrue(result.failures.isEmpty(), result.failures.toString())
        assertEquals(listOf(MIXIN.replace('/', '.')), result.registeredClasses)
        assertTrue(read, "资源读取钩子必须实际执行，避免并发测试空跑")
    }

    @Test
    fun clearingRegistryWaitsForActiveJarScan() {
        val jar = createJar(mixinBytes(42))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val clearStarted = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        val parent = object : ClassLoader(javaClass.classLoader) {
            override fun getResourceAsStream(name: String): InputStream? {
                if (name == "kim/der/relaycn/asm/api/annotation/AsmMixin.class") {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }
                return super.getResourceAsStream(name)
            }
            override fun loadClass(name: String, resolve: Boolean): Class<*> = error("Unexpected loadClass: $name")
        }
        try {
            val scanning = executor.submit<AsmScanResult> { scanWithParent(jar, parent) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val clearing = executor.submit {
                clearStarted.countDown()
                AsmRegistry.clear()
            }
            assertTrue(clearStarted.await(5, TimeUnit.SECONDS))
            assertFailsWith<TimeoutException> { clearing.get(200, TimeUnit.MILLISECONDS) }
            release.countDown()
            assertTrue(scanning.get(5, TimeUnit.SECONDS).failures.isEmpty())
            clearing.get(5, TimeUnit.SECONDS)
            assertTrue(AsmRegistry.getForTarget(TARGET).isEmpty())
            assertEquals(0, scannerSourceCount())
        } finally {
            release.countDown()
            executor.shutdown()
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun registeredMixinsRemainUsableAfterAnotherEntryFails() {
        val jar = createJar(
            mixinBytes(42, withDependencies = true),
            extraClasses = dependencyClasses() + ("lifecycle/external/Broken.class" to byteArrayOf(0)),
        )
        val result = AsmScanner.scanJarWithResult(jar.toFile(), "lifecycle.external")

        assertEquals(listOf(MIXIN.replace('/', '.')), result.registeredClasses)
        assertEquals("lifecycle.external.Broken", result.failures.single().className)
        URLClassLoader(arrayOf(jar.toUri().toURL()), javaClass.classLoader).use { runtime ->
            val target = transformAndLoad(runtime)
            assertEquals(42, target.getMethod("value").invoke(null))
            assertEquals(1, target.getMethod("dependencyValue").invoke(null))
        }
    }

    private fun createJar(
        bytes: ByteArray?,
        versionedBytes: ByteArray? = null,
        extraClasses: Map<String, ByteArray> = emptyMap(),
        multiRelease: Boolean = versionedBytes != null,
    ): Path {
        val jar = directory.resolve("mixin.jar")
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            if (multiRelease) mainAttributes[Attributes.Name.MULTI_RELEASE] = "true"
        }
        JarOutputStream(Files.newOutputStream(jar), manifest).use { output ->
            if (bytes != null) {
                output.putNextEntry(JarEntry("$MIXIN.class"))
                output.write(bytes)
                output.closeEntry()
            }
            if (versionedBytes != null) {
                output.putNextEntry(JarEntry("META-INF/versions/11/$MIXIN.class"))
                output.write(versionedBytes)
                output.closeEntry()
            }
            extraClasses.forEach { (name, classBytes) ->
                output.putNextEntry(JarEntry(name))
                output.write(classBytes)
                output.closeEntry()
            }
        }
        return jar
    }

    private fun moduleDescriptorBytes(): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V11, Opcodes.ACC_MODULE, "module-info", null, null, null)
        writer.visitModule("lifecycle.fixture", 0, null).apply {
            visitRequire("java.base", Opcodes.ACC_MANDATED, null)
            visitEnd()
        }
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun mixinBytes(value: Int, withDependencies: Boolean = false, mixinName: String = MIXIN): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, mixinName, null, "java/lang/Object", null)
        writer.visitAnnotation(Type.getDescriptor(AsmMixin::class.java), true).apply {
            visit("value", TARGET)
            visitEnd()
        }
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "value", "()I", null, null).apply {
            visitAnnotation(Type.getDescriptor(Overwrite::class.java), true).apply {
                visit("method", "value()I")
                visitEnd()
            }
            visitCode()
            visitLdcInsn(value)
            visitInsn(Opcodes.IRETURN)
            visitMaxs(1, 0)
            visitEnd()
        }
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "copiedValue", "()I", null, null).apply {
            visitAnnotation(Type.getDescriptor(Copy::class.java), true).visitEnd()
            visitCode()
            visitLdcInsn(21)
            visitInsn(Opcodes.IRETURN)
            visitMaxs(1, 0)
            visitEnd()
        }
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "beforeInline", "()V", null, null).apply {
            visitAnnotation(Type.getDescriptor(AsmInject::class.java), true).apply {
                visit("method", "inlineValue()I")
                visit("inline", true)
                visitEnd()
            }
            visitCode()
            visitFieldInsn(Opcodes.GETSTATIC, TARGET, "touches", "I")
            visitInsn(Opcodes.ICONST_1)
            visitInsn(Opcodes.IADD)
            visitFieldInsn(Opcodes.PUTSTATIC, TARGET, "touches", "I")
            visitInsn(Opcodes.RETURN)
            visitMaxs(2, 0)
            visitEnd()
        }
        if (withDependencies) {
            writer.visitMethod(
                Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "identity", "(L$HELPER;)L$HELPER;", null, null,
            ).apply {
                visitCode()
                visitVarInsn(Opcodes.ALOAD, 0)
                visitInsn(Opcodes.ARETURN)
                visitMaxs(1, 1)
                visitEnd()
            }
            writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "dependentValue", "()I", null, null).apply {
                visitCode()
                visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_HELPER, "value", "()I", false)
                visitInsn(Opcodes.IRETURN)
                visitMaxs(1, 0)
                visitEnd()
            }
            writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "beforeDependency", "()V", null, null).apply {
                visitAnnotation(Type.getDescriptor(AsmInject::class.java), true).apply {
                    visit("method", "dependencyValue()I")
                    visitEnd()
                }
                visitCode()
                visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_HELPER, "value", "()I", false)
                visitInsn(Opcodes.POP)
                visitInsn(Opcodes.RETURN)
                visitMaxs(1, 0)
                visitEnd()
            }
        }
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun dependencyClasses(): Map<String, ByteArray> =
        mapOf("$HELPER.class" to helperBytes(HELPER), "$RUNTIME_HELPER.class" to helperBytes(RUNTIME_HELPER))

    private fun helperBytes(name: String): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null)
        writer.visitField(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "calls", "I", null, null).visitEnd()
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "value", "()I", null, null).apply {
            visitCode()
            visitFieldInsn(Opcodes.GETSTATIC, name, "calls", "I")
            visitInsn(Opcodes.ICONST_1)
            visitInsn(Opcodes.IADD)
            visitFieldInsn(Opcodes.PUTSTATIC, name, "calls", "I")
            visitLdcInsn(73)
            visitInsn(Opcodes.IRETURN)
            visitMaxs(2, 0)
            visitEnd()
        }
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun transformAndLoad(
        parent: ClassLoader = javaClass.classLoader,
        registry: MixinRegistry = AsmRegistry.defaultRegistry,
    ): Class<*> {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, TARGET, null, "java/lang/Object", null)
        writer.visitField(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "touches", "I", null, null).visitEnd()
        for (name in listOf("value", "inlineValue", "dependencyValue")) {
            writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, name, "()I", null, null).apply {
                visitCode()
                visitInsn(Opcodes.ICONST_1)
                visitInsn(Opcodes.IRETURN)
                visitMaxs(1, 0)
                visitEnd()
            }
        }
        writer.visitEnd()
        val bytes = AsmProcessor(registry).transform(TARGET, writer.toByteArray(), ClassFileSource.fromLoader(parent))
        return object : ClassLoader(parent) {
            fun loadTarget(): Class<*> = defineClass(TARGET.replace('/', '.'), bytes, 0, bytes.size)
        }.loadTarget()
    }

    private fun scanWithParent(jar: Path, parent: ClassLoader): AsmScanResult {
        val thread = Thread.currentThread()
        val originalLoader = thread.contextClassLoader
        return try {
            thread.contextClassLoader = parent
            AsmScanner.scanJarWithResult(jar.toFile(), "lifecycle.external")
        } finally {
            thread.contextClassLoader = originalLoader
        }
    }

    // 仅核验空扫描不会保留入口 loader；无须为内部缓存增加生产 API。
    private fun scannerSourceCount(): Int =
        (TestReflection.instanceField(AsmRegistry.defaultRegistry, "scannedSources") as Map<*, *>)
            .values.sumOf { (it as Map<*, *>).size }

    private class TrackingParent(parent: ClassLoader) : URLClassLoader(emptyArray(), parent) {
        var closed = false
            private set

        override fun close() {
            closed = true
            super.close()
        }
    }

    companion object {
        private const val MIXIN = "lifecycle/external/JarMixin"
        private const val TARGET = "lifecycle/JarTarget"
        private const val HELPER = "lifecycle/support/Helper"
        private const val RUNTIME_HELPER = "lifecycle/runtime/Helper"
    }
}
