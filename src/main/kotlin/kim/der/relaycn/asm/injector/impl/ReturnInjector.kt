/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector.impl

import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.Local
import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.utils.transformer.ClassHierarchy
import kim.der.relaycn.asm.injector.AbstractAsmInjector
import kim.der.relaycn.asm.injector.util.AsmMethodCallGenerator
import kim.der.relaycn.asm.injector.util.LocalSlots
import kim.der.relaycn.asm.utils.transformer.InstructionUtil
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.*
import kim.der.relaycn.asm.data.MixinMethod
import kim.der.relaycn.asm.data.MixinAnnotations

/**
 * RETURN 注入器。
 *
 * 在目标方法的返回指令前插入 ASM 方法调用。默认处理全部返回点；当 [AsmInject.ordinal] 为非负数时，
 * 只处理对应序号的返回点。返回值方法会先把原始返回值保存到局部变量，以便 CallbackInfo 或 ASM 方法
 * 能够读取并替换返回结果。普通 RETURN handler 自身的返回值会被丢弃，目标方法结果只来自
 * [CallbackInfo.setReturnValue] 或保存的原始返回值。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
class ReturnInjector(
    method: MixinMethod,
    asmInfo: AsmInfo,
    hierarchy: ClassHierarchy,
) : AbstractAsmInjector(method, asmInfo, hierarchy) {
    /**
     * 在匹配的返回点前注入 ASM 调用。
     *
     * @param target 目标方法
     * @return 至少命中一个返回点并插入指令时返回 `true`
     * @throws RuntimeException 参数映射、返回值处理或字节码结构不合法时抛出
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    override fun inject(target: MethodNode): Boolean = injectCount(target) > 0

    /**
     * 执行与 [inject] 相同的插入，并返回实际插入的注入点数量。
     *
     * @param target 目标方法
     * @return 插入的注入点数；方法未声明 `@AsmInject` 或未命中返回点时为 0
     */
    override fun injectCount(target: MethodNode): Int {
        val injectAnnotation = asmMethod.getAnnotation(MixinAnnotations.ASM_INJECT) ?: return 0
        val instructions = target.instructions
        var injectionCount = 0

        // 检查是否需要 CallbackInfo
        val needsCallbackInfo = AsmMethodCallGenerator.needsCallbackInfo(asmMethod, hierarchy)

        // 查找所有 RETURN 指令
        val insns = instructions.toArray()
        // 先解析所有出口的局部变量作用域，再插入调用，避免每个出口都重建 ASM 指令索引。
        val insertions = if (injectAnnotation.ordinal < 0 && asmMethod.parameterCount > 0 &&
            insns.count { it is InsnNode && it.opcode in RETURN_OPS } > 1 &&
            asmMethod.parameterAnnotations.any { values -> values.any { it is Local } }
        ) {
            ArrayList<Pair<AbstractInsnNode, InsnList>>()
        } else {
            null
        }
        val returnType = Type.getReturnType(target.desc)
        // 所有出口都先写后读同类型临时值，可复用槽位；仅首个需要临时值的命中扫描一次。
        val temporaryStart by lazy(LazyThreadSafetyMode.NONE) { LocalSlots.nextFree(target) }

        var matchedOrdinal = 0
        try {
            for (insn in insns) {
                if (insn is InsnNode && insn.opcode in RETURN_OPS) {
                    val currentOrdinal = matchedOrdinal++
                    if (!matchesOrdinal(currentOrdinal, injectAnnotation.ordinal)) {
                        continue
                    }

                    val il = InsnList()

                    // 在 RETURN 之前，返回值已经在栈顶（如果是非 void）
                    // 先保存返回值到局部变量
                    var returnVarIndex: Int? = null
                    if (returnType != Type.VOID_TYPE) {
                        returnVarIndex = temporaryStart
                        when (returnType.sort) {
                            Type.BOOLEAN, Type.BYTE, Type.SHORT, Type.INT, Type.CHAR -> {
                                il.add(VarInsnNode(Opcodes.ISTORE, returnVarIndex))
                            }
                            Type.LONG -> {
                                il.add(VarInsnNode(Opcodes.LSTORE, returnVarIndex))
                            }
                            Type.FLOAT -> {
                                il.add(VarInsnNode(Opcodes.FSTORE, returnVarIndex))
                            }
                            Type.DOUBLE -> {
                                il.add(VarInsnNode(Opcodes.DSTORE, returnVarIndex))
                            }
                            else -> {
                                il.add(VarInsnNode(Opcodes.ASTORE, returnVarIndex))
                            }
                        }
                    }

                    // 创建 CallbackInfo 实例（如果需要）
                    var callbackVarIndex: Int? = null
                    if (needsCallbackInfo) {
                        AsmMethodCallGenerator.generateCallbackInfoCreation(il, asmMethod, hierarchy)
                        // 存储到局部变量（确保在 returnVarIndex 之后）
                        callbackVarIndex =
                            if (returnVarIndex != null) {
                                val returnVarSize = if (returnType.sort == Type.LONG || returnType.sort == Type.DOUBLE) 2 else 1
                                returnVarIndex + returnVarSize
                            } else {
                                temporaryStart
                            }
                        il.add(VarInsnNode(Opcodes.ASTORE, callbackVarIndex))

                        // 如果返回值不是 void，设置到 CallbackInfo
                        if (returnType != Type.VOID_TYPE && returnVarIndex != null) {
                            // 先加载 CallbackInfo 到栈
                            il.add(VarInsnNode(Opcodes.ALOAD, callbackVarIndex))
                            // 加载返回值（从 returnVarIndex）
                            InstructionUtil.loadParam(returnType, returnVarIndex).let { il.add(it) }
                            // 装箱（如果需要）
                            if (returnType.sort in
                                setOf(Type.BOOLEAN, Type.BYTE, Type.SHORT, Type.INT, Type.CHAR, Type.LONG, Type.FLOAT, Type.DOUBLE)
                            ) {
                                InstructionUtil.box(returnType)?.let { il.add(it) }
                            }
                            // 调用 CallbackInfo.setReturnValue（现在栈顶是装箱后的返回值，下面是 CallbackInfo）
                            il.add(
                                MethodInsnNode(
                                    Opcodes.INVOKEVIRTUAL,
                                    "kim/der/relaycn/asm/api/annotation/CallbackInfo",
                                    "setReturnValue",
                                    "(Ljava/lang/Object;)V",
                                    false,
                                ),
                            )
                        }
                    }

                    // 生成调用 ASM 方法的指令
                    AsmMethodCallGenerator.generateMethodCall(
                        il,
                        asmMethod,
                        asmInfo, hierarchy,
                        target,
                        callbackVarIndex,
                        localCaptureAnchor = insn,
                    )

                    // RETURN handler 的返回值不参与目标方法结果，目标返回值由 CallbackInfo 或原返回值恢复。
                    if (Type.getReturnType(asmMethod.descriptor) != Type.VOID_TYPE) {
                        AsmMethodCallGenerator.generatePopReturnValue(il, asmMethod)
                    }

                    // 如果使用 CallbackInfo 且有返回值，检查并应用修改后的返回值
                    if (needsCallbackInfo && callbackVarIndex != null && returnType != Type.VOID_TYPE && returnVarIndex != null) {
                        // 获取修改后的返回值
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
                        // CallbackInfo 已预置原始返回值；即使 handler 显式设置 null，也应按新值回写。
                        when (returnType.sort) {
                            Type.BOOLEAN -> {
                                il.add(TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Boolean"))
                                il.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Boolean", "booleanValue", "()Z", false))
                                il.add(VarInsnNode(Opcodes.ISTORE, returnVarIndex))
                            }
                            Type.BYTE -> {
                                il.add(TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Byte"))
                                il.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Byte", "byteValue", "()B", false))
                                il.add(VarInsnNode(Opcodes.ISTORE, returnVarIndex))
                            }
                            Type.SHORT -> {
                                il.add(TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Short"))
                                il.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Short", "shortValue", "()S", false))
                                il.add(VarInsnNode(Opcodes.ISTORE, returnVarIndex))
                            }
                            Type.INT -> {
                                il.add(TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Integer"))
                                il.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Integer", "intValue", "()I", false))
                                il.add(VarInsnNode(Opcodes.ISTORE, returnVarIndex))
                            }
                            Type.CHAR -> {
                                il.add(TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Character"))
                                il.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Character", "charValue", "()C", false))
                                il.add(VarInsnNode(Opcodes.ISTORE, returnVarIndex))
                            }
                            Type.LONG -> {
                                il.add(TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Long"))
                                il.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Long", "longValue", "()J", false))
                                il.add(VarInsnNode(Opcodes.LSTORE, returnVarIndex))
                            }
                            Type.FLOAT -> {
                                il.add(TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Float"))
                                il.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Float", "floatValue", "()F", false))
                                il.add(VarInsnNode(Opcodes.FSTORE, returnVarIndex))
                            }
                            Type.DOUBLE -> {
                                il.add(TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Double"))
                                il.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Double", "doubleValue", "()D", false))
                                il.add(VarInsnNode(Opcodes.DSTORE, returnVarIndex))
                            }
                            else -> {
                                il.add(TypeInsnNode(Opcodes.CHECKCAST, returnType.internalName))
                                il.add(VarInsnNode(Opcodes.ASTORE, returnVarIndex))
                            }
                        }
                        // 加载修改后的返回值（或原始值）
                        InstructionUtil.loadParam(returnType, returnVarIndex).let { il.add(it) }
                    } else if (returnType != Type.VOID_TYPE && returnVarIndex != null) {
                        // 如果没有使用 CallbackInfo，重新加载原始返回值
                        InstructionUtil.loadParam(returnType, returnVarIndex).let { il.add(it) }
                    }

                    if (insertions != null) {
                        insertions.add(insn to il)
                    } else {
                        instructions.insertBefore(insn, il)
                    }
                    injectionCount++
                }
            }
        } finally {
            // 直接调用注入器时，后续出口失败仍保留此前已成功生成的改写。
            insertions?.forEach { (anchor, addition) -> instructions.insertBefore(anchor, addition) }
        }
        return injectionCount
    }

    private fun matchesOrdinal(
        currentOrdinal: Int,
        requestedOrdinal: Int,
    ): Boolean = requestedOrdinal < 0 || currentOrdinal == requestedOrdinal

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
