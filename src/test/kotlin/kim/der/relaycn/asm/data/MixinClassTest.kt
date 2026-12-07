package kim.der.relaycn.asm.data

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.utils.transformer.ClassFileAnnotations
import kim.der.relaycn.asm.utils.transformer.ClassFileSource
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AnnotationNode
import kotlin.test.*

class MixinClassTest {
    @Test
    fun decodesEveryFrameworkAnnotationDefaultFromClassfiles() {
        val source = ResourceOnlyLoader(javaClass.classLoader)
        val parser = ClassFileAnnotations(ClassFileSource.fromLoader(source))
        val contracts = AnnotationContractTest.publicAnnotationDefaultContracts().use { stream ->
            stream.iterator().asSequence().map { it.get()[0] as AnnotationContractTest.AnnotationDefaultContract }
                .map { it.annotation }.toList()
        } + listOf(Argument(0), This(), AllArguments(), Thrown(), Origin(), FieldValue("field"), VolatileField())
        val covered = mutableSetOf<String>()
        for (expected in contracts) {
            // 测试夹具用 Class 定位框架注解；生产解码器只接受描述符。
            val descriptor = Type.getDescriptor(expected.annotationClass.java)
            val key = MixinAnnotations.keys[descriptor] ?: continue
            val node = AnnotationNode(descriptor).apply {
                when (expected) {
                    is Group -> visit("name", expected.name)
                    is Argument -> visit("index", expected.index)
                    is FieldValue -> visit("value", expected.value)
                }
            }
            assertEquals(expected, key.decode(parser.read(node)), descriptor)
            covered += descriptor
        }
        assertEquals(MixinAnnotations.keys.keys, covered)
        assertEquals(0, source.loads)
    }

    @Test
    fun readsUnavailableSignaturesAndBothParameterAnnotationTablesWithoutLoading() {
        val loader = ResourceOnlyLoader(javaClass.classLoader)
        val bytes = classfile()
        val mixin = MixinClass.read(bytes, ClassFileSource.fromLoader(loader))
        val snapshot = bytes.copyOf()
        bytes.fill(0)
        assertContentEquals(snapshot, mixin.bytes())
        mixin.bytes().fill(0)
        assertContentEquals(snapshot, mixin.bytes())
        assertEquals("missing/Handler", mixin.internalName)
        assertEquals(listOf("handle"), mixin.methods.map { it.name })
        val method = mixin.methods.single()
        assertEquals(listOf(Type.LONG_TYPE, Type.getObjectType("missing/Parameter")), method.parameterTypes)
        assertEquals(Type.getObjectType("missing/Result"), method.returnType)
        assertEquals(listOf(Argument(2)), method.parameterAnnotations[0])
        assertEquals(listOf(Local(index = 4)), method.parameterAnnotations[1])
        assertTrue(method.isAnnotationPresent(MixinAnnotations.ASM_INJECT))
        assertEquals(AsmInject(method = "run"), method.getAnnotation(MixinAnnotations.ASM_INJECT))
        assertEquals(Final(), mixin.fields.single().getAnnotation(MixinAnnotations.FINAL))
        assertEquals(0, loader.loads)
    }

    @Test
    fun decodesNonDefaultNestedValuesWithoutSwappingAdjacentParameters() {
        val expected = AsmInject(
            method = "run", target = InjectionPoint.RETURN, cancellable = true, require = 2,
            at = At(InjectionPoint.INVOKE, "owner.call()V", Shift.AFTER, 3, arrayOf("one", "two")),
            ordinal = 4, slice = Slice(At(InjectionPoint.HEAD), At(InjectionPoint.TAIL), "region"),
            allow = 5, expect = 6, inline = true,
        )
        val node = AnnotationNode(MixinAnnotations.ASM_INJECT.descriptor).apply {
            visit("method", "run")
            visitEnum("target", pointDescriptor, "RETURN")
            visit("cancellable", true)
            visit("require", 2)
            visitAnnotation("at", atDescriptor).apply {
                visitEnum("value", pointDescriptor, "INVOKE")
                visit("target", "owner.call()V")
                visitEnum("shift", "Lkim/der/relaycn/asm/api/annotation/Shift;", "AFTER")
                visit("by", 3)
                visitArray("args").apply { visit(null, "one"); visit(null, "two"); visitEnd() }
            }
            visit("ordinal", 4)
            visitAnnotation("slice", "Lkim/der/relaycn/asm/api/annotation/Slice;").apply {
                visitAnnotation("from", atDescriptor).visitEnum("value", pointDescriptor, "HEAD")
                visitAnnotation("to", atDescriptor).visitEnum("value", pointDescriptor, "TAIL")
                visit("id", "region")
            }
            visit("allow", 5)
            visit("expect", 6)
            visit("inline", true)
        }
        val parser = ClassFileAnnotations(ClassFileSource.fromLoader(ResourceOnlyLoader(javaClass.classLoader)))
        assertEquals(expected, MixinAnnotations.ASM_INJECT.decode(parser.read(node)))
    }

    @Test
    fun preservesKotlinFieldUseSiteAndObjectMemberMetadata() {
        val source = ClassFileSource.fromLoader(ResourceOnlyLoader(javaClass.classLoader))
        val name = Type.getInternalName(KotlinHandler::class.java)
        val mixin = MixinClass.read(requireNotNull(source.read(name)), source)
        assertEquals("KotlinHandler", mixin.simpleName)
        assertEquals(mixin.type, mixin.fields.single { it.name == "INSTANCE" }.type)
        assertEquals(Final(), mixin.fields.single { it.name == "state" }.getAnnotation(MixinAnnotations.FINAL))
        val handler = mixin.methods.single { it.name == "handle" }
        assertTrue(handler.modifiers and Opcodes.ACC_STATIC != 0)
        assertEquals(listOf(Argument(0)), handler.parameterAnnotations.single())
    }

