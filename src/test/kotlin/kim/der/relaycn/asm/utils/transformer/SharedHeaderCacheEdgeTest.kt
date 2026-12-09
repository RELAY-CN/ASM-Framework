package kim.der.relaycn.asm.utils.transformer

import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.ClassNode
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 按 loader 共享类头缓存的边界：当前节点不入缓存、bootstrap 映射、并发查询与 loader 可回收。 */
class SharedHeaderCacheEdgeTest {
    @Test
    fun bootstrapLoaderSharesThePlatformSource() {
        assertSame(ClassFileSource.fromLoader(null), ClassFileSource.fromLoader(ClassLoader.getPlatformClassLoader()))
    }

    @Test
    fun currentNodeHeaderIsNeverWrittenIntoSharedCache() {
        val loader = EdgeLoader(mapOf(TARGET to classBytes(TARGET), IFACE to classBytes(IFACE, isInterface = true)))
        val source = ClassFileSource.fromLoader(loader)
        val rewritten = ClassNode().apply {
            version = Opcodes.V11
            access = Opcodes.ACC_PUBLIC
            name = TARGET
            superName = OBJECT
            interfaces = mutableListOf(IFACE)
        }

        assertTrue(ClassHierarchy(source, rewritten).isAssignableFrom(type(IFACE), type(TARGET)))
        assertEquals(0, loader.reads(TARGET), "当前节点优先，不读取资源")

        // 下一次转换没有当前节点，必须看到资源里的原始继承关系，而不是上次改写后的接口。
        assertFalse(ClassHierarchy(source).isAssignableFrom(type(IFACE), type(TARGET)))
        assertEquals(1, loader.reads(TARGET))
    }

    @Test
    fun concurrentTransformsOnOneLoaderAgreeOnCommonSuperClass() {
        val loader = EdgeLoader(
            mapOf(
                BASE to classBytes(BASE),
                LEFT to classBytes(LEFT, parent = BASE),
                RIGHT to classBytes(RIGHT, parent = BASE),
            ),
        )
        val results = ConcurrentHashMap.newKeySet<String>()
        val failures = AtomicInteger()
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(8) {
                pool.execute {
                    repeat(200) {
                        try {
                            results += ClassHierarchy(ClassFileSource.fromLoader(loader)).commonSuperClass(LEFT, RIGHT)
                        } catch (failure: Throwable) {
                            failures.incrementAndGet()
                        }
                    }
                }
            }
        } finally {
            pool.shutdown()
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        }

        assertEquals(0, failures.get())
        assertEquals(setOf(BASE), results)
        assertEquals(0, loader.classLoads.get())
    }

    @Test
    fun cachedSourceDoesNotKeepItsLoaderAlive() {
        val reference = useLoaderAndDropIt()
        repeat(50) {
            if (reference.get() == null) return
            System.gc()
            Thread.sleep(20)
        }
        assertNull(reference.get(), "共享缓存不应强引用 loader")
    }

    // 独立方法确保调用方栈帧不保留 loader 引用。
    private fun useLoaderAndDropIt(): WeakReference<ClassLoader> {
        val loader = EdgeLoader(mapOf(TARGET to classBytes(TARGET)))
        assertTrue(ClassHierarchy(ClassFileSource.fromLoader(loader)).isAssignableFrom(type(OBJECT), type(TARGET)))
        return WeakReference(loader)
    }

    private class EdgeLoader(private val files: Map<String, ByteArray>) : ClassLoader(null) {
        private val reads = ConcurrentHashMap<String, AtomicInteger>()
        val classLoads = AtomicInteger()

        fun reads(name: String): Int = reads[name]?.get() ?: 0

        override fun getResourceAsStream(name: String): InputStream? {
            val internal = name.removeSuffix(".class")
            val bytes = files[internal] ?: return super.getResourceAsStream(name)
            reads.computeIfAbsent(internal) { AtomicInteger() }.incrementAndGet()
            return ByteArrayInputStream(bytes)
        }

        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            classLoads.incrementAndGet()
            return super.loadClass(name, resolve)
        }
    }

    private fun type(name: String): Type = Type.getObjectType(name)

    private fun classBytes(name: String, parent: String = OBJECT, isInterface: Boolean = false): ByteArray =
        ClassWriter(0).apply {
            val access = Opcodes.ACC_PUBLIC or if (isInterface) Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT else 0
            visit(Opcodes.V11, access, name, null, parent, null)
            visitEnd()
        }.toByteArray()

    private companion object {
        const val PREFIX = "asm/sharededge"
        const val TARGET = "$PREFIX/Target"
        const val IFACE = "$PREFIX/Marker"
        const val BASE = "$PREFIX/Base"
        const val LEFT = "$PREFIX/Left"
        const val RIGHT = "$PREFIX/Right"
        const val OBJECT = "java/lang/Object"
    }
}
