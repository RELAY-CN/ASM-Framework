/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.data

import kim.der.relaycn.asm.utils.transformer.ClassFileAnnotations
import kim.der.relaycn.asm.utils.transformer.ClassFileSource
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldNode
import org.objectweb.asm.tree.MethodNode
import java.util.Collections

/**
 * Mixin 的 classfile 快照；签名只保留 ASM Type，不解析为 JVM Class。
 *
 * [source] 用于读取注解定义等依赖。传入字节和返回字节都复制，注册后调用方不能改写元数据的事实来源。
 * 构造器、静态初始化器不作为 handler 暴露；解析不会运行任何 Mixin 代码。
 */
class MixinClass private constructor(
    private val classfile: ByteArray,
    node: ClassNode,
    val source: ClassFileSource,
) {
    val internalName: String = node.name
    val name: String = internalName.replace('/', '.')
    val simpleName: String = node.innerClasses.firstOrNull { it.name == internalName }
        ?.let { it.innerName.orEmpty() } ?: internalName.substringAfterLast('/')
    val type: Type = Type.getObjectType(internalName)
    val modifiers: Int = node.access
    val isInterface: Boolean = modifiers and Opcodes.ACC_INTERFACE != 0
    private val parser = ClassFileAnnotations(source)
    private val annotations = MixinAnnotationSet(node.visibleAnnotations, node.invisibleAnnotations, parser)
    val methods: List<MixinMethod> = Collections.unmodifiableList(node.methods.filter { !it.name.startsWith('<') }
        .map { MixinMethod(this, it, parser) })
    val fields: List<MixinField> = Collections.unmodifiableList(node.fields.map { MixinField(this, it, parser) })

    /** 返回独立的原始 classfile，供复制方法体等操作使用。 */
    fun bytes(): ByteArray = classfile.copyOf()

    /** 从可见及不可见注解中读取指定的框架注解；返回值与内部快照隔离。 */
    fun <T : Annotation> getAnnotation(key: MixinAnnotationKey<T>): T? = annotations[key]

    companion object {
        /**
         * 解析一个 classfile；不请求加载该类或签名中引用的类型。
         *
         * @param bytes 完整 classfile
         * @param source 显式依赖来源，注解默认值也从此读取
         * @return 与输入数组隔离的元数据快照
         */
        @JvmStatic
        fun read(bytes: ByteArray, source: ClassFileSource): MixinClass = requireNotNull(read(bytes, source, false))

        /** 未标记候选只解析 classfile 结构，不读取成员注解的依赖资源。 */
        internal fun readAnnotated(bytes: ByteArray, source: ClassFileSource): MixinClass? = read(bytes, source, true)

        private fun read(bytes: ByteArray, source: ClassFileSource, annotatedOnly: Boolean): MixinClass? {
            val snapshot = bytes.copyOf()
            val node = ClassNode()
            ClassReader(snapshot).accept(node, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
            if (annotatedOnly && (node.visibleAnnotations.orEmpty() + node.invisibleAnnotations.orEmpty())
                    .none { it.desc == MixinAnnotations.ASM_MIXIN.descriptor }) return null
            return MixinClass(snapshot, node, source)
        }
    }
}

/** 方法签名和注解来自 MethodNode；不持有反射 Method 或可变的方法体。 */
class MixinMethod internal constructor(
    val declaringClass: MixinClass,
    node: MethodNode,
    parser: ClassFileAnnotations,
) {
    val name: String = node.name
    val descriptor: String = node.desc
    val modifiers: Int = node.access
    val parameterTypes: List<Type> = Collections.unmodifiableList(Type.getArgumentTypes(descriptor).toList())
    val parameterCount: Int = parameterTypes.size
    val isVarArgs: Boolean = modifiers and Opcodes.ACC_VARARGS != 0
    val returnType: Type = Type.getReturnType(descriptor)
    private val annotations = MixinAnnotationSet(node.visibleAnnotations, node.invisibleAnnotations, parser)
    val declaredAnnotations: List<Annotation> get() = annotations.values
    private val parameterAnnotationSets = List(parameterCount) { index ->
        MixinAnnotationSet(
            parameterAnnotations(node.visibleParameterAnnotations, node.visibleAnnotableParameterCount, index),
            parameterAnnotations(node.invisibleParameterAnnotations, node.invisibleAnnotableParameterCount, index),
            parser,
        )
    }
    val parameterAnnotations: List<List<Annotation>>
        get() = Collections.unmodifiableList(parameterAnnotationSets.map { it.values })

    /** 查询指定框架注解；未知的业务注解不会被加载或实例化。 */
    fun <T : Annotation> getAnnotation(key: MixinAnnotationKey<T>): T? = annotations[key]

    /** 判断方法是否声明指定框架注解。 */
    fun isAnnotationPresent(key: MixinAnnotationKey<*>): Boolean = annotations.contains(key)

    private fun parameterAnnotations(
        table: Array<out List<AnnotationNode>?>?,
        count: Int,
        index: Int,
    ): List<AnnotationNode>? {
        // JVM 允许注解表省略前导 synthetic 参数，ASM 的表下标仍从零开始。
        require(count in 0..parameterCount) { "Invalid parameter annotation count on $this: $count" }
        val offset = if (count == 0) 0 else parameterCount - count
        return table?.getOrNull(index - offset)
    }

    override fun toString(): String = "${declaringClass.name}.$name$descriptor"
}

/** 字段访问标志、描述符和注解；读取元数据不会访问字段值。 */
class MixinField internal constructor(
    val declaringClass: MixinClass,
    node: FieldNode,
    parser: ClassFileAnnotations,
) {
    val name: String = node.name
    val descriptor: String = node.desc
    val modifiers: Int = node.access
    val type: Type = Type.getType(descriptor)
    val isSynthetic: Boolean = modifiers and Opcodes.ACC_SYNTHETIC != 0
    val isEnumConstant: Boolean = modifiers and Opcodes.ACC_ENUM != 0
    private val annotations = MixinAnnotationSet(node.visibleAnnotations, node.invisibleAnnotations, parser)

    /** 查询指定框架注解，不读取字段值。 */
    fun <T : Annotation> getAnnotation(key: MixinAnnotationKey<T>): T? = annotations[key]

    /** 判断字段是否声明指定框架注解。 */
    fun isAnnotationPresent(key: MixinAnnotationKey<*>): Boolean = annotations.contains(key)
}

/** 只构造框架明确支持的注解；业务注解和 Kotlin Metadata 保持为未解析的 classfile 信息。 */
internal class MixinAnnotationSet(
    visible: List<AnnotationNode>?,
    invisible: List<AnnotationNode>?,
    parser: ClassFileAnnotations,
) {
    private val parsed = buildMap {
        for (node in visible.orEmpty() + invisible.orEmpty()) {
            val key = MixinAnnotations.keys[node.desc] ?: continue
            require(node.desc !in this) { "Duplicate Mixin annotation: ${node.desc}" }
            val values = parser.read(node)
            key.decode(values) // 注册时就校验框架枚举等约束，错误不能推迟到转换期。
            put(node.desc, values)
        }
    }
    // Kotlin 注解构造器不会复制数组；每次公开读取重新构造，避免数组绕过只读集合污染注册快照。
    val values: List<Annotation>
        get() = Collections.unmodifiableList(parsed.map { (descriptor, values) ->
            MixinAnnotations.keys.getValue(descriptor).decode(values)
        })

    operator fun <T : Annotation> get(key: MixinAnnotationKey<T>): T? = parsed[key.descriptor]?.let(key.decode)

    fun contains(key: MixinAnnotationKey<*>): Boolean = key.descriptor in parsed
}
