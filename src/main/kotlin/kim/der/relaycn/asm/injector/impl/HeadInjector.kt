/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector.impl

import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.utils.transformer.ClassHierarchy
import kim.der.relaycn.asm.injector.AbstractAsmInjector
import kim.der.relaycn.asm.injector.util.AsmMethodCallGenerator
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.*
import kim.der.relaycn.asm.data.MixinMethod
import kim.der.relaycn.asm.data.MixinAnnotations

/**
 * HEAD 注入器。
 *
 * 在目标方法第一条指令前插入 ASM 方法调用；当 ASM 方法需要 [kim.der.relaycn.asm.api.annotation.CallbackInfo] 时，
 * 会创建回调对象并在取消分支生成提前返回逻辑。普通 HEAD handler 的返回值不会替换目标方法结果，
 * 插入后会立即丢弃，以保持目标方法入口栈为空。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
class HeadInjector(
    method: MixinMethod,
    asmInfo: AsmInfo,
    hierarchy: ClassHierarchy,
) : AbstractAsmInjector(method, asmInfo, hierarchy) {
    /**
     * 在目标方法开头注入 ASM 调用。
     *
     * @param target 目标方法
     * @return 成功插入指令后返回 `true`
     * @throws RuntimeException 参数映射、返回值生成或字节码结构不合法时抛出
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    override fun inject(target: MethodNode): Boolean {
        val injectAnnotation = asmMethod.getAnnotation(MixinAnnotations.ASM_INJECT)
        val il = InsnList()

        // 创建 CallbackInfo 实例（如果需要）
        val needsCallbackInfo = AsmMethodCallGenerator.needsCallbackInfo(asmMethod, hierarchy)

        var callbackVarIndex: Int? = null
        if (needsCallbackInfo) {
            AsmMethodCallGenerator.generateCallbackInfoCreation(il, asmMethod, hierarchy, injectAnnotation?.cancellable == true)
            callbackVarIndex = allocateLocalVariable(target, Type.getObjectType("kim/der/relaycn/asm/api/annotation/CallbackInfo"))
            il.add(VarInsnNode(Opcodes.ASTORE, callbackVarIndex))
        }

        // 生成调用 ASM 方法的指令
        AsmMethodCallGenerator.generateMethodCall(
            il,
            asmMethod,
            asmInfo, hierarchy,
            target,
            callbackVarIndex,
        )

        // HEAD handler 的返回值不参与目标方法结果，必须始终丢弃。
        if (Type.getReturnType(asmMethod.descriptor) != Type.VOID_TYPE) {
            AsmMethodCallGenerator.generatePopReturnValue(il, asmMethod)
        }

        // RETURN/TAIL 先应用，HEAD 新增的提前返回不会再次触发出口 handler。
        if (callbackVarIndex != null) {
            AsmMethodCallGenerator.generateCancellationReturn(il, callbackVarIndex, Type.getReturnType(target.desc))
        }

        // 在方法开头插入
        if (target.instructions.size() == 0) {
            target.instructions.add(il)
        } else {
            target.instructions.insertBefore(target.instructions.first, il)
        }

        return true
    }

    /**
     * 分配新的局部变量槽位。
     *
     * 该方法会避开目标方法参数、局部变量表以及已有变量访问指令，适合为 HEAD 注入创建 CallbackInfo 临时变量。
     *
     * @param target 目标方法
     * @param type 待分配局部变量的类型
     * @return 新局部变量的起始槽位
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    private fun allocateLocalVariable(
        target: MethodNode,
        type: Type,
    ): Int {
        val isStatic = (target.access and Opcodes.ACC_STATIC) != 0
        var varIndex = if (isStatic) 0 else 1

        // 计算参数占用的局部变量数量
        val paramTypes = Type.getArgumentTypes(target.desc)
        for (paramType in paramTypes) {
            varIndex += if (paramType.sort == Type.LONG || paramType.sort == Type.DOUBLE) 2 else 1
        }

        // 查找所有局部变量的最大索引
        for (localVar in target.localVariables) {
            val needsDoubleSlot = localVar.desc == "J" || localVar.desc == "D"
            val end = localVar.index + (if (needsDoubleSlot) 2 else 1)
            varIndex = maxOf(varIndex, end)
        }

        // 查找所有指令中的局部变量引用
        for (insn in target.instructions.toArray()) {
            if (insn is VarInsnNode) {
                val needsDoubleSlot =
                    when (insn.opcode) {
                        Opcodes.LLOAD, Opcodes.LSTORE, Opcodes.DLOAD, Opcodes.DSTORE -> true
                        else -> false
                    }
                val end = insn.`var` + (if (needsDoubleSlot) 2 else 1)
                varIndex = maxOf(varIndex, end)
            }
        }

        return varIndex
    }
}
