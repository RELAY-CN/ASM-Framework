/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector.util

import kim.der.relaycn.asm.data.AsmInfo
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TryCatchBlockNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.AnalyzerException
import org.objectweb.asm.tree.analysis.Frame
import org.objectweb.asm.tree.analysis.SourceInterpreter
import org.objectweb.asm.tree.analysis.SourceValue

/**
 * 直接字符串实参匹配工具。
 *
 * 该工具只判断调用指令消费的参数值是否直接来自 `LDC String`，不追踪局部变量写回、字符串拼接、
 * 方法返回值或 bootstrap 常量。它服务于需要稳定锁定固定字符串调用点的注解式参数补丁。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
internal object DirectStringArgumentMatcher {
    private const val LDC_PREFIX = "ldc="
    private const val STRING_PREFIX = "string="

    /**
     * 解析必须存在的直接字符串过滤条件。
     *
     * `ldc=` 与 `string=` 是等价写法；调用方要求必须声明过滤值时，空参数会快速失败。
     * 前缀后的内容按业务字符串精确保留，不能修剪前后空格。
     *
     * @param args 注解声明的 `At.args`
     * @param annotationName 用于错误消息的注解与注入点名称
     * @return 仅供本次方法扫描使用的过滤器
     * @throws IllegalArgumentException 未声明、重复声明或声明了未知过滤前缀时抛出
     */
    fun required(
        asmInfo: AsmInfo,
        method: MethodNode,
        args: Array<String>,
        annotationName: String,
    ): Filter {
        require(args.isNotEmpty()) {
            "$annotationName requires at.args entry ldc=<string> or string=<string>"
        }
        require(args.size == 1) {
            "$annotationName supports only one at.args entry ldc=<string> or string=<string>"
        }
        val literal = parseSingleFilter(
            arg = args.single(),
            message = "$annotationName requires at.args entry ldc=<string> or string=<string>",
        )
        return Filter(asmInfo, method, annotationName, literal)
    }

    /**
     * 解析可选的直接字符串过滤条件。
     *
     * 空参数表示不启用过滤；一旦声明参数，就只能是唯一的 `ldc=<string>` 或 `string=<string>`。
     * 前缀后的内容按业务字符串精确保留，不能修剪前后空格。
     *
     * @param args 注解声明的 `At.args`
     * @param annotationName 用于错误消息的注解与注入点名称
     * @return 仅供本次方法扫描使用的过滤器；未启用过滤时返回 `null`
     * @throws IllegalArgumentException 声明了多个参数或未知过滤前缀时抛出
     */
    fun optional(
        asmInfo: AsmInfo,
        method: MethodNode,
        args: Array<String>,
        annotationName: String,
    ): Filter? {
        if (args.isEmpty()) {
            return null
        }
        val message = "$annotationName supports at.args only as a single ldc=<string> or string=<string> direct string filter"
        require(args.size == 1) { message }
        return Filter(asmInfo, method, annotationName, parseSingleFilter(args.single(), message))
    }

    /** 在首个候选改写前分析一次，后续候选继续使用同一份原始指令下标和帧。 */
    class Filter(
        private val asmInfo: AsmInfo,
        private val method: MethodNode,
        private val annotationName: String,
        private val literal: String,
    ) {
        private var frames: Array<Frame<SourceValue>?>? = null

        fun matches(index: Int, insn: AbstractInsnNode): Boolean {
            val desc = when (insn) {
                is MethodInsnNode -> insn.desc
                is InvokeDynamicInsnNode -> insn.desc
                else -> return false
            }
            val count = Type.getArgumentCount(desc)
            if (count == 0) return false
            val snapshot = frames ?: analyzeFrames(asmInfo, method, annotationName).also { frames = it }
            val frame = snapshot[index] ?: return false
            // ASM 按值计数，long/double 各占一项。只检查实参，不包含 receiver 及其下方的栈值。
            for (slot in frame.stackSize - count until frame.stackSize) {
                val sources = frame.getStack(slot).insns
                // 改写作用于整条调用指令，某条路径上的单个匹配不能代表合流后的值。
                if (sources.isNotEmpty() && sources.all { it is LdcInsnNode && it.cst == literal }) return true
            }
            return false
        }
    }

    /**
     * 使用 ASM 数据流分析获取每条指令执行前的来源集合。
     *
     * SourceInterpreter 只记录直接来源指令集合，足够判断调用参数是否由目标 `LDC String` 直接压栈。
     * 分析会按当前指令重新计算并更新 maxStack/maxLocals，支持前置 Mixin 已增加栈或临时槽的情况。
     *
     * @param asmInfo 当前 ASM 注册信息
     * @param method 目标方法
     * @param annotationName 用于错误消息的注解与注入点名称
     * @return 与指令数组下标对应的分析帧
     * @throws IllegalStateException ASM 分析失败时抛出，消息保留目标方法签名方便定位
     */
    private fun analyzeFrames(
        asmInfo: AsmInfo,
        method: MethodNode,
        annotationName: String,
    ): Array<Frame<SourceValue>?> =
        try {
            // 前置 Mixin 可能已增加操作数栈与局部槽，旧 maxs 不能作为当前分析的容量上限。
            Analyzer(DirectArgumentSourceInterpreter()).analyzeAndComputeMaxs(analysisOwner(asmInfo), method)
        } catch (e: AnalyzerException) {
            throw IllegalStateException(
                "$annotationName cannot analyze target method ${method.name}${method.desc}",
                e,
            )
        }

    /**
     * 解析单个过滤参数。
     *
     * @param arg `At.args` 中的单个参数
     * @param message 参数不合法时使用的错误消息
     * @return 需要匹配的字符串常量
     */
    private fun parseSingleFilter(
        arg: String,
        message: String,
    ): String {
        return when {
            arg.startsWith(LDC_PREFIX) -> arg.substringAfter(LDC_PREFIX)
            arg.startsWith(STRING_PREFIX) -> arg.substringAfter(STRING_PREFIX)
            else -> throw IllegalArgumentException(message)
        }
    }

    /**
     * 解析数据流分析使用的 owner。
     *
     * 优先使用当前查询目标类；直接构造注册信息时才使用声明目标或 ASM 类名，因为本次来源分析
     * 不依赖 owner 的继承关系或类加载。
     *
     * @param asmInfo 当前 ASM 注册信息
     * @return JVM internal name
     */
    private fun analysisOwner(asmInfo: AsmInfo): String =
        asmInfo.targetClassName
            ?: asmInfo.targets.firstOrNull()
            ?: asmInfo.asmClass.type.internalName

    // 默认异常值来源为空，与 LDC 合并后会消失。保留 handler 标签作为非字面量来源。
    private class DirectArgumentSourceInterpreter : SourceInterpreter(Opcodes.ASM9) {
        override fun newExceptionValue(
            tryCatchBlockNode: TryCatchBlockNode,
            handlerFrame: Frame<SourceValue>,
            exceptionType: Type,
        ): SourceValue = SourceValue(exceptionType.size, tryCatchBlockNode.handler)
    }
}
