/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.agent

import kim.der.relaycn.asm.MixinRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import java.security.ProtectionDomain
import java.util.IdentityHashMap

/**
 * ASM 改写入口门面。
 *
 * 该类通过静态持有 [AsmBootstrap] 实例，将 `ClassFileTransformer.transform` 复用为可被普通类加载流程调用的工具方法。
 * 当 agent 尚未初始化时，[transform] 系列方法会直接返回原始字节码。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
open class AsmCore {
    /**
     * 设置当前框架类定义持有的 agent 实例。
     *
     * 该入口由 [AsmBootstrap] 初始化时调用，用于让静态 [transform] 方法复用同一个 transformer 实例。
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    protected val setAgent = { agent: AsmBootstrap -> Companion.agent = agent }

    /** 保存当前 agent 与按加载器绑定的注册表，并为每次转换选择处理器。 */
    companion object {
        @Volatile
        private var agent: AsmBootstrap? = null
        private val defaultProcessor = AsmProcessor()
        private val registryBindings = IdentityHashMap<ClassLoader?, AsmProcessor>()

        /**
         * 为目标加载器绑定独立注册表；只按 loader 对象身份匹配，不沿父链查找。
         *
         * 绑定后完全使用该表，包括空表；不会合并默认全局规则。替换绑定只影响之后开始的转换，
         * 已取得处理器的转换仍使用旧表。绑定不启动 Agent，也不会重转换已定义的类。
         * 表与 loader 被强引用，宿主结束使用后必须调用 [unbindRegistry]，并释放或清理注册表。
         * Mixin 来源 loader 可以与目标不同；运行期 handler 仍须对目标 loader 可见。
         * 调用方必须与 Agent 共用同一份框架 API 类定义；child-first 插件应将框架包委派给宿主。
         *
         * @param loader 定义目标类的加载器；null 表示 bootstrap loader
         * @param registry 此目标加载器使用的注册表
         * @author Codex
         * @date 2026-12-07
         */
        @JvmStatic
        fun bindRegistry(loader: ClassLoader?, registry: MixinRegistry) {
            synchronized(registryBindings) {
                registryBindings[loader] = AsmProcessor(registry)
            }
        }

        /**
         * 解除目标加载器绑定，之后的新转换恢复使用默认全局注册表。
         *
         * 不清理可能被其他加载器共用的注册表，也不关闭 loader 或改变已经定义的类。
         * 正在转换的调用可能继续持有旧处理器，宿主应先结束该环境的加载工作再解绑。
         * @param loader 要解除绑定的目标加载器；null 表示 bootstrap loader
         * @author Codex
         * @date 2026-12-07
         */
        @JvmStatic
        fun unbindRegistry(loader: ClassLoader?) {
            synchronized(registryBindings) {
                registryBindings.remove(loader)
            }
        }

        // 只在查表时持锁，资源读取与用户匹配器不在绑定锁内执行。新建 Agent 不重置这些绑定。
        internal fun processorFor(loader: ClassLoader?): AsmProcessor = synchronized(registryBindings) {
            registryBindings[loader] ?: defaultProcessor
        }

        /**
         * 对指定类字节码执行已注册的 ASM 改写。
         *
         * 该重载适用于普通类加载路径：不提供重定义与保护域信息。
         *
         * @param loader 目标类的 [ClassLoader]；可能为 `null`
         * @param className 目标类 internal name，例如 `"java/util/List"`
         * @param classfileBuffer 原始 classfile 字节码
         * @return 转换后的字节码；若未启用 agent 或无需改写则返回原始字节码
         *
         * @author Dr (dr@der.kim)
         * @date 2025-11-24
         */
        @JvmStatic
        fun transform(
            loader: ClassLoader?,
            className: String,
            classfileBuffer: ByteArray,
        ): ByteArray = transform(loader, className, null, null, classfileBuffer)

        /**
         * 对指定类字节码执行已注册的 ASM 改写。
         *
         * @param loader 目标类的 [ClassLoader]；可能为 `null`
         * @param className 目标类 internal name，例如 `"java/util/List"`
         * @param classBeingRedefined 触发重定义/重转换时为原 class；普通加载时为 `null`
         * @param protectionDomain 保护域信息；可能为 `null`
         * @param classfileBuffer 原始 classfile 字节码
         * @return 转换后的字节码；若未启用 agent 或无需改写则返回原始字节码
         *
         * @author Dr (dr@der.kim)
         * @date 2025-11-24
         */
        @JvmStatic
        fun transform(
            loader: ClassLoader?,
            className: String,
            classBeingRedefined: Class<*>?,
            protectionDomain: ProtectionDomain?,
            classfileBuffer: ByteArray,
        ): ByteArray = agent?.transform(loader, className, classBeingRedefined, protectionDomain, classfileBuffer) ?: classfileBuffer
    }
}