    @Test
    fun alignsAnnotationsWhenLeadingSyntheticParameterIsOmitted() {
        val writer = writer()
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "handle", "(Ljava/lang/Object;I)V", null, null)
            .apply {
                visitAnnotableParameterCount(1, true)
                visitParameterAnnotation(0, MixinAnnotations.ARGUMENT.descriptor, true).visit("index", 3)
                visitEnd()
            }
        val mixin = MixinClass.read(writer.toByteArray(), ClassFileSource.fromLoader(javaClass.classLoader))
        assertEquals(listOf(emptyList(), listOf(Argument(3))), mixin.methods.single().parameterAnnotations)
    }

    @Test
    fun metadataCollectionsCannotMutateRegisteredClassfileSnapshot() {
        val source = ClassFileSource.fromLoader(javaClass.classLoader)
        kim.der.relaycn.asm.AsmRegistry.clear()
        try {
            kim.der.relaycn.asm.AsmRegistry.register(classfile(), source)
            val mixin = kim.der.relaycn.asm.AsmRegistry.getForTarget("missing/Target").single().asmClass
            val method = mixin.methods.single()
            val lists = listOf(mixin.methods, mixin.fields, method.parameterTypes, method.declaredAnnotations,
                method.parameterAnnotations, method.parameterAnnotations[0])
            for (list in lists) {
                assertFailsWith<UnsupportedOperationException> { (list as MutableList<*>).clear() }
            }
            assertEquals(1, kim.der.relaycn.asm.AsmRegistry.getForTarget("missing/Target").single().asmClass.methods.size)
        } finally {
            kim.der.relaycn.asm.AsmRegistry.clear()
        }
    }

    @Test
    fun annotationArraysCannotMutateMetadataThroughDirectOrListedAnnotations() {
        val source = ClassFileSource.fromLoader(ResourceOnlyLoader(javaClass.classLoader))
        val bytes = writer().apply {
            visitAnnotation(MixinAnnotations.ASM_MIXIN.descriptor, false).apply {
                visitArray("targets").apply { visit(null, "missing/Target"); visitEnd() }
                visitEnd()
            }
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "handle", "()V", null, null).apply {
                visitAnnotation(MixinAnnotations.ASM_INJECT.descriptor, false).apply {
                    visitAnnotation("at", atDescriptor).apply {
                        visitArray("args").apply { visit(null, "original"); visitEnd() }
                        visitEnd()
                    }
                    visitEnd()
                }
                visitEnd()
            }
        }.toByteArray()
        val mixin = MixinClass.read(bytes, source)
        val method = mixin.methods.single()
        mixin.getAnnotation(MixinAnnotations.ASM_MIXIN)!!.targets[0] = "changed/Target"
        method.getAnnotation(MixinAnnotations.ASM_INJECT)!!.at.args[0] = "changed"
        (method.declaredAnnotations.single() as AsmInject).at.args[0] = "also changed"
        assertContentEquals(arrayOf("missing/Target"), mixin.getAnnotation(MixinAnnotations.ASM_MIXIN)!!.targets)
        assertContentEquals(arrayOf("original"), method.getAnnotation(MixinAnnotations.ASM_INJECT)!!.at.args)
        assertContentEquals(arrayOf("original"), (method.declaredAnnotations.single() as AsmInject).at.args)
    }

    private fun classfile(): ByteArray = writer().apply {
        visitAnnotation(MixinAnnotations.ASM_MIXIN.descriptor, false).visit("value", "missing/Target")
        visitField(Opcodes.ACC_PUBLIC, "value", "Lmissing/Field;", null, null)
            .visitAnnotation(MixinAnnotations.FINAL.descriptor, false)
        visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "handle", "(JLmissing/Parameter;)Lmissing/Result;", null, null)
            .apply {
                visitAnnotation(MixinAnnotations.ASM_INJECT.descriptor, false).visit("method", "run")
                visitAnnotation("Lmissing/UserAnnotation;", true).visit("type", Type.getObjectType("missing/UserType"))
                visitParameterAnnotation(0, MixinAnnotations.ARGUMENT.descriptor, true).visit("index", 2)
                visitParameterAnnotation(1, MixinAnnotations.LOCAL.descriptor, false).visit("index", 4)
                visitEnd()
            }
        visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null).visitEnd()
        visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null).apply {
            visitCode()
            visitInsn(Opcodes.ACONST_NULL)
            visitInsn(Opcodes.ATHROW)
            visitMaxs(1, 0)
            visitEnd()
        }
    }.toByteArray()

    private fun writer(): ClassWriter = ClassWriter(0).apply {
        visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "missing/Handler", null, "java/lang/Object", null)
    }

    private class ResourceOnlyLoader(private val resources: ClassLoader) : ClassLoader(null) {
        var loads = 0
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            loads++
            error("Metadata must not load $name")
        }
        override fun getResourceAsStream(name: String) = resources.getResourceAsStream(name)
    }

    private object KotlinHandler {
        @field:Final
        val state = "value"

        @JvmStatic
        @AsmInject(method = "run")
        fun handle(@Argument(0) value: String): String = value
    }

    companion object {
        private const val pointDescriptor = "Lkim/der/relaycn/asm/api/annotation/InjectionPoint;"
        private const val atDescriptor = "Lkim/der/relaycn/asm/api/annotation/At;"
    }
}
