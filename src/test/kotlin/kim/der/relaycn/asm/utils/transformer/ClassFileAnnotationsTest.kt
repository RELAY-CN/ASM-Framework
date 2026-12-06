package kim.der.relaycn.asm.utils.transformer

import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AnnotationNode
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 默认值、嵌套注解及 class literal 均由未加载的 classfile 描述。 */
class ClassFileAnnotationsTest {
    @Test
    fun readsNestedDefaultsEnumsClassLiteralsAndPrimitiveArraysWithoutReflection() {
        val reads = mutableMapOf<String, Int>()
        val files = definitions()
        val parser = ClassFileAnnotations(ClassFileSource { name ->
            reads[name] = reads.getOrDefault(name, 0) + 1
            files[name]
        })
        repeat(2) {
            val annotation = AnnotationNode("Lfixture/Rule;").apply {
                visit("bridge", Type.getObjectType("missing/Bridge"))
            }
            val values = parser.read(annotation)
            assertEquals(Type.getObjectType("missing/Bridge"), values["bridge"])
            assertEquals(7, values["count"])
            assertEquals(listOf(1, 2), values["indexes"])
            val at = values["at"] as ClassFileAnnotations.Values
            assertEquals("INVOKE", (at["value"] as ClassFileAnnotations.EnumValue).name)
            assertEquals(Type.getObjectType("fixture/Point"), (at["value"] as ClassFileAnnotations.EnumValue).type)
            assertEquals("", at["target"])
        }
        assertEquals(mapOf("fixture/Rule" to 1, "fixture/At" to 1), reads)
    }

    @Test
    fun preservesUseSiteOverridesAndKeepsDefinitionSourcesSeparate() {
        val first = definitions(7)
        val second = definitions(11)
        val annotation = AnnotationNode("Lfixture/Rule;").apply {
            visit("bridge", Type.INT_TYPE)
            visit("count", 0)
        }
        val parser = ClassFileAnnotations(ClassFileSource(first::get))
        assertEquals(0, parser.read(annotation)["count"])
        val defaulted = AnnotationNode("Lfixture/Rule;").apply { visit("bridge", Type.INT_TYPE) }
        assertEquals(7, parser.read(defaulted)["count"])
        assertEquals(11, ClassFileAnnotations(ClassFileSource(second::get)).read(defaulted)["count"])
        assertEquals(7, parser.read(defaulted)["count"])
    }

    @Test
    fun rejectsMissingRequiredUnknownDuplicateAndWrongTypedMembers() {
        val parser = ClassFileAnnotations(ClassFileSource(definitions()::get))
        assertFailsWith<IllegalStateException> { parser.read(AnnotationNode("Lfixture/Rule;")) }
        assertFailsWith<IllegalArgumentException> {
            parser.read(AnnotationNode("Lfixture/Rule;").apply { visit("typo", 1) })
        }
        assertFailsWith<IllegalArgumentException> {
            parser.read(AnnotationNode("Lfixture/Rule;").apply { visit("count", 1); visit("count", 2) })
        }
        assertFailsWith<IllegalArgumentException> {
            parser.read(AnnotationNode("Lfixture/Rule;").apply { visit("bridge", Type.INT_TYPE); visit("count", "wrong") })
        }
    }

    @Test
    fun retriesMissingDefinitionAndRejectsMismatchedResource() {
        val files = mutableMapOf<String, ByteArray>()
        val parser = ClassFileAnnotations(ClassFileSource(files::get))
        val annotation = AnnotationNode("Lfixture/At;")
        assertFailsWith<IllegalStateException> { parser.read(annotation) }
        files["fixture/At"] = definitions().getValue("fixture/Rule")
        assertFailsWith<IllegalStateException> { parser.read(annotation) }
        files.putAll(definitions())
        assertEquals("HEAD", (parser.read(annotation)["value"] as ClassFileAnnotations.EnumValue).name)
    }

    @Test
    fun rejectsWrongClassLiteralAndEnumEncodedAsString() {
        val parser = ClassFileAnnotations(ClassFileSource(definitions()::get))
        assertFailsWith<IllegalArgumentException> {
            parser.read(AnnotationNode("Lfixture/Rule;").apply { visit("bridge", Type.getMethodType("()V")) })
        }
        assertFailsWith<IllegalArgumentException> {
            parser.read(AnnotationNode("Lfixture/At;").apply { visitEnum("target", "Ljava/lang/String;", "HEAD") })
        }
    }

    @Test
    fun rejectsRecursiveDefaultsWithoutOverflowingAndCanReadAfterFailure() {
        val bytes = annotationWriter("fixture/Cycle").apply {
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, "next", "()Lfixture/Cycle;", null, null).apply {
                visitAnnotationDefault().apply { visitAnnotation(null, "Lfixture/Cycle;").visitEnd(); visitEnd() }
                visitEnd()
            }
            visitEnd()
        }.toByteArray()
        val files = definitions().apply { put("fixture/Cycle", bytes) }
        val parser = ClassFileAnnotations(ClassFileSource(files::get))
        assertFailsWith<IllegalStateException> { parser.read(AnnotationNode("Lfixture/Cycle;")) }
        assertEquals("HEAD", (parser.read(AnnotationNode("Lfixture/At;"))["value"] as ClassFileAnnotations.EnumValue).name)
    }

    private fun definitions(count: Int = 7): MutableMap<String, ByteArray> {
        val at = annotationWriter("fixture/At").apply {
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, "value", "()Lfixture/Point;", null, null).apply {
                visitAnnotationDefault().apply { visitEnum(null, "Lfixture/Point;", "HEAD"); visitEnd() }
                visitEnd()
            }
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, "target", "()Ljava/lang/String;", null, null).apply {
                visitAnnotationDefault().apply { visit(null, ""); visitEnd() }
                visitEnd()
            }
            visitEnd()
        }.toByteArray()
        val rule = annotationWriter("fixture/Rule").apply {
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, "bridge", "()Ljava/lang/Class;", null, null).visitEnd()
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, "count", "()I", null, null).apply {
                visitAnnotationDefault().apply { visit(null, count); visitEnd() }
                visitEnd()
            }
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, "indexes", "()[I", null, null).apply {
                visitAnnotationDefault().apply { visit(null, intArrayOf(1, 2)); visitEnd() }
                visitEnd()
            }
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, "at", "()Lfixture/At;", null, null).apply {
                visitAnnotationDefault().apply {
                    visitAnnotation(null, "Lfixture/At;").apply { visitEnum("value", "Lfixture/Point;", "INVOKE"); visitEnd() }
                    visitEnd()
                }
                visitEnd()
            }
            visitEnd()
        }.toByteArray()
        return mutableMapOf("fixture/At" to at, "fixture/Rule" to rule)
    }

    private fun annotationWriter(name: String): ClassWriter = ClassWriter(0).apply {
        visit(Opcodes.V11, Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT or Opcodes.ACC_INTERFACE or Opcodes.ACC_ANNOTATION,
            name, null, "java/lang/Object", arrayOf("java/lang/annotation/Annotation"))
    }
}
