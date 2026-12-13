package kim.der.relaycn.asm.utils.transformer

import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AnnotationNode
import java.util.Collections
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/** 默认值、嵌套注解及 class literal 均由未加载的 classfile 描述。 */
class ClassFileAnnotationsTest {
    private annotation class PrimitiveArrays(
        val flags: BooleanArray = [],
        val bytes: ByteArray = [],
        val chars: CharArray = [],
        val shorts: ShortArray = [],
        val ints: IntArray = [],
        val longs: LongArray = [],
        val floats: FloatArray = [],
        val doubles: DoubleArray = [],
    )

    private annotation class NestedArrays(
        val groups: Array<PrimitiveArrays> = [PrimitiveArrays(ints = [1, 2]), PrimitiveArrays(ints = [3, 4])],
    )

    @Test
    fun decodedArraysAreReadOnlyAtEveryNestingLevel() {
        val type = NestedArrays::class.java
        val parser = ClassFileAnnotations(ClassFileSource.fromLoader(type.classLoader))
        val values = parser.read(AnnotationNode(Type.getDescriptor(type)))
        val groups = values["groups"] as List<*>
        val first = groups.first() as ClassFileAnnotations.Values
        assertFailsWith<UnsupportedOperationException> { Collections.swap(groups, 0, 1) }
        assertFailsWith<UnsupportedOperationException> { Collections.swap(first["ints"] as List<*>, 0, 1) }
        assertEquals(listOf(listOf(1, 2), listOf(3, 4)), groups.map { (it as ClassFileAnnotations.Values)["ints"] })
        val invalid = AnnotationNode(Type.getDescriptor(type)).apply { this.values = mutableListOf("groups", intArrayOf()) }
        assertFailsWith<IllegalArgumentException> { parser.read(invalid) }
    }

    @Test
    fun concurrentReadsShareNonEmptyDefaultsAndKeepOverridesSeparate() {
        val files = definitions()
        val reads = AtomicInteger()
        val parser = ClassFileAnnotations(ClassFileSource { name ->
            reads.incrementAndGet()
            files[name]
        })
        val start = CyclicBarrier(4)
        val tasks = List(start.parties) { index ->
            val task = FutureTask {
                val rule = AnnotationNode("Lfixture/Rule;").apply {
                    visit("bridge", Type.INT_TYPE)
                    visit("count", index)
                }
                start.await(5, TimeUnit.SECONDS)
                parser.read(rule)
            }
            thread(name = "annotation-reader-$index", isDaemon = true) { task.run() }
            task
        }
        val results = tasks.map { it.get(10, TimeUnit.SECONDS) }
        assertEquals(2, reads.get())
        assertEquals(listOf(1, 2), results.first()["indexes"])
        results.forEachIndexed { index, result ->
            assertEquals(index, result["count"])
            assertSame(results.first()["indexes"], result["indexes"])
        }
    }

    @Test
    fun suppliedArraysAreReadOnlySnapshotsAndInvalidOverridesNeverUseTheDefault() {
        val type = PrimitiveArrays::class.java
        val parser = ClassFileAnnotations(ClassFileSource.fromLoader(type.classLoader))
        val raw = intArrayOf(1, 2)
        val node = AnnotationNode(Type.getDescriptor(type)).apply { values = mutableListOf("ints", raw) }
        val snapshot = parser.read(node)["ints"] as List<*>
        raw[0] = 3
        assertFailsWith<UnsupportedOperationException> { Collections.swap(snapshot, 0, 1) }
        assertEquals(listOf(1, 2), snapshot)
        assertEquals(listOf(3, 2), parser.read(node)["ints"])
        node.values[1] = null
        assertFailsWith<IllegalArgumentException> { parser.read(node) }
    }

