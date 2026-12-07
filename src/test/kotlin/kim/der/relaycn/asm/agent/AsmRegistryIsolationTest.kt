package kim.der.relaycn.asm.agent

import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.MixinRegistry
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.ModifyReturnValue
import kim.der.relaycn.asm.data.MixinAnnotations
import kim.der.relaycn.asm.support.TestBytecode
import kim.der.relaycn.asm.support.TestReflection
import kim.der.relaycn.asm.utils.transformer.ClassFileSource
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes.*
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.LdcInsnNode
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.FutureTask
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.*

/** 验证 Agent 的规则作用域，以及目标 loader 实际定义的 Kotlin object 状态。 */
class AsmRegistryIsolationTest {
    @BeforeEach @AfterEach
    fun clear() = AsmRegistry.clear()

    @Test
    fun boundLoadersExecuteIndependentSingletonHandlersWithoutLoadingDuringTransformation() {
        val first = RuntimeLoader(singletonBytes(40))
        val second = RuntimeLoader(singletonBytes(50))
        val loaders = listOf(first, second)
        loaders.forEach { loader ->
            // 注册来源与目标 loader 不同，而且来源只提供资源，禁止任何类型加载。
            val sourceLoader = object : ClassLoader(javaClass.classLoader) {
                override fun getResourceAsStream(name: String): InputStream? =
                    if (name == "$HANDLER.class") ByteArrayInputStream(loader.handler) else super.getResourceAsStream(name)

                override fun loadClass(name: String, resolve: Boolean): Class<*> = error("Metadata loaded $name")
            }
            val registry = MixinRegistry()
            registry.register(loader.handler, ClassFileSource.fromLoader(sourceLoader))
            AsmCore.bindRegistry(loader, registry)
        }
        AsmBootstrap()
        try {
            // 两个加载线程同时转换同名目标，失败通过 Future 传回测试线程。
            val tasks = loaders.map { loader -> FutureTask { loader.loadClass(TARGET.replace('/', '.')) } }
            val threads = tasks.mapIndexed { index, task -> thread(name = "registry-room-$index") { task.run() } }
            val types = try {
                tasks.map { it.get(10, TimeUnit.SECONDS) }
            } finally {
                threads.forEach { it.join(10_000) }
                assertTrue(threads.none { it.isAlive })
            }
            assertNotSame(types[0], types[1])
            loaders.forEach {
                assertFalse(it.handlerDefined, "转换期不应定义或初始化 handler")
                assertEquals(0, it.loadsDuringTransform)
            }

            assertEquals(42, TestReflection.method(types[0], "value()I").invoke(null))
            assertEquals(52, TestReflection.method(types[1], "value()I").invoke(null))
            assertEquals(43, TestReflection.method(types[0], "value()I").invoke(null))
            val firstHandler = first.loadClass(HANDLER.replace('/', '.'))
            val secondHandler = second.loadClass(HANDLER.replace('/', '.'))
            assertSame(first, firstHandler.classLoader)
            assertSame(second, secondHandler.classLoader)
            assertNotSame(TestReflection.staticField(firstHandler, "INSTANCE"), TestReflection.staticField(secondHandler, "INSTANCE"))
            assertEquals(2, TestReflection.staticField(firstHandler, "calls"))
            assertEquals(1, TestReflection.staticField(secondHandler, "calls"))
            assertTrue(AsmRegistry.getForTarget(TARGET).isEmpty())
        } finally {
            loaders.forEach(AsmCore::unbindRegistry)
        }
    }

    @Test
    fun bindingsUseIdentityReplaceDefaultsAndSurviveAgentRecreation() {
        // 故意令 equals/hashCode 相同，避免普通 Map 偶然通过测试。
        val first = EqualLoader(javaClass.classLoader)
        val second = EqualLoader(javaClass.classLoader)
        val child = EqualLoader(first)
        val bytes = targetBytes()
        AsmRegistry.register(overwriteBytes(44), ClassFileSource.fromLoader(javaClass.classLoader))
        val firstRegistry = registry(42)
        val secondRegistry = registry(43)
        AsmBootstrap()
        try {
            assertEquals(44, value(AsmCore.transform(first, TARGET, bytes)))
            AsmCore.bindRegistry(first, firstRegistry)
            AsmCore.bindRegistry(second, secondRegistry)
            assertEquals(42, value(AsmCore.transform(first, TARGET, bytes)))
            assertEquals(43, value(AsmCore.transform(second, TARGET, bytes)))
            assertEquals(44, value(AsmCore.transform(child, TARGET, bytes)), "不继承父 loader 的绑定")

            AsmCore.bindRegistry(first, MixinRegistry())
            assertSame(bytes, AsmCore.transform(first, TARGET, bytes), "空绑定不能混入默认规则")
            AsmCore.bindRegistry(first, firstRegistry)
            val recreatedAgent = AsmBootstrap()
            assertEquals(42, value(recreatedAgent.transform(first, TARGET, null, null, bytes)))
            AsmCore.unbindRegistry(first)
            assertEquals(44, value(AsmCore.transform(first, TARGET, bytes)))
            assertEquals(1, firstRegistry.getForTarget(TARGET).size, "解绑不清理可共享的表")
            assertEquals(43, value(AsmCore.transform(second, TARGET, bytes)))

            AsmCore.bindRegistry(null, registry(45))
            assertEquals(45, value(AsmCore.transform(null, TARGET, bytes)))
            AsmCore.unbindRegistry(null)
            assertEquals(44, value(AsmCore.transform(null, TARGET, bytes)))
            secondRegistry.clear()
            assertSame(bytes, AsmCore.transform(second, TARGET, bytes))
        } finally {
            AsmCore.unbindRegistry(first)
            AsmCore.unbindRegistry(second)
            AsmCore.unbindRegistry(null)
        }
    }

