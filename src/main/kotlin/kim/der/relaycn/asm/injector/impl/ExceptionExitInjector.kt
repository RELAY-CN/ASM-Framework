/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector.impl

import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.Slice
import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.injector.AbstractAsmInjector
import kim.der.relaycn.asm.injector.util.AsmMethodCallGenerator
import kim.der.relaycn.asm.injector.util.ParameterMapper
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.*
import java.lang.reflect.Method

/**
 * 通过最低优先级的 catch 观察逸出异常，保留原异常对象和既有 catch/finally 顺序。
 *
 * 入口复制参数到独立槽位，避免异常合流后参数槽被复用成其他类型或 TOP。
 * 回调和重抛位于自身保护区外，不会递归捕获回调失败；多个注入器按应用顺序嵌套。
 * 原有内部 catch/finally 先处理，未逸出的异常和正常返回均不通知。
 * 后续 Mixin 的 HEAD 插在本次快照和保护区之前，不在本次观察范围内。
 *
 * @param method 声明非内联 EXCEPTION_EXIT 的 handler
 * @param asmInfo 当前 Mixin 注册信息
 * @author Codex
 * @date 2026-12-03
 */
internal class ExceptionExitInjector(method: Method, asmInfo: AsmInfo) : AbstractAsmInjector(method, asmInfo) {
    /**
     * 保存入口参数并在原方法体外围追加 Throwable 处理器。
     *
     * 先生成和校验回调，再写入指令；不改变原异常表的相对顺序。
     *
     * @param target 本次改写的目标方法
     * @return 存在可包裹方法体时返回 true；抽象、native 或空方法体返回 false
     * @throws IllegalStateException 构造方法、inline、取消或定位参数不支持，或绑定无法映射
     * @author Codex
     * @date 2026-12-03
     */
    override fun inject(target: MethodNode): Boolean {
        val annotation = asmMethod.getAnnotation(AsmInject::class.java) ?: return false
        check(!annotation.inline && !annotation.cancellable) {
            "EXCEPTION_EXIT does not support inline or cancellable handlers"
        }
        check(annotation.at == At() && annotation.slice == Slice() && annotation.ordinal == -1) {
            "EXCEPTION_EXIT is method-wide and does not support At, Slice or ordinal"
        }
        check(target.name != "<init>") { "EXCEPTION_EXIT does not support constructor targets" }
        if (target.access and (Opcodes.ACC_ABSTRACT or Opcodes.ACC_NATIVE) != 0 || target.instructions.size() == 0) {
            return false
        }

        val isStatic = target.access and Opcodes.ACC_STATIC != 0
        val types = Type.getArgumentTypes(target.desc)
        var nextSlot = localEnd(target)
        val prefix = InsnList()
        val receiverSlot = if (isStatic) 0 else nextSlot++
        if (!isStatic) {
            prefix.add(VarInsnNode(Opcodes.ALOAD, 0))
            prefix.add(VarInsnNode(Opcodes.ASTORE, receiverSlot))
        }
        var originalSlot = if (isStatic) 0 else 1
        val argumentSlots = IntArray(types.size) { index ->
            val type = types[index]
            val savedSlot = nextSlot
            prefix.add(VarInsnNode(type.getOpcode(Opcodes.ILOAD), originalSlot))
            prefix.add(VarInsnNode(type.getOpcode(Opcodes.ISTORE), savedSlot))
            originalSlot += type.size
            nextSlot += type.size
            savedSlot
        }

        val start = LabelNode()
        val end = LabelNode()
        val handler = LabelNode()
        prefix.add(start)
        val throwableSlot = nextSlot++
        val suffix = InsnList().apply {
            add(end)
            add(handler)
            add(VarInsnNode(Opcodes.ASTORE, throwableSlot))
        }
        val callbackSlot = if (AsmMethodCallGenerator.needsCallbackInfo(asmMethod)) {
            AsmMethodCallGenerator.generateCallbackInfoCreation(suffix, asmMethod)
            nextSlot++.also { suffix.add(VarInsnNode(Opcodes.ASTORE, it)) }
        } else {
            null
        }
        AsmMethodCallGenerator.generateMethodCall(
            suffix, asmMethod, asmInfo, target, callbackSlot, asmInfo.targetClassName, null,
            ParameterMapper.BindingContext(argumentSlots, receiverSlot, throwableSlot),
        )
        AsmMethodCallGenerator.generatePopReturnValue(suffix, asmMethod)
        suffix.add(VarInsnNode(Opcodes.ALOAD, throwableSlot))
        suffix.add(InsnNode(Opcodes.ATHROW))

        // 先完整校验并生成回调，再一次性修改目标；处理器追加到原异常表之后。
        target.instructions.insert(prefix)
        target.instructions.add(suffix)
        target.tryCatchBlocks.add(TryCatchBlockNode(start, end, handler, "java/lang/Throwable"))
        target.maxLocals = nextSlot
        return true
    }

    /**
     * 同时考虑 maxLocals 和此前注入但尚未写回的临时槽位，避免覆盖其他注入器的数据。
     *
     * @param target 已包含前置改写的目标方法
     * @return 首个未占用槽位；宽类型按两个槽位计算
     */
    private fun localEnd(target: MethodNode): Int {
        val parameterEnd = Type.getArgumentTypes(target.desc).sumOf { it.size } +
            if (target.access and Opcodes.ACC_STATIC == 0) 1 else 0
        var end = maxOf(target.maxLocals, parameterEnd)
        for (instruction in target.instructions) {
            when (instruction) {
                is VarInsnNode -> {
                    val width = when (instruction.opcode) {
                        Opcodes.LLOAD, Opcodes.LSTORE, Opcodes.DLOAD, Opcodes.DSTORE -> 2
                        else -> 1
                    }
                    end = maxOf(end, instruction.`var` + width)
                }
                is IincInsnNode -> end = maxOf(end, instruction.`var` + 1)
            }
        }
        return end
    }
}
