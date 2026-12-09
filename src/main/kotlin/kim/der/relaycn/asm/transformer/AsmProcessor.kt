/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.transformer

import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.MixinRegistry
import kim.der.relaycn.asm.api.annotation.FieldValue
import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.utils.AsmBytecodeDump
import kim.der.relaycn.asm.utils.transformer.ClassFileSource
import kim.der.relaycn.asm.utils.transformer.ClassHierarchy
import org.objectweb.asm.tree.ClassNode
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/**
 * ASM 处理器。
 *
 * 负责按传入注册表的结果，为目标类收集匹配的 [AsmInfo] 并依次应用改写。
 * 任一 ASM 应用失败都会终止本次转换，避免输出部分转换后的类。
 *
 * 处理器实例不持有跨转换的可变读写状态，因此可被复用；实际 ASM 方法的副作用与线程安全仍由
 * ASM 实现方负责。独立注册表不合并默认全局规则；注册表清理后，该处理器的后续查询立即使用新状态。
 *
 * @param registry 本处理器唯一的规则来源；默认使用全局 [AsmRegistry]
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
class AsmProcessor(
    private val registry: MixinRegistry = AsmRegistry.defaultRegistry,
) : AsmTransformer() {
    /**
     * 应用所有相关的 ASM 到目标类。
     *
     * 该方法会直接修改传入的 [classNode]。多个 ASM 的执行顺序由 [MixinRegistry.getForTarget] 返回顺序决定；
     * 任一 ASM 失败时立即抛出 [AsmTransformException]。跨 Mixin 实际修改同一方法时，所有参与者都必须
     * 声明显式优先级（不为 -1）；后续 Mixin 基于前一次改写的节点继续处理。
     *
     * @param className 类名（内部名称）
     * @param classNode 目标类节点
     * @param source 本次转换的依赖 classfile 来源
     * @return 如果至少一个改写生效则返回 true
     * @throws AsmTransformException ASM 应用失败时抛出
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun applyAsms(
        className: String,
        classNode: ClassNode,
        source: ClassFileSource,
    ): Boolean = applyAsms(className, classNode, registry.getForTarget(className), ClassHierarchy(source, classNode))

    private fun applyAsms(
        className: String,
        classNode: ClassNode,
        asms: List<AsmInfo>,
        hierarchy: ClassHierarchy,
    ): Boolean {
        if (asms.isEmpty()) {
            return false
        }

        var transformed = false

        // Accessor setter 的 final 校验必须基于本次转换开始时的字段状态，避免被前置 Mixin 绕过。
        val originalFieldAccessBySignature =
            classNode.fields.associate { field -> "${field.name}:${field.desc}" to field.access }

        // 删除和绑定可能属于不同优先级的 Mixin；约束覆盖整次转换，不能只检查当前 Mixin。
        val boundFieldNames = asms.flatMap { info ->
            info.asmClass.methods.flatMap { method ->
                method.parameterAnnotations.flatMap { annotations ->
                    annotations.filterIsInstance<FieldValue>().map { it.value }
                }
            }
        }.toSet()

        // 只属于本次转换，方法以名称和完整描述符区分；不把候选试注入或字段修改当作方法冲突。
        val methodOwners = mutableMapOf<String, AsmInfo>()
        asms.forEach { asmInfo ->
            try {
                val context = TargetClassContext(className, classNode, asmInfo, hierarchy, originalFieldAccessBySignature)
                context.transformationBoundFieldNames = boundFieldNames
                if (context.applyAsm()) {
                    for (signature in context.modifiedMethodSignatures) {
                        val previous = methodOwners[signature]
                        check(previous == null || (previous.priority != -1 && asmInfo.priority != -1)) {
                            "Multiple Mixins modify $className.$signature: " +
                                "${previous?.asmClass?.name} (priority=${previous?.priority}) and " +
                                "${asmInfo.asmClass.name} (priority=${asmInfo.priority}); " +
                                "set an explicit priority other than -1 on every overlapping Mixin"
                        }
                        methodOwners[signature] = asmInfo
                    }
                    transformed = true
                }
            } catch (throwable: Throwable) {
                throw AsmTransformException(className, asmInfo.asmClass.name, throwable)
            }
        }

        return transformed
    }

    /**
     * 转换目标类字节码。
     *
     * 当注册表中没有匹配 ASM，或匹配 ASM 均未产生实际改写时，会直接返回原始 [classfileBuffer]。
     * 当至少一个 ASM 生效时，会基于同一次读取产生的 `ClassReader` 写回字节码，保证 frame 计算上下文一致。
     *
     * @param className 类名（内部名称）
     * @param classfileBuffer 原始 classfile 字节码
     * @param source 本次转换唯一的依赖字节码来源；可直接使用内存或离线 classfile
     * @return 转换后的字节码；未转换时返回原始字节码
     * @throws AsmTransformException ASM 应用失败时抛出
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    override fun transform(
        className: String,
        classfileBuffer: ByteArray,
        source: ClassFileSource,
    ): ByteArray {
        val asms = registry.getForTarget(className)
        if (asms.isEmpty()) {
            return classfileBuffer
        }

        val output = try {
            rewrite(className, classfileBuffer, asms, source)
        } catch (failure: Throwable) {
            notifyListeners { it.onError(className, mixinNames(asms), failure) }
            throw failure
        }

        if (output == null) {
            notifyListeners { it.onUnchanged(className, mixinNames(asms)) }
            return classfileBuffer
        }
        dumpIfEnabled(className, classfileBuffer, output)
        notifyListeners { it.onTransformed(className, mixinNames(asms)) }
        return output
    }

    // 返回改写后的字节；所有匹配 ASM 都未产生改写时返回 null。
    private fun rewrite(
        className: String,
        classfileBuffer: ByteArray,
        asms: List<AsmInfo>,
        source: ClassFileSource,
    ): ByteArray? {
        val readResult = readClassWithReader(className, classfileBuffer)
        // 参数验证和写帧共享来源及当前目标节点，禁止从 handler 选择另一套类型视图。
        val hierarchy = ClassHierarchy(source, readResult.classNode)
        return if (applyAsms(className, readResult.classNode, asms, hierarchy)) {
            writeClass(readResult.classNode, hierarchy, readResult.classReader)
        } else {
            null
        }
    }

    /**
     * 离线试应用指定目标的全部匹配 Mixin，报告哪些目标被改写、未改写、缺少 classfile 或失败。
     *
     * 用于在启动或构建期一次性发现“Mixin 没有命中”与注入错误，而不必等目标类真正加载。
     * 只从 [source] 读取字节并丢弃转换结果；不加载目标类，不触发 [AsmTransformListener]，也不按
     * [DUMP_PROPERTY] 导出。默认目标为注册表中的精确目标；路径匹配器无法枚举，需要时显式传入 [targets]。
     * 单个目标的失败只记录在报告中，不中断其余目标；`VirtualMachineError` 等致命错误照常抛出。
     *
     * @param source 目标类及其依赖的 classfile 来源
     * @param targets 要检查的目标 internal name；默认为 [MixinRegistry.exactTargets]
     * @return 按目标分类的检查结果
     */
    @JvmOverloads
    fun audit(
        source: ClassFileSource,
        targets: Collection<String> = registry.exactTargets(),
    ): AsmAuditReport {
        val transformed = ArrayList<String>()
        val unchanged = ArrayList<String>()
        val unmatched = ArrayList<String>()
        val missing = ArrayList<String>()
        val failures = LinkedHashMap<String, Throwable>()
        // 重复名称只检查一次，保证每个目标只出现在报告的一个分类中。
        for (className in LinkedHashSet(targets)) {
            try {
                val asms = registry.getForTarget(className)
                if (asms.isEmpty()) {
                    unmatched += className
                    continue
                }
                val bytes = source.read(className)
                if (bytes == null) {
                    missing += className
                } else if (rewrite(className, bytes, asms, source) != null) {
                    transformed += className
                } else {
                    unchanged += className
                }
            } catch (failure: Throwable) {
                if (failure !is Exception && failure !is LinkageError) throw failure
                failures[className] = failure
            }
        }
        return AsmAuditReport(transformed, unchanged, unmatched, missing, failures)
    }

    private fun mixinNames(asms: List<AsmInfo>): List<String> = asms.map { it.asmClass.name }

    // 回调只观察结果；其异常不能替换转换结果或原始转换异常。
    private inline fun notifyListeners(event: (AsmTransformListener) -> Unit) {
        for (listener in listeners) {
            try {
                event(listener)
            } catch (failure: Exception) {
                System.err.println("[ASM-Framework] Transform listener $listener failed: $failure")
            }
        }
    }

    // 调试导出只观察结果；写盘失败不改变转换结果，避免目录问题破坏正常运行的应用。
    private fun dumpIfEnabled(className: String, original: ByteArray, transformed: ByteArray) {
        val directory = System.getProperty(DUMP_PROPERTY)?.takeIf { it.isNotBlank() } ?: return
        try {
            val root = Path.of(directory)
            AsmBytecodeDump.writeClassFile(className, original, root.resolve("before"))
            AsmBytecodeDump.writeClassFile(className, transformed, root.resolve("after"))
        } catch (failure: Exception) {
            System.err.println("[ASM-Framework] Failed to dump $className to $directory: $failure")
        }
    }

    /**
     * 判断目标类是否存在匹配 ASM。
     *
     * 该方法只查询构造时传入的注册表，不会读取或解析 classfile 字节码。
     *
     * @param className 类名（内部名称）
     * @return 存在至少一个匹配 ASM 时返回 `true`
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    override fun shouldTransform(className: String): Boolean {
        // 检查是否有 ASM 针对这个类（包括精确匹配和路径匹配）
        return registry.getForTarget(className).isNotEmpty()
    }

    /** 调试导出开关与全局转换回调。 */
    companion object {
        /**
         * 设为目录路径后，每个实际改写的类会把原始字节写到 `<目录>/before/`、改写结果写到 `<目录>/after/`，
         * 路径按 internal name 展开。未匹配或未改写的类不导出；写盘失败只输出警告，不影响转换结果。
         */
        const val DUMP_PROPERTY: String = "kim.der.relaycn.asm.dump"

        private val listeners = CopyOnWriteArrayList<AsmTransformListener>()

        /**
         * 注册转换回调，对之后开始的所有转换生效；同一实例重复注册只保留一份。
         *
         * @param listener 要注册的回调
         */
        @JvmStatic
        fun addListener(listener: AsmTransformListener) {
            listeners.addIfAbsent(listener)
        }

        /**
         * 移除转换回调；未注册时不做任何事。
         *
         * @param listener 要移除的回调
         */
        @JvmStatic
        fun removeListener(listener: AsmTransformListener) {
            listeners.remove(listener)
        }
    }
}
