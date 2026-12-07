package kim.der.relaycn.asm

import kim.der.relaycn.asm.support.TestMixins

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.fixture.OperationSemanticsFixtures
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.objectweb.asm.*
import java.lang.invoke.*
import java.util.function.LongUnaryOperator
import kotlin.test.*

/** 每项断言都执行转换后的类，避免只验证生成指令长得正确。 */
class OperationSemanticsTest {
    @AfterEach
    fun clearRegistry() = AsmRegistry.clear()

    @Test
    fun wrapOperationPreservesSuperAndInterfaceDefaultDispatch() {
        val type = transformSubject(DispatchMixin::class.java)
        val instance = type.getConstructor().newInstance()
        assertEquals("base", type.getMethod("callSuper").invoke(instance))
        assertEquals("default", type.getMethod("callDefault").invoke(instance))
    }

    @Test
    fun wrapOperationPreservesPrivateCapturingLambdaCaller() {
        val type = transformSubject(LambdaMixin::class.java)
        val instance = type.getConstructor().newInstance()
        val factory = type.getMethod("lambda", Long::class.javaPrimitiveType)
        val first = factory.invoke(instance, 3L) as LongUnaryOperator
        val second = factory.invoke(instance, 7L) as LongUnaryOperator
        assertEquals(8L, first.applyAsLong(5L))
        assertEquals(12L, second.applyAsLong(5L))
    }

    @Test
    fun wrapOperationLinksEachDynamicCallSiteOnceAndPreservesMutableTargets() {
        bootstrapCalls = 0
        sites.clear()
        val type = transformDynamic(DynamicMixin::class.java)
        val method = type.getMethod("run")
        assertEquals("site-1", method.invoke(null))
        assertEquals("site-1", method.invoke(null))
        assertEquals(1, bootstrapCalls)
        sites.single().target = MethodHandles.constant(String::class.java, "updated")
        MutableCallSite.syncAll(sites.toTypedArray())
        assertEquals("updated", method.invoke(null))
        assertEquals("site-2", type.getMethod("other").invoke(null))
        assertEquals(2, bootstrapCalls)
    }

    @Test
    fun skippingOriginalDoesNotRunDynamicBootstrap() {
        bootstrapCalls = 0
        val type = transformDynamic(SkipDynamicMixin::class.java)
        assertEquals("skipped", type.getMethod("run").invoke(null))
        assertEquals(0, bootstrapCalls)
    }

    @Test
    fun wrapOperationPreservesWideArgumentsAndOriginalExceptionCatch() {
        val type = transformSubject(WideMixin::class.java)
        val instance = type.getConstructor().newInstance()
        assertEquals(10L, type.getMethod("callWide", Long::class.javaPrimitiveType, Double::class.javaPrimitiveType).invoke(instance, 7L, 3.5))
        assertEquals("original", type.getMethod("catchOriginal").invoke(instance))
    }

    @Test
    fun methodOperationKeepsVarargsArrayAndReusesLinkedOperation() {
        VarargsMixin.seen.clear()
        val type = transformSubject(VarargsMixin::class.java)
        val instance = type.getConstructor().newInstance()
        val method = type.getMethod("callVarargs", Array<String>::class.java)
        assertEquals("a,b", method.invoke(instance, arrayOf("a", "b") as Any))
        assertEquals("c", method.invoke(instance, arrayOf("c") as Any))
        assertSame(VarargsMixin.seen[0], VarargsMixin.seen[1])
    }

    @Test
    fun wrapsLegacyClassFilesOnSupportedRuntime() {
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        writer.visit(Opcodes.V1_6, Opcodes.ACC_PUBLIC, "review/LegacySubject", null, "java/lang/Object", null)
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "source", "()Ljava/lang/String;", null, null).apply {
            visitCode()
            visitLdcInsn("legacy")
            visitInsn(Opcodes.ARETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "run", "()Ljava/lang/String;", null, null).apply {
            visitCode()
            visitMethodInsn(Opcodes.INVOKESTATIC, "review/LegacySubject", "source", "()Ljava/lang/String;", false)
            visitInsn(Opcodes.ARETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        writer.visitEnd()
        val type = transform("review/LegacySubject", writer.toByteArray(), LegacyMixin::class.java)
        assertEquals("legacy", type.getMethod("run").invoke(null))
    }

    @Test
    fun wrapMethodPreservesPublicMethodParameterAndTypeAnnotations() {
        val type = transformSubject(MetadataMixin::class.java)
        val method = type.getMethod("annotated", String::class.java)
        assertEquals("method", method.getAnnotation(OperationSemanticsFixtures.Marker::class.java)?.value)
        assertEquals("parameter", method.parameters.single().getAnnotation(OperationSemanticsFixtures.Marker::class.java)?.value)
        assertTrue(method.annotatedReturnType.isAnnotationPresent(OperationSemanticsFixtures.TypeMarker::class.java))
        assertTrue(method.annotatedParameterTypes.single().isAnnotationPresent(OperationSemanticsFixtures.TypeMarker::class.java))
        assertEquals("value", method.invoke(type.getConstructor().newInstance(), "value"))
        assertEquals(1, type.declaredMethods.count { it.isAnnotationPresent(OperationSemanticsFixtures.Marker::class.java) })
    }

    private fun transformSubject(mixin: Class<*>): Class<*> {
        val subject = OperationSemanticsFixtures.Subject::class.java
        val name = Type.getInternalName(subject)
        val bytes = subject.getResourceAsStream("/${name}.class")!!.use { it.readBytes() }
        return transform(name, bytes, mixin)
    }

    private fun transformDynamic(mixin: Class<*>): Class<*> {
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, DYNAMIC_NAME, null, "java/lang/Object", null)
        for (name in listOf("run", "other")) {
            val method = writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, name, "()Ljava/lang/String;", null, null)
            method.visitCode()
            method.visitInvokeDynamicInsn("value", "()Ljava/lang/String;", Handle(
                Opcodes.H_INVOKESTATIC, Type.getInternalName(OperationSemanticsTest::class.java), "bootstrap",
                "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;", false,
            ))
            method.visitInsn(Opcodes.ARETURN)
            method.visitMaxs(0, 0)
            method.visitEnd()
        }
        writer.visitEnd()
        return transform(DYNAMIC_NAME, writer.toByteArray(), mixin)
    }

