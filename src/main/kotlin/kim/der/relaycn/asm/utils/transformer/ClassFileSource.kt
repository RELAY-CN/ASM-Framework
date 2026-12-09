/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.utils.transformer

import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * 按 JVM internal name 提供 classfile，不加载或初始化被查询的类。
 *
 * 离线调用方可从内存、目录或 JAR 提供字节；同一转换中的所有查询必须使用同一来源。
 * 返回 `null` 仅表示资源不存在，读取失败应保留原始异常。
 *
 * 自定义来源的继承头信息只在单个 [ClassHierarchy] 内缓存，资源内容变化在下次转换可见。
 * [fromLoader] 返回的来源会跨转换共享头信息缓存，见其说明。
 *
 * @author Codex
 * @date 2026-12-07
 */
fun interface ClassFileSource {
    /** @param internalName 不含 `.class` 后缀的内部类名；数组和基本类型不会进入资源查询。 */
    fun read(internalName: String): ByteArray?

    /** 按类加载器创建资源来源的工厂入口；来源按加载器弱缓存。 */
    companion object {
        // 键为弱引用，值只弱持有 loader，避免缓存阻止插件 loader 卸载。
        private val loaderSources = WeakHashMap<ClassLoader, LoaderClassFileSource>()

        /**
         * 将入口收到的加载器适配为资源来源；不调用 `loadClass`，不改用另一个加载器重试。
         *
         * 同一加载器始终返回同一来源实例。该来源跨转换缓存成功解析的类头（access、父类、接口），
         * 在加载器生命周期内视为不变；失败不缓存，正在改写的目标类仍以其最新节点为准。
         * 需要观察资源字节变化时请提供自定义 [ClassFileSource]。
         *
         * @param loader Agent 收到的加载器；`null` 表示 bootstrap，使用平台资源视图。
         * @return 按该加载器资源委派规则读取字节的来源
         */
        @JvmStatic
        fun fromLoader(loader: ClassLoader?): ClassFileSource {
            val resourceLoader = loader ?: ClassLoader.getPlatformClassLoader()
            return synchronized(loaderSources) {
                loaderSources.getOrPut(resourceLoader) { LoaderClassFileSource(resourceLoader) }
            }
        }
    }
}

/** 继承解析所需的类头快照。 */
internal data class ClassHeader(val access: Int, val parent: String?, val interfaces: List<String>)

/** 按加载器共享类头缓存的来源；只弱持有加载器。 */
internal class LoaderClassFileSource(loader: ClassLoader) : ClassFileSource {
    private val loaderRef = WeakReference(loader)
    internal val headers: MutableMap<String, ClassHeader> = ConcurrentHashMap()

    override fun read(internalName: String): ByteArray? {
        val loader = loaderRef.get() ?: error("ClassLoader already collected while reading $internalName")
        return loader.getResourceAsStream("$internalName.class")?.use { it.readBytes() }
    }
}
