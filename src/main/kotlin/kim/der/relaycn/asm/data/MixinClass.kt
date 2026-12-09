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
 *
 * @property source 读取该 Mixin 注解定义及默认值的 classfile 来源
 */
class MixinClass private constructor(
    private val classfile: ByteArray,
    node: ClassNode,
    val source: ClassFileSource,
    parser: ClassFileAnnotations = ClassFileAnnotations(source),
) {
    /** JVM 内部类名，包名以 `/` 分隔。 */
    val internalName: String = node.name
    /** 以 `.` 分隔包名的二进制类名，嵌套类保留 `$`。 */
    val name: String = internalName.replace('/', '.')
    /** 简单类名；嵌套类取 InnerClasses 中的 innerName，匿名类为空字符串。 */
    val simpleName: String = node.innerClasses.firstOrNull { it.name == internalName }
        ?.let { it.innerName.orEmpty() } ?: internalName.substringAfterLast('/')
    /** 该类的 ASM 对象类型。 */
    val type: Type = Type.getObjectType(internalName)
    /** 类访问标志，即 `Opcodes.ACC_*` 位组合。 */
    val modifiers: Int = node.access
    /** 访问标志是否包含 `ACC_INTERFACE`。 */
    val isInterface: Boolean = modifiers and Opcodes.ACC_INTERFACE != 0
    private val annotations = MixinAnnotationSet(node.visibleAnnotations, node.invisibleAnnotations, parser)
    /** 声明的方法快照，排除构造器和静态初始化器；列表不可修改。 */
    val methods: List<MixinMethod> = Collections.unmodifiableList(node.methods.filter { !it.name.startsWith('<') }
        .map { MixinMethod(this, it, parser) })
    /** 声明的全部字段快照，按 classfile 顺序；列表不可修改。 */
    val fields: List<MixinField> = Collections.unmodifiableList(node.fields.map { MixinField(this, it, parser) })

    /** 返回独立的原始 classfile，供复制方法体等操作使用。 */
    fun bytes(): ByteArray = classfile.copyOf()

    // 展开 frame 的完整节点只解析一次；accept 会重置共享 LabelNode 状态，复制时必须串行。
    private val expandedNode: ClassNode by lazy {
        ClassNode().also { ClassReader(classfile).accept(it, ClassReader.EXPAND_FRAMES) }
    }

    /**
     * 返回指定方法体的独立副本，调用方可任意修改，不影响缓存或其他目标。
     *
     * @param name 方法名
     * @param descriptor 方法描述符
     * @return 方法副本；不存在时返回 null
     */
    internal fun copyMethodNode(name: String, descriptor: String): MethodNode? {
        val source = expandedNode.methods.firstOrNull { it.name == name && it.desc == descriptor } ?: return null
        synchronized(expandedNode) {
            val copy = MethodNode(source.access, source.name, source.desc, source.signature, source.exceptions?.toTypedArray())
            source.accept(copy)
            return copy
        }
    }

    /** 从可见及不可见注解中读取指定的框架注解；返回值与内部快照隔离。 */
    fun <T : Annotation> getAnnotation(key: MixinAnnotationKey<T>): T? = annotations[key]

    /** 从已加载 Class 或 classfile 字节创建 [MixinClass] 快照的入口。 */
    companion object {
        // ClassValue 随已加载类卸载；不使用全局 Map 强持有插件 loader，只稳定重复注册的来源身份。
        private val classSources = object : ClassValue<ClassFileSource>() {
            override fun computeValue(type: Class<*>): ClassFileSource = ClassFileSource.fromLoader(type.classLoader)
        }

        /**
         * 从调用方已取得的 Class 读取 Mixin 元数据，适合 `MixinClass.read(MyMixin::class.java)`。
         *
         * Class literal 允许 JVM 加载该类；本入口只取名称和定义加载器，不枚举成员、读取反射注解或初始化该类。
         * 元数据仍由 classfile 解析，方法/字段签名引用的类型不需要加载。
         *
         * 字节取自定义加载器的资源视图，遵循其资源委派规则；不会改用线程上下文或框架 loader 重试。
         * 自定义 loader 必须公开对应 `.class` 资源和注解依赖。Class 无法恢复 `defineClass` 时的原始字节，
         * 同名资源可能与定义内容不同；需要精确字节、隐藏类或纯离线转换时使用 [read] 的 bytes/source 重载。
         * 同一 Class 复用来源身份，不缓存解析结果；持有快照或注册条目期间仍会保留其资源来源。
         *
         * @param type 调用方已加载的 Mixin 类，无需先初始化 Kotlin object
         * @return 按当前资源内容创建的元数据快照
         * @throws IllegalStateException 加载器未提供所需 classfile 或注解依赖
         * @throws IllegalArgumentException Mixin 资源中的类名与 [type] 不一致
         */
        @JvmStatic
        fun read(type: Class<*>): MixinClass = requireNotNull(read(type, false))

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
        internal fun readAnnotated(
            bytes: ByteArray,
            source: ClassFileSource,
            candidateName: String? = null,
        ): MixinClass? = read(bytes, source, true, candidateName = candidateName)

        /** Class 入口同样先筛选类级标记，不能让普通候选解析成员注解依赖。 */
        internal fun readAnnotated(type: Class<*>): MixinClass? = read(type, true)

        private fun read(type: Class<*>, annotatedOnly: Boolean): MixinClass? {
            val name = type.name.replace('.', '/')
            val source = classSources.get(type)
            val bytes = source.read(name) ?: error("Missing Mixin classfile: $name; use bytes/source for resource-less classes")
            return read(bytes, source, annotatedOnly, name)
        }

        private fun read(
            bytes: ByteArray,
            source: ClassFileSource,
            annotatedOnly: Boolean,
            expectedName: String? = null,
            candidateName: String? = null,
        ): MixinClass? {
            val snapshot = bytes.copyOf()
            val reader = ClassReader(snapshot)
            // 扫描入口先核对条目名称；同一个 reader 继续解析，保留名称错误优先的诊断顺序。
            if (candidateName != null) {
                val actualName = reader.className.replace('/', '.')
                require(actualName == candidateName) {
                    "Classfile name mismatch: expected $candidateName, got $actualName"
                }
            }
            val node = ClassNode()
            reader.accept(node, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
            require(expectedName == null || node.name == expectedName) {
                "Expected Mixin classfile $expectedName, got ${node.name}"
            }
            if (annotatedOnly && (node.visibleAnnotations.orEmpty() + node.invisibleAnnotations.orEmpty())
                    .none { it.desc == MixinAnnotations.ASM_MIXIN.descriptor }) return null
            return MixinClass(snapshot, node, source)
        }
    }
}

/**
 * 方法签名和注解来自 MethodNode；不持有反射 Method 或可变的方法体。
 *
 * @property declaringClass 声明该方法的 Mixin 类快照
 */
class MixinMethod internal constructor(
    val declaringClass: MixinClass,
    node: MethodNode,
    parser: ClassFileAnnotations,
) {
    /** 方法名。 */
    val name: String = node.name
    /** JVM 方法描述符。 */
    val descriptor: String = node.desc
    /** 方法访问标志，即 `Opcodes.ACC_*` 位组合。 */
    val modifiers: Int = node.access
    /** 由描述符解析的参数类型，不加载对应类；列表不可修改。 */
    val parameterTypes: List<Type> = Collections.unmodifiableList(Type.getArgumentTypes(descriptor).toList())
    /** 描述符中的参数个数。 */
    val parameterCount: Int = parameterTypes.size
    /** 访问标志是否包含 `ACC_VARARGS`。 */
    val isVarArgs: Boolean = modifiers and Opcodes.ACC_VARARGS != 0
    /** 由描述符解析的返回类型。 */
    val returnType: Type = Type.getReturnType(descriptor)
    private val annotations = MixinAnnotationSet(node.visibleAnnotations, node.invisibleAnnotations, parser)
    /** 方法上的框架注解实例；每次读取重新解码，只含 [MixinAnnotations] 支持的类型。 */
    val declaredAnnotations: List<Annotation> get() = annotations.values
    private val parameterAnnotationSets = List(parameterCount) { index ->
        MixinAnnotationSet(
            parameterAnnotations(node.visibleParameterAnnotations, node.visibleAnnotableParameterCount, index),
            parameterAnnotations(node.invisibleParameterAnnotations, node.invisibleAnnotableParameterCount, index),
            parser,
        )
    }
    /** 各参数的框架注解实例，下标与 [parameterTypes] 对齐；注解表省略的前导参数为空列表。 */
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

    /** 返回 `声明类名.方法名描述符` 形式的标识。 */
    override fun toString(): String = "${declaringClass.name}.$name$descriptor"
}

/**
 * 字段访问标志、描述符和注解；读取元数据不会访问字段值。
 *
 * @property declaringClass 声明该字段的 Mixin 类快照
 */
class MixinField internal constructor(
    val declaringClass: MixinClass,
    node: FieldNode,
    parser: ClassFileAnnotations,
) {
    /** 字段名。 */
    val name: String = node.name
    /** JVM 字段描述符。 */
    val descriptor: String = node.desc
    /** 字段访问标志，即 `Opcodes.ACC_*` 位组合。 */
    val modifiers: Int = node.access
    /** 由描述符解析的字段类型。 */
    val type: Type = Type.getType(descriptor)
    /** 访问标志是否包含 `ACC_SYNTHETIC`。 */
    val isSynthetic: Boolean = modifiers and Opcodes.ACC_SYNTHETIC != 0
    /** 访问标志是否包含 `ACC_ENUM`。 */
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
