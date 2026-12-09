/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.data.MixinAnnotations

import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.data.MixinClass
import kim.der.relaycn.asm.func.Find
import kim.der.relaycn.asm.utils.transformer.ClassFileSource
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import java.util.LinkedHashMap
import java.util.jar.JarFile

/**
 * 独立的 Mixin 注册表。
 *
 * 负责维护目标类 internal name 到 ASM 类的映射，并为转换阶段提供稳定的匹配列表。
 * 注册表同时支持精确目标注册与路径匹配注册；查询时合并两种来源的匹配结果。
 * 所有匹配按 [AsmMixin.priority] 从高到低排序，同优先级保持注册顺序，因此一个目标类存在多个 Mixin
 * 时会按该顺序依次应用。
 *
 * 注册表状态使用同步锁保护，用户路径匹配器在锁外基于注册快照执行。
 * 注册关系变化会清空目标缓存，并阻止旧查询写回过期匹配结果。
 * 每个实例独立持有规则、扫描来源和缓存；不同环境应分别创建实例，并传给扫描器与处理器。
 * 来源加载器只提供 classfile，不决定规则应用到哪个目标加载器。需要 Agent 隔离时使用
 * [kim.der.relaycn.asm.agent.AsmCore.bindRegistry] 显式绑定目标加载器。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
class MixinRegistry {
    // 查询与修改共用状态锁，用户匹配器在锁外执行以允许重入。
    private val registryLock = Any()
    // 扫描与 clear 按生命周期锁 -> 状态锁排序；读取 classfile 时不阻塞 agent 查询。
    private val scanLifecycleLock = Any()
    private val asms = mutableMapOf<String, MutableList<AsmInfo>>()
    // 精确注册身份独立于目标列表；按来源身份索引，避免批量注册在锁内反复遍历全部目标。
    private val registeredNames = IdentityHashMap<ClassFileSource, MutableSet<String>>()
    private val pathMatchers = mutableListOf<AsmInfo>()
    private val targetCache = LinkedHashMap<String, List<AsmInfo>>()
    private val scannedSources = IdentityHashMap<ClassLoader, MutableMap<File, ClassFileSource>>()
    private var nextRegistrationOrder = 0L
    // 只要注册关系发生变化就递增，防止查询快照在并发注册后把旧结果写回缓存。
    private var registryVersion = 0L

    /**
     * 注册带 [AsmMixin] 的 ASM 类。
     *
     * 当类未标注 [AsmMixin]，或注解中既没有 [AsmMixin.value] 也没有 [AsmMixin.targets] 时，本方法静默跳过。
     * 若同时提供单目标与多目标，当前实现以 [AsmMixin.targets] 为准。注册成功会清空目标缓存，
     * 后续查询会重新计算匹配列表。同一来源、同名类保留首次注册的快照；更新内容前先调用 [clear]。
     *
     * @param bytes Mixin classfile；输入会复制为独立快照
     * @param source 注解定义等依赖的字节码来源；同一实例与类名共同决定注册身份
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun register(bytes: ByteArray, source: ClassFileSource) {
        MixinClass.readAnnotated(bytes, source)?.let(::registerParsed)
    }

    /**
     * 便捷注册调用方已加载的 Mixin，例如 `register(MyMixin::class.java)`。
     *
     * 只通过类名与定义加载器读取 classfile，后续解析复用字节码入口；不反射枚举成员或初始化 Kotlin object。
     * 同一 Class 重复注册保持幂等，不同定义加载器中的同名类独立注册。无 [AsmMixin] 时先跳过成员注解解析。
     * 来源使用 [MixinClass.read] 约定的加载器资源视图；自定义 loader 不提供准确资源时应使用 bytes/source 重载。
     * 注册表保留来源直到 [clear]，外部仍持有快照时来源也会继续存活；不会关闭调用方的加载器。
     *
     * @param type 调用方已取得的 Mixin Class；取得 Class 本身可能触发 JVM 加载
     * @throws IllegalStateException 缺少所需 classfile；不会回退到其他加载器
     * @throws IllegalArgumentException Mixin 资源类名错误
     */
    fun register(type: Class<*>) {
        MixinClass.readAnnotated(type)?.let(::registerParsed)
    }

    /**
     * 规范路径与入口 loader 身份共同确定扫描来源，重复扫描不会重复注册同名 Mixin。
     * 来源先读扫描目录/JAR，再读入口资源；每次读取均关闭流，不持有 URLClassLoader 或 JAR 句柄。
     * 生命周期锁使 clear 等待扫描结束，不持有查询状态锁执行资源读取。
     */
    internal fun <T> withScanSource(
        path: File,
        parentClassLoader: ClassLoader,
        scan: (ClassFileSource) -> T,
    ): T = synchronized(scanLifecycleLock) {
        val canonical = path.canonicalFile
        val source = scannedSources.getOrPut(parentClassLoader) { mutableMapOf() }.getOrPut(canonical) {
            val parent = ClassFileSource.fromLoader(parentClassLoader)
            ClassFileSource { name ->
                val local = if (canonical.isDirectory) {
                    canonical.resolve("$name.class").takeIf { it.isFile }?.readBytes()
                } else {
                    JarFile(canonical, false, JarFile.OPEN_READ, JarFile.runtimeVersion()).use { jar ->
                        jar.getJarEntry("$name.class")?.let { jar.getInputStream(it).use { stream -> stream.readBytes() } }
                    }
                }
                local ?: parent.read(name)
            }
        }
        try {
            scan(source)
        } finally {
            // 空扫描或全部失败不能延长入口 loader 的生命周期；成功条目仍复用来源身份。
            val retained = synchronized(registryLock) {
                registeredNames.containsKey(source) ||
                    pathMatchers.any { it.asmClass.source === source }
            }
            if (!retained) {
                scannedSources[parentClassLoader]?.let { sources ->
                    sources.remove(canonical)
                    if (sources.isEmpty()) scannedSources.remove(parentClassLoader)
                }
            }
        }
    }

    internal fun registerParsed(asmClass: MixinClass) {
        val annotation = asmClass.getAnnotation(MixinAnnotations.ASM_MIXIN) ?: return

        val targets =
            when {
                annotation.targets.isNotEmpty() -> annotation.targets.distinct()
                annotation.value.isNotEmpty() -> listOf(annotation.value)
                else -> return
            }

        synchronized(registryLock) {
            // 来源的目标注解可能已变化；身份不能依赖新目标列表，否则交集目标会重复执行 handler。
            if (!registeredNames.getOrPut(asmClass.source) { HashSet() }.add(asmClass.internalName)) {
                return
            }

            val asmInfo =
                AsmInfo(
                    asmClass = asmClass,
                    targets = Collections.unmodifiableList(targets),
                    pathMatcher = null,
                    priority = annotation.priority,
                    registrationOrder = nextRegistrationOrder++,
                )

            targets.forEach { target ->
                asms.getOrPut(target) { mutableListOf() }.add(asmInfo)
            }

            // 注册关系变更后，清空缓存以避免返回过期结果
            targetCache.clear()
            registryVersion++
        }
    }

    /**
     * 注册使用路径匹配的 ASM 类。
     *
     * 路径匹配注册适合批量处理某个包、前缀或运行时才能确定的目标类。该入口不会强制校验 [bytes]
     * 是否带 [AsmMixin]，调用方需要保证传入的类符合 ASM 方法声明约定。路径匹配可能影响任意目标类，
     * 因此每次注册都会清空目标缓存。
     *
     * @param bytes Mixin classfile
     * @param source 注解定义等依赖的字节码来源
     * @param pathMatcher 路径匹配器，入参为目标类 internal name，返回 `true` 表示匹配
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun registerWithPathMatcher(
        bytes: ByteArray,
        source: ClassFileSource,
        pathMatcher: Find<String, Boolean>,
    ) = registerWithPathMatcher(MixinClass.read(bytes, source), pathMatcher)

    /**
     * 为调用方已加载的 Mixin 注册路径匹配器，不要求类级 [AsmMixin]。
     *
     * 类加载与资源约束同 [register] 的 Class 重载；此处仍按 classfile 解析全部 handler。
     * 每次调用追加独立匹配条目，即使 [type] 相同也不去重，因为 [pathMatcher] 可以不同。
     *
     * @param type 已加载的 Mixin Class
     * @param pathMatcher 接收目标类 internal name 的匹配器
     * @throws IllegalStateException 所需 classfile 不可用
     * @throws IllegalArgumentException Mixin 资源类名错误
     */
    fun registerWithPathMatcher(type: Class<*>, pathMatcher: Find<String, Boolean>) =
        registerWithPathMatcher(MixinClass.read(type), pathMatcher)

    private fun registerWithPathMatcher(asmClass: MixinClass, pathMatcher: Find<String, Boolean>) {
        val annotation = asmClass.getAnnotation(MixinAnnotations.ASM_MIXIN)
        synchronized(registryLock) {
            val asmInfo =
                AsmInfo(
                    asmClass = asmClass,
                    targets = emptyList(),
                    pathMatcher = pathMatcher,
                    priority = annotation?.priority ?: DEFAULT_PRIORITY,
                    registrationOrder = nextRegistrationOrder++,
                )

            pathMatchers.add(asmInfo)
            // 路径匹配可能影响任意目标类，直接清空整个缓存
            targetCache.clear()
            registryVersion++
        }
    }

    /**
     * 获取目标类的所有 ASM。
     *
     * 非空结果会被有限缓存，直到下一次注册、清理或淘汰。未命中结果不缓存，避免动态类名无限增长。
     * 路径匹配与精确注册合并后按 priority 从高到低排序，priority 相同时保持注册顺序。
     * 该顺序会直接影响 [kim.der.relaycn.asm.transformer.AsmProcessor] 对多个 Mixin 的应用顺序。
     * 若路径匹配器抛出异常，异常会原样传播给调用方，本方法不会吞掉匹配阶段错误。
     * 回调可并发执行，也可重入注册或扫描；调用方负责回调自身的线程安全。
     * 查询返回捕获时的只读注册快照，结果列表及条目的 targets 不允许修改；需要编辑时自行复制。
     * 回调期间发生的注册或清理会在下一次查询中体现。
     *
     * @param targetClass 目标类 internal name，例如 `com/example/Target`
     * @return 匹配到的 ASM 列表；没有匹配时返回空列表
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun getForTarget(targetClass: String): List<AsmInfo> {
        val snapshot = synchronized(registryLock) {
            targetCache[targetClass]?.let { return it }
            if (pathMatchers.isEmpty() && targetClass !in asms) return emptyList()
            RegistrySnapshot(
                version = registryVersion,
                pathMatchers = pathMatchers.toList(),
                exactMatches = asms[targetClass]?.toList().orEmpty(),
            )
        }

        // 返回值与缓存共用快照，必须阻止 Java List 或 Kotlin 强转修改已注册规则。
        val matches = Collections.unmodifiableList(buildList {
            // 用户回调可能重入注册或扫描，不能在 registryLock 内执行。
            snapshot.pathMatchers
                .filter { asmInfo -> asmInfo.pathMatcher?.invoke(targetClass) == true }
                .forEach { add(it) }
            addAll(snapshot.exactMatches)
        }.sortedByPriority().map { it.forTarget(targetClass) })

        synchronized(registryLock) {
            // 查询允许返回捕获时快照，但只有注册表未变化时才能写缓存。
            if (registryVersion == snapshot.version && matches.isNotEmpty()) {
                if (targetCache.size >= MAX_TARGET_CACHE_ENTRIES) {
                    targetCache.remove(targetCache.entries.first().key)
                }
                targetCache[targetClass] = matches
            }
        }
        return matches
    }

    /**
     * 返回当前精确注册的目标 internal name 快照，按名称排序。
     *
     * 只包含通过 [AsmMixin.value] / [AsmMixin.targets] 注册的目标；路径匹配器无法枚举，不在结果中。
     * 返回值不随之后的注册或清理变化。
     *
     * @return 精确目标的只读有序集合
     */
    fun exactTargets(): Set<String> = synchronized(registryLock) {
        Collections.unmodifiableSet(asms.keys.toSortedSet())
    }

    /**
     * 清除所有注册的 ASM、扫描来源与目标缓存。
     *
     * 只清理当前实例，后续转换查询使用新的空状态；已取得快照的在途转换可以继续完成。
     * 不撤销已经定义的类，不解除 Agent 绑定，也不关闭调用方的加载器。释放环境前应先结束加载工作并解绑。
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun clear() {
        synchronized(scanLifecycleLock) {
            synchronized(registryLock) {
                asms.clear()
                registeredNames.clear()
                pathMatchers.clear()
                targetCache.clear()
                nextRegistrationOrder = 0L
                registryVersion++

                scannedSources.clear()
            }
        }
    }

    /**
     * 按 Mixin priority 生成稳定应用顺序。
     *
     * priority 越高越先执行；priority 相同时使用注册序号保持用户注册顺序。
     */
    private fun Iterable<AsmInfo>.sortedByPriority(): List<AsmInfo> =
        sortedWith(compareByDescending<AsmInfo> { it.priority }.thenBy { it.registrationOrder })

    /** 创建当前目标类的转换快照，并保留扫描阶段捕获的 classfile。 */
    private fun AsmInfo.forTarget(targetClass: String): AsmInfo =
        copy().also {
            it.targetClassName = targetClass
        }

    private class RegistrySnapshot(
        val version: Long,
        val pathMatchers: List<AsmInfo>,
        val exactMatches: List<AsmInfo>,
    )

    private companion object {
        const val DEFAULT_PRIORITY = -1
        const val MAX_TARGET_CACHE_ENTRIES = 4096
    }
}