    @Test
    fun replacingBindingDoesNotBlockOrChangeAnInFlightTransformation() {
        val loader = EqualLoader(javaClass.classLoader)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val oldRegistry = MixinRegistry()
        oldRegistry.registerWithPathMatcher(overwriteBytes(42), ClassFileSource.fromLoader(loader)) {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            it == TARGET
        }
        AsmCore.bindRegistry(loader, oldRegistry)
        AsmBootstrap()
        val oldTransform = FutureTask { AsmCore.transform(loader, TARGET, targetBytes()) }
        val worker = thread(name = "registry-in-flight") { oldTransform.run() }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            AsmCore.bindRegistry(loader, registry(43))
            assertEquals(43, value(AsmCore.transform(loader, TARGET, targetBytes())))
            release.countDown()
            assertEquals(42, value(oldTransform.get(5, TimeUnit.SECONDS)))
        } finally {
            release.countDown()
            worker.join(5_000)
            AsmCore.unbindRegistry(loader)
            assertFalse(worker.isAlive)
        }
    }

    private fun registry(value: Int) = MixinRegistry().apply {
        register(overwriteBytes(value), ClassFileSource.fromLoader(javaClass.classLoader))
    }

    private fun value(bytes: ByteArray): Any? =
        TestReflection.method(TestBytecode.verifyAndLoad(bytes), "value()I").invoke(null)

    private fun singletonBytes(seed: Int): ByteArray {
        val original = requireNotNull(javaClass.classLoader.getResourceAsStream("$HANDLER.class")).use { it.readBytes() }
        val node = ClassNode().also { ClassReader(original).accept(it, 0) }
        // 保留 Kotlin 编译器生成的 INSTANCE 与初始化器，仅替换两个环境的业务返回值。
        node.methods.single { it.name == "seed" }.apply {
            instructions.clear()
            instructions.add(LdcInsnNode(seed))
            instructions.add(InsnNode(IRETURN))
            localVariables?.clear()
        }
        return ClassWriter(0).also(node::accept).toByteArray()
    }

    private class EqualLoader(parent: ClassLoader) : ClassLoader(parent) {
        override fun equals(other: Any?): Boolean = other is EqualLoader
        override fun hashCode(): Int = 1
    }

    private class RuntimeLoader(val handler: ByteArray) : ClassLoader(AsmRegistryIsolationTest::class.java.classLoader) {
        private var transforming = false
        var handlerDefined = false
        var loadsDuringTransform = 0

        override fun getResourceAsStream(name: String): InputStream? =
            if (name == "$HANDLER.class") ByteArrayInputStream(handler) else super.getResourceAsStream(name)

        override fun loadClass(name: String, resolve: Boolean): Class<*> = synchronized(getClassLoadingLock(name)) {
            if (transforming) {
                loadsDuringTransform++
                error("Reentrant class load during transformation: $name")
            }
            findLoadedClass(name)?.let { return@synchronized it }
            val bytes = when (name.replace('.', '/')) {
                TARGET -> {
                    transforming = true
                    try {
                        AsmCore.transform(this, TARGET, targetBytes())
                    } finally {
                        transforming = false
                    }
                }
                HANDLER -> handler.also { handlerDefined = true }
                else -> return@synchronized super.loadClass(name, resolve)
            }
            defineClass(name, bytes, 0, bytes.size).also { if (resolve) resolveClass(it) }
        }
    }

    companion object {
        private const val TARGET = "isolated/Target"
        private const val HANDLER = "kim/der/relaycn/asm/agent/IsolatedObjectMixin"

        private fun targetBytes(): ByteArray = ClassWriter(0).apply {
            visit(V11, ACC_PUBLIC, TARGET, null, "java/lang/Object", null)
            visitMethod(ACC_PUBLIC or ACC_STATIC, "value", "()I", null, null).apply {
                visitCode()
                visitInsn(ICONST_1)
                visitInsn(IRETURN)
                visitMaxs(1, 0)
                visitEnd()
            }
            visitEnd()
        }.toByteArray()

        private fun overwriteBytes(value: Int): ByteArray = ClassWriter(0).apply {
            visit(V11, ACC_PUBLIC, "isolated/OverwriteMixin", null, "java/lang/Object", null)
            visitAnnotation(MixinAnnotations.ASM_MIXIN.descriptor, false).apply {
                visit("value", TARGET)
                visitEnd()
            }
            visitMethod(ACC_PUBLIC or ACC_STATIC, "value", "()I", null, null).apply {
                visitAnnotation(MixinAnnotations.OVERWRITE.descriptor, false).apply {
                    visit("method", "value()I")
                    visitEnd()
                }
                visitCode()
                visitLdcInsn(value)
                visitInsn(IRETURN)
                visitMaxs(1, 0)
                visitEnd()
            }
            visitEnd()
        }.toByteArray()
    }
}

/** 每个目标 loader 定义自己的同名 object；没有共享的外部计数器。 */
@AsmMixin("isolated/Target")
object IsolatedObjectMixin {
    var calls = 0

    @ModifyReturnValue(method = "value()I")
    fun modify(original: Int): Int {
        calls++
        return original + seed() + calls
    }

    fun seed(): Int = 40
}
