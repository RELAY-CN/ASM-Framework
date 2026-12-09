/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.utils.transformer

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode

/**
 * 从 classfile 解码注解及其默认值，不创建反射代理、不解析 Class 或 Kotlin KClass。
 *
 * 默认值只取自注解类型的方法 `AnnotationDefault`，嵌套注解也使用同一个来源。
 * 缓存只属于此解析器，调用方应与一次注册或转换共用其生命周期。
 *
 * @param source 包含注解定义的 classfile 来源
 * @author Codex
 * @date 2026-12-07
 */
class ClassFileAnnotations(private val source: ClassFileSource) {
    private data class Member(val type: Type, val default: Any?)
    private val definitions = HashMap<String, Map<String, Member>>()

    /**
     * 合并使用处值与 classfile 默认值；缺失必填项、未知成员或错误类型立即失败。
     *
     * @param annotation 可见或不可见的 ASM 注解节点
     * @return 与节点解耦的只读注解值
     */
    fun read(annotation: AnnotationNode): Values = read(annotation, HashSet())

    private fun read(annotation: AnnotationNode, active: MutableSet<AnnotationNode>): Values {
        val definition = definitions.getOrPut(annotation.desc) {
            val type = Type.getType(annotation.desc)
            require(type.sort == Type.OBJECT) { "Invalid annotation descriptor: ${annotation.desc}" }
            val bytes = source.read(type.internalName) ?: error("Missing annotation classfile: ${type.internalName}")
            val node = ClassNode()
            ClassReader(bytes).accept(node, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
            check(node.name == type.internalName && node.access and Opcodes.ACC_ANNOTATION != 0) {
                "Invalid annotation classfile for ${annotation.desc}"
            }
            node.methods.filter { !it.name.startsWith("<") }.associate { method ->
                require(Type.getArgumentTypes(method.desc).isEmpty()) { "Annotation member has parameters: ${method.name}" }
                method.name to Member(Type.getReturnType(method.desc), method.annotationDefault)
            }
        }
        val supplied = linkedMapOf<String, Any>()
        val values = annotation.values.orEmpty()
        require(values.size % 2 == 0) { "Unpaired annotation values: ${annotation.desc}" }
        for (index in values.indices step 2) {
            val name = values[index] as? String ?: error("Invalid annotation member name: ${annotation.desc}")
            require(name in definition) { "Unknown annotation member ${annotation.desc}.$name" }
            require(supplied.put(name, values[index + 1]) == null) { "Duplicate annotation member ${annotation.desc}.$name" }
        }
        check(active.add(annotation)) { "Cyclic annotation default: ${annotation.desc}" }
        return try {
            Values(annotation.desc, definition.mapValues { (name, member) ->
                val raw = supplied[name] ?: member.default ?: error("Missing annotation member ${annotation.desc}.$name")
                decode(member.type, raw, active)
            })
        } finally {
            active.remove(annotation)
        }
    }

    private fun decode(type: Type, value: Any, active: MutableSet<AnnotationNode>): Any = when (type.sort) {
        Type.ARRAY -> {
            val elements = when (value) {
                is List<*> -> value
                is BooleanArray -> value.toList()
                is ByteArray -> value.toList()
                is CharArray -> value.toList()
                is ShortArray -> value.toList()
                is IntArray -> value.toList()
                is LongArray -> value.toList()
                is FloatArray -> value.toList()
                is DoubleArray -> value.toList()
                else -> error("Invalid annotation array for $type")
            }
            elements.map { decode(Type.getType(type.descriptor.substring(1)), requireNotNull(it), active) }
        }
        Type.OBJECT -> when {
            type.internalName == "java/lang/String" -> {
                require(value is String) { "Invalid annotation String value" }
                value
            }
            type.internalName == "java/lang/Class" -> {
                require(value is Type && value.sort != Type.METHOD) { "Invalid annotation class literal" }
                value
            }
            value is AnnotationNode && value.desc == type.descriptor -> read(value, active)
            value is Array<*> && value.size == 2 && value[0] == type.descriptor && value[1] is String ->
                EnumValue(type, value[1] as String)
            else -> error("Invalid annotation value for $type")
        }
        else -> {
            require(when (type.sort) {
                Type.BOOLEAN -> value is Boolean
                Type.BYTE -> value is Byte
                Type.CHAR -> value is Char
                Type.SHORT -> value is Short
                Type.INT -> value is Int
                Type.LONG -> value is Long
                Type.FLOAT -> value is Float
                Type.DOUBLE -> value is Double
                else -> false
            }) { "Invalid annotation primitive for $type" }
            value
        }
    }

    /**
     * 枚举保留描述符和常量名称，读取时不初始化枚举类。
     *
     * @property type 枚举类型的 ASM Type
     * @property name 枚举常量名
     */
    data class EnumValue(val type: Type, val name: String)

    /**
     * 注解值只包含基本值、String、ASM Type、EnumValue、Values 或上述值的只读 List。
     *
     * @property descriptor 注解类型的 JVM 描述符
     */
    class Values internal constructor(val descriptor: String, private val members: Map<String, Any>) {
        /** 返回已校验且包含默认值的成员；不存在的成员名直接报错。 */
        operator fun get(name: String): Any = members[name] ?: error("Unknown annotation member $descriptor.$name")
    }
}