    @Test
    fun decodesPrimitiveArrayDefaultsAndChecksTheTypeOfEachSuppliedElement() {
        val type = PrimitiveArrays::class.java
        val descriptor = Type.getDescriptor(type)
        val parser = ClassFileAnnotations(ClassFileSource.fromLoader(type.classLoader))
        val defaults = parser.read(AnnotationNode(descriptor))
        val samples = listOf(
            Triple("flags", booleanArrayOf(true, false), listOf(true, false)),
            Triple("bytes", byteArrayOf(-1, 2), listOf<Byte>(-1, 2)),
            Triple("chars", charArrayOf('甲', 'a'), listOf('甲', 'a')),
            Triple("shorts", shortArrayOf(-400, 300), listOf<Short>(-400, 300)),
            Triple("ints", intArrayOf(-17, 42), listOf(-17, 42)),
            Triple("longs", longArrayOf(Long.MIN_VALUE, 1L), listOf(Long.MIN_VALUE, 1L)),
            Triple("floats", floatArrayOf(-0.5f, 1.25f), listOf(-0.5f, 1.25f)),
            Triple("doubles", doubleArrayOf(-2.5, 0.75), listOf(-2.5, 0.75)),
        )
        for ((name, array, expected) in samples) {
            assertEquals(emptyList<Any>(), defaults[name], name)
            val visited = AnnotationNode(descriptor).apply { visit(name, array) }
            assertEquals(expected, parser.read(visited)[name], name)

            // ASM 的 visit 会转成 List，直接构造树节点的调用方也可以提供 JVM 数组。
            val raw = AnnotationNode(descriptor).apply { values = mutableListOf(name, array) }
            assertEquals(expected, parser.read(raw)[name], name)
            raw.values[1] = if (array is IntArray) longArrayOf() else intArrayOf()
            assertFailsWith<IllegalArgumentException>(name) { parser.read(raw) }
            val wrong = AnnotationNode(descriptor).apply { visitArray(name).visit(null, "wrong") }
            assertFailsWith<IllegalArgumentException>(name) { parser.read(wrong) }
        }
    }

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
    fun nestedDefaultCanBeRetriedAndOverriddenAfterItIsRead() {
        val files = definitions()
        val at = files.remove("fixture/At")!!
        val parser = ClassFileAnnotations(ClassFileSource(files::get))
        val rule = AnnotationNode("Lfixture/Rule;").apply { visit("bridge", Type.INT_TYPE) }
        assertFailsWith<IllegalStateException> { parser.read(rule) }
        files["fixture/At"] = at

        val defaultAt = parser.read(rule)["at"] as ClassFileAnnotations.Values
        assertEquals("INVOKE", (defaultAt["value"] as ClassFileAnnotations.EnumValue).name)
        rule.visitAnnotation("at", "Lfixture/At;").visit("target", "override")
        val overrideAt = parser.read(rule)["at"] as ClassFileAnnotations.Values
        assertEquals("HEAD", (overrideAt["value"] as ClassFileAnnotations.EnumValue).name)
        assertEquals("override", overrideAt["target"])
        assertEquals("", defaultAt["target"])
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
            parser.read(AnnotationNode("Lfixture/Rule;").apply { visit("bridge", "java.lang.String") })
        }
        assertFailsWith<IllegalArgumentException> {
            parser.read(AnnotationNode("Lfixture/Rule;").apply { visit("bridge", Type.getMethodType("()V")) })
        }
        assertFailsWith<IllegalArgumentException> {
            parser.read(AnnotationNode("Lfixture/At;").apply { visitEnum("target", "Ljava/lang/String;", "HEAD") })
        }
    }

    @Test
    fun malformedOverridesAreRejectedEvenAfterDefaultsAreCached() {
        val parser = ClassFileAnnotations(ClassFileSource(definitions()::get))
        val node = AnnotationNode("Lfixture/Rule;").apply { visit("bridge", Type.INT_TYPE) }
        val defaults = parser.read(node)
        assertFailsWith<IllegalStateException> { defaults["unknown"] }

        node.values.add("count")
        assertFailsWith<IllegalArgumentException> { parser.read(node) }
        node.values[2] = 42
        node.values.add(1)
        assertFailsWith<IllegalStateException> { parser.read(node) }
        node.values[2] = "indexes"
        node.values[3] = listOf(1, null)
        assertFailsWith<IllegalArgumentException> { parser.read(node) }
        node.values[2] = "at"
        node.values[3] = AnnotationNode("Lfixture/Other;")
        assertFailsWith<IllegalStateException> { parser.read(node) }
        node.values[3] = AnnotationNode("Lfixture/At;")
        val at = parser.read(node)["at"] as ClassFileAnnotations.Values
        assertEquals("HEAD", (at["value"] as ClassFileAnnotations.EnumValue).name)
        assertEquals(listOf(1, 2), defaults["indexes"])
    }

    @Test
    fun rejectsMalformedEnumTuplesWithoutReplacingTheDefault() {
        val parser = ClassFileAnnotations(ClassFileSource(definitions()::get))
        val at = AnnotationNode("Lfixture/At;")
        val default = parser.read(at)["value"]
        val invalidValues = listOf(
            "HEAD", arrayOf("HEAD"), arrayOf("Lother/Point;", "HEAD"), arrayOf<Any>("Lfixture/Point;", 1),
        )
        for (invalid in invalidValues) {
            at.values = mutableListOf("value", invalid)
            assertFailsWith<IllegalStateException> { parser.read(at) }
        }
        at.values = null
        assertEquals(default, parser.read(at)["value"])
    }

    @Test
    fun rejectsSupplyingAValueToAVoidMember() {
        val bytes = annotationWriter("fixture/Invalid").apply {
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, "value", "()V", null, null).visitEnd()
            visitEnd()
        }.toByteArray()
        val parser = ClassFileAnnotations(ClassFileSource { bytes })
        val invalid = AnnotationNode("Lfixture/Invalid;").apply { visit("value", 0) }
        assertFailsWith<IllegalArgumentException> { parser.read(invalid) }
    }

    @Test
    fun rejectsNonAnnotationTypesAndParameterizedMembersBeforeCachingTheirDefinitions() {
        val files = definitions()
        val valid = files.getValue("fixture/At")
        val parser = ClassFileAnnotations(ClassFileSource(files::get))
        val at = AnnotationNode("Lfixture/At;")
        assertFailsWith<IllegalArgumentException> { parser.read(AnnotationNode("[I")) }
        files["fixture/At"] = ClassWriter(0).apply {
            visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "fixture/At", null, "java/lang/Object", null)
            visitEnd()
        }.toByteArray()
        assertFailsWith<IllegalStateException> { parser.read(at) }
        files["fixture/At"] = annotationWriter("fixture/At").apply {
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, "value", "(I)I", null, null).visitEnd()
            visitEnd()
        }.toByteArray()
        assertFailsWith<IllegalArgumentException> { parser.read(at) }
        files["fixture/At"] = valid
        assertEquals("", parser.read(at)["target"])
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
