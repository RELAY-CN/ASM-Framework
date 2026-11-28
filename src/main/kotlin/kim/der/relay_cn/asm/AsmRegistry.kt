/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relay_cn.asm

import kim.der.relay_cn.asm.api.annotation.AsmMixin
import kim.der.relay_cn.asm.data.AsmInfo
import kim.der.relay_cn.asm.func.Find
import java.io.File
import java.io.IOException
import java.net.URLClassLoader
import java.util.IdentityHashMap
import java.util.LinkedHashMap

/**
 * ASM 注册器。
 *
 * 负责维护目标类 internal name 到 ASM 类的映射，并为转换阶段提供稳定的匹配列表。
 * 注册表同时支持精确目标注册与路径匹配注册；查询时会先返回路径匹配命中的 ASM，再返回精确目标命中的 ASM。
 * 同一匹配来源内按 [AsmMixin.priority] 从高到低排序，同优先级保持注册顺序，因此一个目标类存在多个 Mixin
 * 时会按该顺序依次应用。
 *
 * 注册表状态使用同步锁保护，用户路径匹配器在锁外基于注册快照执行。
 * 注册关系变化会清空目标缓存，并阻止旧查询写回过期匹配结果。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
object AsmRegistry {
    // @JvmStatic 与实例方法的 @Synchronized 使用不同监视器，所有注册表状态必须显式共用这把锁。
    private val registryLock = Any()
    // 扫描与 clear 按生命周期锁 -> 状态锁排序；类加载期间只持有前者，允许 agent 并发查询。
    private val scanLifecycleLock = Any()
    private val asms = mutableMapOf<String, MutableList<AsmInfo>>()
    private val pathMatchers = mutableListOf<AsmInfo>()
    private val targetCache = LinkedHashMap<String, List<AsmInfo>>()
    private val scannedClassLoaders = IdentityHashMap<ClassLoader, MutableMap<File, URLClassLoader>>()
    private var nextRegistrationOrder = 0L
    // 只要注册关系发生变化就递增，防止查询快照在并发注册后把旧结果写回缓存。
    private var registryVersion = 0L

    /**
     * 注册带 [AsmMixin] 的 ASM 类。
     *
     * 当类未标注 [AsmMixin]，或注解中既没有 [AsmMixin.value] 也没有 [AsmMixin.targets] 时，本方法静默跳过。
     * 若同时提供单目标与多目标，当前实现以 [AsmMixin.targets] 为准。注册成功会清空目标缓存，
     * 后续查询会重新计算匹配列表。
     *
     * @param asmClass ASM 类，通常是 Kotlin `object` 或包含静态处理方法的类
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun register(asmClass: Class<*>) {
        registerInternal(asmClass, null)
    }

    internal fun registerScanned(asmClass: Class<*>, asmClassBytes: ByteArray) {
        registerInternal(asmClass, asmClassBytes)
    }

    /**
     * 扫描器创建的加载器随注册表存活，支持转换和 handler 执行时的延迟类解析。
     * 同一父加载器与规范 JAR 路径复用一个加载器，避免重复扫描产生不同的 Class 身份。
     * 生命周期锁使 clear 等待扫描结束；无注册条目时立即释放，不持有查询使用的状态锁执行类加载。
     */
    internal fun <T> withJarClassLoader(
        jarFile: File,
        parentClassLoader: ClassLoader,
        scan: (URLClassLoader) -> T,
    ): T = synchronized(scanLifecycleLock) {
        val source = jarFile.canonicalFile
        scannedClassLoaders[parentClassLoader]?.get(source)?.let { return@synchronized scan(it) }

        val classLoader = URLClassLoader(arrayOf(source.toURI().toURL()), parentClassLoader)
        try {
            scan(classLoader)
        } finally {
            // 部分扫描失败时，已经注册的 Mixin 仍需要这个加载器；父加载器提供的类不需要保留它。
            val isRegistered = synchronized(registryLock) {
                asms.values.any { entries -> entries.any { it.asmClass.classLoader === classLoader } }
            }
            if (isRegistered) {
                scannedClassLoaders.getOrPut(parentClassLoader) { mutableMapOf() }[source] = classLoader
            } else {
                classLoader.close()
            }
        }
    }

    private fun registerInternal(asmClass: Class<*>, asmClassBytes: ByteArray?) {
        val annotation = asmClass.getAnnotation(AsmMixin::class.java) ?: return

        val targets =
            when {
                annotation.targets.isNotEmpty() -> annotation.targets.distinct()
                annotation.value.isNotEmpty() -> listOf(annotation.value)
                else -> return
            }

        synchronized(registryLock) {
            // 扫描器可能重复发现同一个类；重复注册会让每个 handler 被执行多次。
            if (asms[targets.first()]?.any { it.asmClass === asmClass } == true) {
                return
            }

            val asmInfo =
                AsmInfo(
                    asmClass = asmClass,
                    targets = targets,
                    pathMatcher = null,
                    priority = annotation.priority,
                    registrationOrder = nextRegistrationOrder++,
                ).also { it.asmClassBytes = asmClassBytes }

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
     * 路径匹配注册适合批量处理某个包、前缀或运行时才能确定的目标类。该入口不会强制校验 [asmClass]
     * 是否带 [AsmMixin]，调用方需要保证传入的类符合 ASM 方法声明约定。路径匹配可能影响任意目标类，
     * 因此每次注册都会清空目标缓存。
     *
     * @param asmClass ASM 类
     * @param pathMatcher 路径匹配器，入参为目标类 internal name，返回 `true` 表示匹配
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun registerWithPathMatcher(
        asmClass: Class<*>,
        pathMatcher: Find<String, Boolean>,
    ) {
        val annotation = asmClass.getAnnotation(AsmMixin::class.java)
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
     * 结果顺序固定为路径匹配命中在前、精确目标命中在后；
     * 同一匹配来源内按 priority 从高到低排序，priority 相同时保持注册顺序。
     * 该顺序会直接影响 [kim.der.relay_cn.asm.transformer.AsmProcessor] 对多个 Mixin 的应用顺序。
     * 若路径匹配器抛出异常，异常会原样传播给调用方，本方法不会吞掉匹配阶段错误。
     * 回调可并发执行，也可重入注册或扫描；调用方负责回调自身的线程安全。
     * 查询返回捕获时的注册快照，回调期间发生的注册或清理会在下一次查询中体现。
     *
     * @param targetClass 目标类 internal name，例如 `com/example/Target`
     * @return 匹配到的 ASM 列表；没有匹配时返回空列表
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun getForTarget(targetClass: String): List<AsmInfo> {
        val snapshot = synchronized(registryLock) {
            targetCache[targetClass]?.let { return it }
            RegistrySnapshot(
                version = registryVersion,
                pathMatchers = pathMatchers.toList(),
                exactMatches = asms[targetClass]?.toList().orEmpty(),
            )
        }

        val matches = buildList {
            // 用户回调可能重入注册或扫描，不能在 registryLock 内执行。
            snapshot.pathMatchers
                .filter { asmInfo -> asmInfo.pathMatcher?.invoke(targetClass) == true }
                .sortedByPriority()
                .forEach { add(it.forTarget(targetClass)) }
            snapshot.exactMatches
                .sortedByPriority()
                .forEach { add(it.forTarget(targetClass)) }
        }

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
     * 清除所有注册的 ASM 与目标缓存，并关闭扫描器创建的 JAR 类加载器。
     *
     * 该方法主要用于测试隔离、重新扫描或 agent 生命周期重置。调用后已创建的处理器不会持有注册快照，
     * 后续转换查询会基于新的空注册表重新计算。调用前应结束旧 Mixin 的使用；调用方提供的父加载器不会被关闭。
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun clear() {
        synchronized(scanLifecycleLock) {
            val classLoaders = synchronized(registryLock) {
                asms.clear()
                pathMatchers.clear()
                targetCache.clear()
                nextRegistrationOrder = 0L
                registryVersion++

                scannedClassLoaders.values.flatMap { it.values }.also { scannedClassLoaders.clear() }
            }
            var closeFailure: IOException? = null
            classLoaders.forEach { classLoader ->
                try {
                    classLoader.close()
                } catch (exception: IOException) {
                    // 尝试释放所有自有加载器，再把关闭失败交给调用方，避免一个失败阻止其余资源释放。
                    val previousFailure = closeFailure
                    if (previousFailure == null) closeFailure = exception else previousFailure.addSuppressed(exception)
                }
            }
            closeFailure?.let { throw it }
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
            it.asmClassBytes = asmClassBytes
        }

    private class RegistrySnapshot(
        val version: Long,
        val pathMatchers: List<AsmInfo>,
        val exactMatches: List<AsmInfo>,
    )

    private const val DEFAULT_PRIORITY = 1000
    private const val MAX_TARGET_CACHE_ENTRIES = 4096
}