    private fun transform(name: String, bytes: ByteArray, mixin: Class<*>): Class<*> {
        TestMixins.register(mixin)
        val loader = object : ClassLoader(javaClass.classLoader) {
            fun define(content: ByteArray): Class<*> = defineClass(name.replace('/', '.'), content, 0, content.size)
        }
        return loader.define(AsmProcessor().transform(name, bytes, kim.der.relaycn.asm.utils.transformer.ClassFileSource.fromLoader(loader)))
    }

    @AsmMixin(SUBJECT_NAME)
    object DispatchMixin {
        @JvmStatic @WrapOperation(method = "callSuper()Ljava/lang/String;")
        fun superCall(receiver: Any, operation: Operation<String>): String = operation.call(receiver)
        @JvmStatic @WrapOperation(method = "callDefault()Ljava/lang/String;")
        fun defaultCall(receiver: Any, operation: Operation<String>): String = operation.call(receiver)
    }

    @AsmMixin(SUBJECT_NAME)
    object LambdaMixin {
        @JvmStatic @WrapOperation(method = "lambda(J)Ljava/util/function/LongUnaryOperator;")
        fun lambda(receiver: Any, offset: Long, operation: Operation<LongUnaryOperator>): LongUnaryOperator = operation.call(receiver, offset)
    }

    @AsmMixin(DYNAMIC_NAME)
    object DynamicMixin {
        @JvmStatic @WrapOperation(method = "run()Ljava/lang/String;")
        fun run(operation: Operation<String>): String = operation.call()
        @JvmStatic @WrapOperation(method = "other()Ljava/lang/String;")
        fun other(operation: Operation<String>): String = operation.call()
    }

    @AsmMixin(DYNAMIC_NAME)
    object SkipDynamicMixin {
        @JvmStatic @WrapOperation(method = "run()Ljava/lang/String;")
        fun run(operation: Operation<String>): String = "skipped"
    }

    @AsmMixin(SUBJECT_NAME)
    object WideMixin {
        @JvmStatic @WrapOperation(method = "callWide(JD)J")
        fun wide(value: Long, factor: Double, operation: Operation<Long>): Long = operation.call(value, factor)
        @JvmStatic @WrapOperation(method = "catchOriginal()Ljava/lang/String;")
        fun fail(operation: Operation<Any?>) { operation.call() }
    }

    @AsmMixin(SUBJECT_NAME)
    object VarargsMixin {
        val seen = mutableListOf<Operation<String>>()
        @JvmStatic @WrapOperation(method = "callVarargs([Ljava/lang/String;)Ljava/lang/String;")
        fun join(values: Array<String>, operation: Operation<String>): String {
            seen.add(operation)
            return operation.call(values)
        }
    }

    @AsmMixin("review/LegacySubject")
    object LegacyMixin {
        @JvmStatic @WrapOperation(method = "run()Ljava/lang/String;")
        fun run(operation: Operation<String>): String = operation.call()
        @JvmStatic @WrapMethod(method = "source()Ljava/lang/String;")
        fun source(operation: Operation<String>): String = operation.call()
    }

    @AsmMixin(SUBJECT_NAME)
    object MetadataMixin {
        @JvmStatic @WrapMethod(method = "annotated(Ljava/lang/String;)Ljava/lang/String;")
        fun annotated(value: String, operation: Operation<String>): String = operation.call(value)
    }

    companion object {
        private const val SUBJECT_NAME = "kim/der/relaycn/asm/fixture/OperationSemanticsFixtures\$Subject"
        private const val DYNAMIC_NAME = "review/DynamicSubject"
        private var bootstrapCalls = 0
        private val sites = mutableListOf<MutableCallSite>()

        @JvmStatic
        fun bootstrap(lookup: MethodHandles.Lookup, name: String, type: MethodType): CallSite {
            bootstrapCalls++
            return MutableCallSite(MethodHandles.constant(String::class.java, "site-$bootstrapCalls")).also { sites.add(it) }
        }
    }
}
