/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.agent

import kim.der.relaycn.asm.transformer.AsmProcessor
import java.lang.instrument.ClassFileTransformer
import java.lang.instrument.IllegalClassFormatException
import java.lang.instrument.Instrumentation
import java.security.ProtectionDomain

/**
 * ASM Java Agent 启动入口。
 *
 * 该 agent 作为 [ClassFileTransformer] 挂载到 JVM 类加载链路中，在满足条件时对类字节码应用 ASM 改写。
 * 改写集合由 [AsmCore.bindRegistry] 绑定的目标加载器注册表决定，未绑定时使用全局
 * [kim.der.relaycn.asm.AsmRegistry]。每次转换只读取一个注册表，不沿父加载器查找绑定。
 *
 * 启动前请先通过 [kim.der.relaycn.asm.AsmRegistry] 或 [kim.der.relaycn.asm.AsmScanner] 注册 Mixin；
 * 未注册任何目标时，[transform] 会直接返回原始字节码。
 *
 * JVM 标准入口：
 * - `-javaagent:ASM-Framework-<version>-agent.jar` 走 [premain]（包含运行依赖）
 * - 运行期 `VirtualMachine.attach` 走 [agentmain]
 *
 * JAR Manifest 应声明 `Premain-Class` / `Agent-Class` 为 `kim.der.relaycn.asm.agent.AsmBootstrap`。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Suppress("UNUSED")
class AsmBootstrap :
    AsmCore(),
    ClassFileTransformer {
    init {
        setAgent(this)
    }

    /**
     * 对目标类字节码执行 ASM 改写。
     *
     * 由 [AsmProcessor.transform] 使用一次注册快照完成读取、改写与写回，避免匹配器重入注册时
     * 同次转换混用不同快照。没有匹配或没有实际改写时，直接返回原始字节码。
     * 通过 [loader] 身份选择注册表，并从该 loader 读取目标依赖资源；绑定表为空时不混入默认规则。
     * 重定义类与保护域参数仅保留 Java agent 契约。
     *
     * @param loader 定义该类的 [ClassLoader]；当使用 bootstrap loader 时可能为 `null`
     * @param className 目标类 internal name，例如 `"java/util/List"`
     * @param classBeingRedefined 触发重定义/重转换时为原 class；普通加载时为 `null`
     * @param protectionDomain 保护域信息；可能为 `null`
     * @param classfileBuffer 原始 classfile 字节码；不得修改入参数组内容
     * @return 转换后的字节码；若不需要转换则返回原始字节码
     * @throws IllegalClassFormatException 当输入不是合法 classfile 时抛出
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @Throws(IllegalClassFormatException::class)
    override fun transform(
        loader: ClassLoader?,
        className: String,
        classBeingRedefined: Class<*>?,
        protectionDomain: ProtectionDomain?,
        classfileBuffer: ByteArray,
    ): ByteArray = AsmCore.processorFor(loader).transform(
        className, classfileBuffer, kim.der.relaycn.asm.utils.transformer.ClassFileSource.fromLoader(loader),
    )

    /** 提供 JVM agent 启动入口；安装状态只在当前框架类定义内共享。 */
    companion object {
        private var installed = false
        @Volatile
        private var installedInstrumentation: Instrumentation? = null

        /**
         * JVM `-javaagent` 启动入口。
         *
         * 在应用 `main` 之前注册 transformer。当前实现忽略 [agentArgs]；
         * Mixin 仍需由宿主在 agent 加载后、目标类加载前完成注册或扫描。
         * 同一份框架类定义只安装一次，重复 premain/agentmain 不叠加 transformer。
         *
         * @param agentArgs `-javaagent` 等号后的可选参数；当前未使用，可为 `null`
         * @param instrumentation JVM 注入的 instrumentation 实例
         *
         * @author Dr (dr@der.kim)
         * @date 2026-07-09
         */
        @JvmStatic
        fun premain(
            agentArgs: String?,
            instrumentation: Instrumentation,
        ) {
            install(instrumentation)
        }

        /**
         * JVM 运行期 attach agent 入口。
         *
         * 通过 [Instrumentation.addTransformer] 注册 [AsmBootstrap] 实例，并允许后续 retransform。
         * 当前实现忽略 [agentArgs]；已通过 premain 或 agentmain 安装时直接返回。
         *
         * @param agentArgs attach 时传入的可选参数；当前未使用，可为 `null`
         * @param instrumentation JVM 注入的 instrumentation 实例
         *
         * @author Dr (dr@der.kim)
         * @date 2026-07-09
         */
        @JvmStatic
        fun agentmain(
            agentArgs: String?,
            instrumentation: Instrumentation,
        ) {
            install(instrumentation)
        }

        /**
         * 兼容旧的单参数 agent 安装入口。
         *
         * JVM 标准 agent 入口需要 `(String, Instrumentation)`；该方法仅供宿主代码直接调用安装 transformer。
         *
         * @param instrumentation JVM 注入的 instrumentation 实例
         *
         * @author Dr (dr@der.kim)
         * @date 2025-11-24
         */
        @JvmStatic
        @Deprecated(
            message = "请使用 agentmain(String?, Instrumentation) 或 premain(String?, Instrumentation)",
            replaceWith = ReplaceWith("agentmain(null, instrumentation)"),
        )
        fun agentmain(instrumentation: Instrumentation) {
            install(instrumentation)
        }

        /**
         * 对已加载且有 Mixin 匹配的类执行 retransform，用于动态 attach 或运行期注册 Mixin 之后。
         *
         * 按 [batchSize] 分批调用 [Instrumentation.retransformClasses]；某一批失败时逐个重试以定位失败的类，
         * 其余类照常处理。数组、基本类型、不可修改的类与没有匹配的类会被跳过。
         * 匹配使用各类加载器当前绑定的注册表，与 [transform] 一致。
         *
         * @param batchSize 每批 retransform 的类数量，必须大于 0
         * @return 成功 retransform 的类与失败原因
         * @throws IllegalStateException Agent 尚未通过 premain 或 agentmain 安装时抛出
         * @throws IllegalArgumentException [batchSize] 不大于 0 时抛出
         */
        @JvmStatic
        @JvmOverloads
        fun retransformLoaded(batchSize: Int = DEFAULT_RETRANSFORM_BATCH): RetransformResult {
            val instrumentation = checkNotNull(installedInstrumentation) { "AsmBootstrap is not installed" }
            return retransformLoaded(instrumentation, batchSize)
        }

        internal fun retransformLoaded(instrumentation: Instrumentation, batchSize: Int): RetransformResult {
            require(batchSize > 0) { "batchSize must be positive: $batchSize" }
            val failures = LinkedHashMap<Class<*>, Throwable>()
            val candidates = instrumentation.allLoadedClasses.filter { type ->
                // 数组与基本类型按 JVM 规范总是不可修改，无需单独判断。
                if (!instrumentation.isModifiableClass(type)) {
                    return@filter false
                }
                var matched = false
                attempt({ failures[type] = it }) {
                    matched = AsmCore.processorFor(type.classLoader).shouldTransform(type.name.replace('.', '/'))
                }
                matched
            }
            val retransformed = ArrayList<Class<*>>()
            for (batch in candidates.chunked(batchSize)) {
                var batchFailed = false
                attempt({ batchFailed = true }) { instrumentation.retransformClasses(*batch.toTypedArray()) }
                if (!batchFailed) {
                    retransformed += batch
                    continue
                }
                // 批量失败时无法得知是哪一个类，逐个重试以隔离失败项。
                for (type in batch) {
                    var failed = false
                    attempt({ failed = true; failures[type] = it }) { instrumentation.retransformClasses(type) }
                    if (!failed) retransformed += type
                }
            }
            return RetransformResult(retransformed, failures)
        }

        // 只收集可归因于单个类的失败；VirtualMachineError 等致命错误照常抛出。
        private inline fun attempt(onFailure: (Throwable) -> Unit, block: () -> Unit) {
            try {
                block()
            } catch (failure: Throwable) {
                if (failure !is Exception && failure !is LinkageError) throw failure
                onFailure(failure)
            }
        }

        private const val DEFAULT_RETRANSFORM_BATCH = 50

        /**
         * 安装一次 transformer，并允许后续 retransform 已加载类；注册失败时保留重试机会。
         */
        @Synchronized
        private fun install(instrumentation: Instrumentation) {
            if (installed) return
            instrumentation.addTransformer(AsmBootstrap(), true)
            installed = true
            installedInstrumentation = instrumentation
        }
    }
}
