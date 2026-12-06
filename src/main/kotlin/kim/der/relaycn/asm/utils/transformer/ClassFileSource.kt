/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.utils.transformer

/**
 * 按 JVM internal name 提供 classfile，不加载或初始化被查询的类。
 *
 * 离线调用方可从内存、目录或 JAR 提供字节；同一转换中的所有查询必须使用同一来源。
 * 返回 `null` 仅表示资源不存在，读取失败应保留原始异常。
 *
 * @author Codex
 * @date 2026-12-07
 */
fun interface ClassFileSource {
    /** @param internalName 不含 `.class` 后缀的内部类名；数组和基本类型不会进入资源查询。 */
    fun read(internalName: String): ByteArray?

    companion object {
        /**
         * 将入口收到的加载器适配为资源来源；不调用 `loadClass`，不改用另一个加载器重试。
         *
         * @param loader Agent 收到的加载器；`null` 表示 bootstrap，使用平台资源视图。
         * @return 按该加载器资源委派规则读取字节的来源
         */
        @JvmStatic
        fun fromLoader(loader: ClassLoader?): ClassFileSource {
            val resourceLoader = loader ?: ClassLoader.getPlatformClassLoader()
            return ClassFileSource { name ->
                resourceLoader.getResourceAsStream("$name.class")?.use { it.readBytes() }
            }
        }
    }
}
