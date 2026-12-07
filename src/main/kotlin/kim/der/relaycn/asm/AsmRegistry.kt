/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.func.Find
import kim.der.relaycn.asm.utils.transformer.ClassFileSource

/**
 * 默认全局注册表门面。
 *
 * 所有静态入口委托同一个注册表。多房间或插件环境应创建各自的 [MixinRegistry]，显式传给
 * [kim.der.relaycn.asm.transformer.AsmProcessor] 和 [AsmScanner]；独立实例不会混入全局规则。
 * Agent 使用 [kim.der.relaycn.asm.agent.AsmCore.bindRegistry] 绑定目标加载器。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
object AsmRegistry {
    internal val defaultRegistry = MixinRegistry()

    /**
     * 向默认全局注册表注册 classfile，解析与去重规则见 [MixinRegistry.register]。
     * @param bytes Mixin classfile；注册时复制快照
     * @param source 依赖资源来源，同一来源实例与类名共同决定身份
     */
    @JvmStatic
    fun register(bytes: ByteArray, source: ClassFileSource) = defaultRegistry.register(bytes, source)

    /**
     * 便捷注册已加载的类，只读取类名及定义加载器的资源；不会枚举反射成员或初始化 Mixin。
     * @param type 调用方已取得的 Mixin Class
     * @throws IllegalStateException 所需 classfile 不可用
     * @throws IllegalArgumentException 资源类名不匹配
     * @see MixinRegistry.register
     */
    @JvmStatic
    fun register(type: Class<*>) = defaultRegistry.register(type)

    /**
     * 向默认全局注册表追加路径规则，不要求类级 AsmMixin 注解。
     * @param bytes Mixin classfile
     * @param source 依赖资源来源
     * @param pathMatcher 接收目标 internal name；可并发或重入执行
     * @see MixinRegistry.registerWithPathMatcher
     */
    @JvmStatic
    fun registerWithPathMatcher(
        bytes: ByteArray,
        source: ClassFileSource,
        pathMatcher: Find<String, Boolean>,
    ) = defaultRegistry.registerWithPathMatcher(bytes, source, pathMatcher)

    /**
     * 用已加载类的资源追加全局路径规则，每次调用独立注册。
     * @param type 已加载的 Mixin Class
     * @param pathMatcher 接收目标 internal name 的匹配器
     * @throws IllegalStateException 所需 classfile 不可用
     * @throws IllegalArgumentException 资源类名不匹配
     */
    @JvmStatic
    fun registerWithPathMatcher(type: Class<*>, pathMatcher: Find<String, Boolean>) =
        defaultRegistry.registerWithPathMatcher(type, pathMatcher)

    /**
     * 查询全局规则，按优先级降序、同优先级注册顺序返回快照。
     * @param targetClass 目标 internal name
     * @return 匹配列表；无匹配时为空，匹配器异常原样传播
     * @see MixinRegistry.getForTarget
     */
    @JvmStatic
    fun getForTarget(targetClass: String): List<AsmInfo> = defaultRegistry.getForTarget(targetClass)

    /** 清理默认全局规则、扫描来源和缓存；不清理独立注册表或 Agent 加载器绑定。 */
    @JvmStatic
    fun clear() = defaultRegistry.clear()
}
