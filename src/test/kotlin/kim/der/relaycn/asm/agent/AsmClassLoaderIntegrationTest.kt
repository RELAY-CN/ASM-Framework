package kim.der.relaycn.asm.agent

import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.data.MixinAnnotations
import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.support.TestReflection
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes.*
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FrameNode
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URL
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.test.*

/** 参考 RW-HPS 的房间字节池和 RWPP/RWML 的扩展依赖委派，执行真实转换后的两个分支。 */
class AsmClassLoaderIntegrationTest {
    @TempDir
    lateinit var directory: Path

    @BeforeEach @AfterEach
    fun clear() = AsmRegistry.clear()

    @Test
    fun sameNamedRoomClassesTransformInsideLoadClassWithoutReentryOrSharedHierarchy() {
        AsmRegistry.register(mixinBytes(), TestMixins.source(javaClass))
        AsmBootstrap()
        val original = Thread.currentThread().contextClassLoader
        val decoy = object : ClassLoader(null) {
            override fun getResourceAsStream(name: String): InputStream = error("Unexpected TCCL resource: $name")
            override fun loadClass(name: String, resolve: Boolean): Class<*> = error("Unexpected TCCL load: $name")
        }
        Thread.currentThread().contextClassLoader = decoy
        try {
            val first = RoomLoader("room/FirstBase", 10)
            val second = RoomLoader("room/SecondBase", 20)
            val firstType = first.loadClass(TARGET.replace('/', '.'))
            val secondType = second.loadClass(TARGET.replace('/', '.'))
            assertNotSame(firstType, secondType)
            assertRoom(first, firstType, 10)
            assertRoom(second, secondType, 20)
            // 两次转换共用同一 agent，但每次层级缓存只能来自各自的房间。
            assertFalse(first.reads.contains("room/SecondBase.class"))
            assertFalse(second.reads.contains("room/FirstBase.class"))
        } finally {
            Thread.currentThread().contextClassLoader = original
        }
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 1, 2])
    fun jarRegistrationHonorsHostDependencyAndLocalResourcesWhileTransformUsesTargetLoader(resourceOwner: Int) {
        val initialMixin = mixinBytes(priority = 1002)
        val hostEntries = if (resourceOwner == 0) mapOf(MIXIN to mixinBytes(priority = 1000)) else emptyMap()
        val dependencyEntries = if (resourceOwner <= 1) mapOf(MIXIN to mixinBytes(priority = 1001)) else emptyMap()
        val hostJar = jar("host", hostEntries)
        val dependencyJar = jar("dependency", dependencyEntries)
        val extensionJar = jar("extension", mapOf(MIXIN to initialMixin))
        URLClassLoader(arrayOf(hostJar), javaClass.classLoader).use { host ->
            URLClassLoader(arrayOf(dependencyJar), null).use { dependency ->
                val resources = mutableListOf<String>()
                // RWML 的资源顺序是宿主、声明依赖、扩展自身。Class 定义与资源委派是独立契约。
                val parent = object : ClassLoader(ClassLoader.getPlatformClassLoader()) {
                    override fun getResource(name: String): URL? {
                        resources += name
                        return host.getResource(name) ?: dependency.getResource(name)
                    }
                }
                object : URLClassLoader(arrayOf(extensionJar), parent) {
                    var metadataOnly = false
                    var extraLoads = 0
                    override fun loadClass(name: String, resolve: Boolean): Class<*> {
                        if (metadataOnly) {
                            extraLoads++
                            error("Metadata must not load $name")
                        }
                        return super.loadClass(name, resolve)
                    }
                }.use { extension ->
                    // 模拟本地定义类但父链可提供同名资源；框架不能从 Class 恢复原始定义字节。
                    val type = extension.loadClass(MIXIN.replace('/', '.'))
                    assertSame(extension, type.classLoader)
                    extension.metadataOnly = true
                    AsmRegistry.register(type)
                    val entry = AsmRegistry.getForTarget(TARGET).single()
                    assertEquals(1000 + resourceOwner, entry.priority)
                    assertContentEquals(mixinBytes(priority = 1000 + resourceOwner), entry.asmClass.bytes())
                    assertTrue(resources.contains("${MixinAnnotations.ASM_MIXIN.descriptor.removePrefix("L").removeSuffix(";")}.class"))
                    assertNull(entry.asmClass.source.read("room/ArchiveBase"))
                    AsmBootstrap()
                    val target = RoomLoader("room/ArchiveBase", 30)
                    assertRoom(target, target.loadClass(TARGET.replace('/', '.')), 30)
                    assertEquals(0, extension.extraLoads)
                }
            }
        }
    }

    private fun assertRoom(loader: RoomLoader, type: Class<*>, expected: Int) {
        assertSame(loader, type.classLoader)
        val choose = TestReflection.method(type, "choose(Z)I")
        assertEquals(expected + 1, choose.invoke(null, true))
        assertEquals(expected + 2, choose.invoke(null, false))
        val node = ClassNode().also { ClassReader(requireNotNull(loader.output)).accept(it, ClassReader.EXPAND_FRAMES) }
        assertFalse(node.methods.any { it.name == "discard" })
        val frames = node.methods.single { it.name == "choose" }.instructions.filterIsInstance<FrameNode>()
        assertTrue(frames.any { loader.base in it.stack.orEmpty() }, "合流帧必须使用房间内的共同父类")
        assertEquals(0, loader.loadsDuringTransform)
        assertEquals(1, loader.reads.count { it == "room/Left.class" })
        assertEquals(1, loader.reads.count { it == "room/Right.class" })
        assertEquals(1, loader.reads.count { it == "${loader.base}.class" })
        assertFalse(loader.reads.contains("$TARGET.class"), "正在定义的目标以传入字节为准")
    }

    private fun jar(name: String, entries: Map<String, ByteArray>): URL {
        val path = directory.resolve("$name.jar")
        JarOutputStream(Files.newOutputStream(path)).use { output ->
            entries.forEach { (internalName, bytes) ->
                output.putNextEntry(JarEntry("$internalName.class"))
                output.write(bytes)
                output.closeEntry()
            }
        }
        return path.toUri().toURL()
    }

    private fun mixinBytes(priority: Int = 1002): ByteArray = ClassWriter(0).apply {
        visit(V11, ACC_PUBLIC, MIXIN, null, "java/lang/Object", null)
        visitAnnotation(MixinAnnotations.ASM_MIXIN.descriptor, false).apply {
            visit("value", TARGET)
            visit("priority", priority)
            visitEnd()
        }
        visitMethod(ACC_PUBLIC or ACC_STATIC, "marker", "()V", null, null).apply {
            visitAnnotation(MixinAnnotations.REMOVE_METHOD.descriptor, false).apply {
                visit("method", "discard()V")
                visitEnd()
            }
            visitCode()
            visitInsn(RETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        visitField(ACC_PUBLIC, "missing", "Lmissing/Dependency;", null, null).visitEnd()
        visitMethod(ACC_STATIC, "<clinit>", "()V", null, null).apply {
            visitCode()
            visitInsn(ACONST_NULL)
            visitInsn(ATHROW)
            visitMaxs(1, 0)
            visitEnd()
        }
        visitEnd()
    }.toByteArray()

    /** loadClass 内调用 agent；转换期间只开放字节池资源，回入加载器立即失败。 */
    private class RoomLoader(val base: String, value: Int) : ClassLoader(ClassLoader.getPlatformClassLoader()) {
        private val files = mapOf(
            base to valueClass(base, "java/lang/Object", value),
            "room/Left" to valueClass("room/Left", base, value + 1),
            "room/Right" to valueClass("room/Right", base, value + 2),
        )
        private var transforming = false
        var loadsDuringTransform = 0
        val reads = mutableListOf<String>()
        var output: ByteArray? = null

        override fun getResourceAsStream(name: String): InputStream? {
            reads += name
            return files[name.removeSuffix(".class")]?.let(::ByteArrayInputStream)
                ?: parent.getResourceAsStream(name)
        }

        override fun loadClass(name: String, resolve: Boolean): Class<*> = synchronized(getClassLoadingLock(name)) {
            if (transforming) {
                loadsDuringTransform++
                error("Reentrant class load during transformation: $name")
            }
            findLoadedClass(name)?.let { return@synchronized it }
            val internalName = name.replace('.', '/')
            val bytes = if (internalName == TARGET) {
                transforming = true
                try {
                    AsmCore.transform(this, TARGET, targetBytes(base)).also { output = it }
                } finally {
                    transforming = false
                }
            } else files[internalName] ?: return@synchronized super.loadClass(name, resolve)
            defineClass(name, bytes, 0, bytes.size).also { if (resolve) resolveClass(it) }
        }
    }

    private companion object {
        const val TARGET = "room/Target"
        const val MIXIN = "extension/RoomMixin"

        fun valueClass(name: String, parent: String, value: Int): ByteArray = ClassWriter(0).apply {
            visit(V11, ACC_PUBLIC or ACC_SUPER, name, null, parent, null)
            visitMethod(ACC_PUBLIC, "<init>", "()V", null, null).apply {
                visitCode()
                visitVarInsn(ALOAD, 0)
                visitMethodInsn(INVOKESPECIAL, parent, "<init>", "()V", false)
                visitInsn(RETURN)
                visitMaxs(1, 1)
                visitEnd()
            }
            visitMethod(ACC_PUBLIC, "value", "()I", null, null).apply {
                visitCode()
                visitIntInsn(BIPUSH, value)
                visitInsn(IRETURN)
                visitMaxs(1, 1)
                visitEnd()
            }
            visitEnd()
        }.toByteArray()

        fun targetBytes(base: String): ByteArray = ClassWriter(ClassWriter.COMPUTE_MAXS).apply {
            visit(V11, ACC_PUBLIC, TARGET, null, "java/lang/Object", null)
            visitMethod(ACC_PUBLIC or ACC_STATIC, "discard", "()V", null, null).apply {
                visitCode()
                visitInsn(RETURN)
                visitMaxs(0, 0)
                visitEnd()
            }
            visitMethod(ACC_PUBLIC or ACC_STATIC, "choose", "(Z)I", null, null).apply {
                visitCode()
                val right = Label()
                val merged = Label()
                visitVarInsn(ILOAD, 0)
                visitJumpInsn(IFEQ, right)
                visitTypeInsn(NEW, "room/Left")
                visitInsn(DUP)
                visitMethodInsn(INVOKESPECIAL, "room/Left", "<init>", "()V", false)
                visitJumpInsn(GOTO, merged)
                visitLabel(right)
                visitTypeInsn(NEW, "room/Right")
                visitInsn(DUP)
                visitMethodInsn(INVOKESPECIAL, "room/Right", "<init>", "()V", false)
                visitLabel(merged)
                visitMethodInsn(INVOKEVIRTUAL, base, "value", "()I", false)
                visitInsn(IRETURN)
                visitMaxs(0, 0)
                visitEnd()
            }
            visitEnd()
        }.toByteArray()
    }
}
