/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector.impl

import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.utils.transformer.ClassHierarchy
import kim.der.relaycn.asm.injector.AbstractAsmInjector
import kim.der.relaycn.asm.injector.impl.TailInjector.Companion.RETURN_OPS
import kim.der.relaycn.asm.injector.util.AsmMethodCallGenerator
import kim.der.relaycn.asm.injector.util.LocalSlots
import kim.der.relaycn.asm.utils.transformer.InstructionUtil
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.*
import kim.der.relaycn.asm.data.MixinMethod
import kim.der.relaycn.asm.data.MixinAnnotations

/**
 * TAIL 注入器。
 *
 * 在目标方法的返回指令之前插入 ASM 方法调用。当前实现会对每个 RETURN 位置插入调用副本；
 * 若方法没有 RETURN 指令则为零命中，不在异常出口或无限循环末尾插入。非 `void` 目标方法使用 [CallbackInfo] 首参时，
 * 注入器会把当前返回值预置到回调对象，并在 handler 调用后回写回调中的返回值。
 * 当 [AsmInject.cancellable] 为 `true` 时，TAIL handler 可通过 [CallbackInfo.setReturnValue] 或
 * [CallbackInfo.cancel] 标记取消；取消分支会直接返回回调值，不再继续后续 TAIL 注入逻辑。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
class TailInjector(
    method: MixinMethod,
    asmInfo: AsmInfo,
    hierarchy: ClassHierarchy,
) : AbstractAsmInjector(method, asmInfo, hierarchy) {
    /**
     * 在目标方法尾部注入 ASM 调用。
     *
     * @param target 目标方法
     * @return 成功插入指令后返回 `true`
     * @throws RuntimeException 参数映射或字节码结构不合法时抛出
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    override fun inject(target: MethodNode): Boolean = injectCount(target) > 0

    /**
     * 执行与 [inject] 相同的插入，并返回实际插入的注入点数量。
     *
     * @param target 目标方法
     * @return 插入的注入点数；未命中时为 0
     */
    override fun injectCount(target: MethodNode): Int {
        val injectAnnotation = asmMethod.getAnnotation(MixinAnnotations.ASM_INJECT)
        val needsCallbackInfo = AsmMethodCallGenerator.needsCallbackInfo(asmMethod, hierarchy)
        val returnType = Type.getReturnType(target.desc)
        val instructions = target.instructions
        var injectionCount = 0
        // 同一方法各出口返回类型相同，且临时值总是先写后读，无需为每个出口重复分配。
        val temporaryStart by lazy(LazyThreadSafetyMode.NONE) { LocalSlots.nextFree(target) }

        for (insn in instructions.toArray()) {
            if (insn is InsnNode && insn.opcode in RETURN_OPS) {
                instructions.insertBefore(
                    insn,
                    buildTailInjection(
                        target = target,
                        returnType = returnType,
                        returnVarIndex = if (returnType != Type.VOID_TYPE) temporaryStart else null,
                        callbackVarIndex = if (needsCallbackInfo) temporaryStart + returnType.size else null,
                        cancellable = injectAnnotation?.cancellable == true,
                        localCaptureAnchor = insn,
                    ),
                )
                injectionCount++
            }
        }

        // ATHROW 的栈顶是异常对象，不能按目标返回类型保存；零命中交由上层契约校验。
        return injectionCount
    }

    /**
     * 构造单个 TAIL 注入点的指令。
     *
     * 非 `void` 返回点进入该方法时，原返回值已经在操作数栈顶。方法会先把它保存到局部变量，
     * 再创建可选回调、调用 handler，最后把需要返回的值重新压回栈顶。
     *
     * @param target 目标方法
     * @param returnType 目标方法返回类型
     * @param returnVarIndex 所有出口复用的返回值槽；void 时为 null
     * @param callbackVarIndex 所有出口复用的回调槽；无回调时为 null
     * @param cancellable 回调是否允许取消
     * @param localCaptureAnchor 当前 TAIL 返回点指令，用于 [kim.der.relaycn.asm.api.annotation.Local] 作用域判断
     * @return 可插入到目标返回点前的指令列表
     *
     * @author Dr (dr@der.kim)
     * @date 2026-05-31
     */
    private fun buildTailInjection(
        target: MethodNode,
        returnType: Type,
        returnVarIndex: Int?,
        callbackVarIndex: Int?,
        cancellable: Boolean,
        localCaptureAnchor: AbstractInsnNode?,
    ): InsnList {
        val il = InsnList()
        if (returnVarIndex != null) {
            il.add(storeReturnValue(returnType, returnVarIndex))
        }

        if (callbackVarIndex != null) {
            AsmMethodCallGenerator.generateCallbackInfoCreation(
                il = il,
                asmMethod = asmMethod,
                hierarchy = hierarchy,
                cancellable = cancellable,
                returnValueType = returnType.takeIf { it != Type.VOID_TYPE },
                returnValueVarIndex = returnVarIndex,
            )
            il.add(VarInsnNode(Opcodes.ASTORE, callbackVarIndex))
        }

        AsmMethodCallGenerator.generateMethodCall(
            il,
            asmMethod,
            asmInfo, hierarchy,
            target,
            callbackVarIndex,
            localCaptureAnchor = localCaptureAnchor,
        )

        // TAIL handler 的返回值不参与目标方法返回，必须始终丢弃以保持返回值栈顶不变。
        if (Type.getReturnType(asmMethod.descriptor) != Type.VOID_TYPE) {
            AsmMethodCallGenerator.generatePopReturnValue(il, asmMethod)
        }

        if (callbackVarIndex != null) {
            if (returnType != Type.VOID_TYPE && returnVarIndex != null) {
                applyCallbackReturnValue(il, callbackVarIndex, returnType, returnVarIndex)
                if (cancellable) {
                    addCancellationReturn(il, callbackVarIndex, returnType)
                }
            } else if (cancellable) {
                addCancellationReturn(il, callbackVarIndex, returnType)
            }
        } else if (returnType != Type.VOID_TYPE && returnVarIndex != null) {
            il.add(InstructionUtil.loadParam(returnType, returnVarIndex))
        }

        return il
    }

    /**
     * 构造保存返回值到局部变量的指令。
     *
     * @param returnType 返回值类型
     * @param varIndex 局部变量槽位
     * @return 对应 `xSTORE` 指令
     *
     * @author Dr (dr@der.kim)
     * @date 2026-05-31
     */
    private fun storeReturnValue(
        returnType: Type,
        varIndex: Int,
    ): VarInsnNode =
        when (returnType.sort) {
            Type.BOOLEAN, Type.BYTE, Type.SHORT, Type.INT, Type.CHAR -> VarInsnNode(Opcodes.ISTORE, varIndex)
            Type.LONG -> VarInsnNode(Opcodes.LSTORE, varIndex)
            Type.FLOAT -> VarInsnNode(Opcodes.FSTORE, varIndex)
            Type.DOUBLE -> VarInsnNode(Opcodes.DSTORE, varIndex)
            else -> VarInsnNode(Opcodes.ASTORE, varIndex)
        }

    /**
     * 将回调对象中的返回值写回保存返回值的局部变量。
     *
     * @param il 指令列表
     * @param callbackVarIndex 回调对象槽位
     * @param returnType 目标返回类型
     * @param returnVarIndex 保存返回值的槽位
     *
     * @author Dr (dr@der.kim)
     * @date 2026-05-31
     */
    private fun applyCallbackReturnValue(
        il: InsnList,
        callbackVarIndex: Int,
        returnType: Type,
        returnVarIndex: Int,
    ) {
        il.add(VarInsnNode(Opcodes.ALOAD, callbackVarIndex))
        il.add(
            MethodInsnNode(
                Opcodes.INVOKEVIRTUAL,
                "kim/der/relaycn/asm/api/annotation/CallbackInfo",
                "getReturnValue",
                "()Ljava/lang/Object;",
                false,
            ),
        )
        InstructionUtil.unbox(returnType).forEach { il.add(it) }
        il.add(storeReturnValue(returnType, returnVarIndex))
        il.add(InstructionUtil.loadParam(returnType, returnVarIndex))
    }

    /**
     * 追加可取消 TAIL 的提前返回分支。
     *
     * @param il 指令列表
     * @param callbackVarIndex 回调对象槽位
     * @param returnType 目标返回类型
     *
     * @author Dr (dr@der.kim)
     * @date 2026-05-31
     */
    private fun addCancellationReturn(
        il: InsnList,
        callbackVarIndex: Int,
        returnType: Type,
    ) {
        val continueLabel = LabelNode()
        il.add(VarInsnNode(Opcodes.ALOAD, callbackVarIndex))
        il.add(
            MethodInsnNode(
                Opcodes.INVOKEVIRTUAL,
                "kim/der/relaycn/asm/api/annotation/CallbackInfo",
                "isCancelled",
                "()Z",
                false,
            ),
        )
        il.add(JumpInsnNode(Opcodes.IFEQ, continueLabel))
        il.add(InstructionUtil.makeReturn(returnType))
        il.add(continueLabel)
    }

    /** 仅含本类私有的共享常量与辅助成员，例如返回指令操作码集合；不提供公开成员。 */
    companion object {
        private val RETURN_OPS =
            setOf(
                Opcodes.RETURN,
                Opcodes.IRETURN,
                Opcodes.LRETURN,
                Opcodes.FRETURN,
                Opcodes.DRETURN,
                Opcodes.ARETURN,
            )
    }
}
