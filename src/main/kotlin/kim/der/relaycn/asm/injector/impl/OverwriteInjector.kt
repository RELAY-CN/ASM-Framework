/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector.impl

import kim.der.relaycn.asm.api.annotation.Copy
import kim.der.relaycn.asm.api.annotation.Shadow
import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.utils.transformer.ClassHierarchy
import kim.der.relaycn.asm.utils.transformer.InstructionUtil
import kim.der.relaycn.asm.injector.AbstractAsmInjector
import kim.der.relaycn.asm.injector.util.HandlerInstances
import kim.der.relaycn.asm.injector.util.LocalSlots
import kim.der.relaycn.asm.injector.util.MixinFieldReferences
import kim.der.relaycn.asm.injector.util.MixinMemberNames
import kim.der.relaycn.asm.injector.util.installMethodBody
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.*
import kim.der.relaycn.asm.data.MixinMethod
import kim.der.relaycn.asm.data.MixinAnnotations

/**
 * Overwrite 注入器。
 *
 * 从 ASM 类字节码中提取当前 ASM 方法体，清空目标方法后复制方法体、异常处理和局部变量信息。
 * 复制完成后会适配参数/返回值差异，并重写 Shadow/Copy 引用到目标类。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
class OverwriteInjector(
    method: MixinMethod,
    asmInfo: AsmInfo,
    hierarchy: ClassHierarchy,
    private val copyMethodNames: Map<String, String> = emptyMap(),
) : AbstractAsmInjector(method, asmInfo, hierarchy) {
    /**
     * 用 ASM 方法体覆盖目标方法。
     *
     * @param target 目标方法
     * @return 覆盖成功时返回 `true`
     * @throws IllegalStateException 无法提取 ASM 方法体，或返回/参数适配不受支持时抛出
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    override fun inject(target: MethodNode): Boolean {
        // 获取 ASM 方法的字节码
        val asmMethodNode = extractAsmMethodNode()

        if (asmMethodNode == null) {
            throw IllegalStateException("Cannot extract method ${asmMethod.name} from asm class ${asmInfo.asmClass.name}")
        }

        // 移除 abstract 和 native 修饰符（如果目标方法是抽象的或 native 的）
        // 因为我们要提供具体实现，所以不能是抽象的或 native 的
        target.access = target.access and Opcodes.ACC_ABSTRACT.inv() and Opcodes.ACC_NATIVE.inv()

        // 只替换 Code 属性，方法声明中的参数名和修饰符仍属于原目标。
        installMethodBody(asmMethodNode, target)

        // 适配参数和返回值
        adaptMethodSignature(asmMethodNode, target)

        // 转换目标字段以及 Shadow/Copy 方法引用
        val targetClassName = (asmInfo.targetClassName ?: asmInfo.targets.firstOrNull())?.replace('.', '/')
        if (targetClassName != null) {
            transformMemberReferences(target, targetClassName)
        }
        if (HandlerInstances.needsSelfRemap(asmMethodNode, target, asmInfo.asmClass)) {
            HandlerInstances.remapSelfCalls(target, asmInfo.asmClass.internalName)
        }

        // 重新计算 maxLocals，确保包含所有使用的局部变量
        recalculateMaxLocals(target)

        return true
    }

    /**
     * 从类字节码中提取方法节点
     */
    private fun extractAsmMethodNode(): MethodNode? =
        asmInfo.asmClass.copyMethodNode(asmMethod.name, asmMethod.descriptor)

    /**
     * 计算参数占用的局部变量槽数
     * 使用 Type.getSize() 来准确计算，与 ASM 框架保持一致
     */
    private fun calculateParamSlots(method: MethodNode): Int {
        val isStatic = (method.access and Opcodes.ACC_STATIC) != 0
        var slots = if (isStatic) 0 else 1

        val paramTypes = Type.getArgumentTypes(method.desc)
        for (paramType in paramTypes) {
            slots += paramType.size // 使用 getSize() 方法，long/double 返回 2，其他返回 1
        }

        return slots
    }

    /**
     * 适配方法签名
     */
    private fun adaptMethodSignature(
        source: MethodNode,
        target: MethodNode,
    ) {
        val sourceParamTypes = Type.getArgumentTypes(source.desc)
        val targetParamTypes = Type.getArgumentTypes(target.desc)
        val sourceReturnType = Type.getReturnType(source.desc)
        val targetReturnType = Type.getReturnType(target.desc)

        val sourceIsStatic = (source.access and Opcodes.ACC_STATIC) != 0
        val targetIsStatic = (target.access and Opcodes.ACC_STATIC) != 0

        if (InstructionUtil.needsReturnAdaptation(sourceReturnType, targetReturnType, hierarchy)) {
            adaptReturnInstructions(target, sourceReturnType, targetReturnType)
        }

        // 如果参数类型不同，或者静态/实例状态不同，需要适配参数加载指令
        // 注意：即使参数类型相同，如果一个是实例方法一个是静态方法，也需要调整局部变量索引
        if (!sourceParamTypes.contentEquals(targetParamTypes) || sourceIsStatic != targetIsStatic) {
            adaptParameterInstructions(target, source, sourceParamTypes, targetParamTypes)
        }
    }

    /**
     * 适配返回指令
     */
    private fun adaptReturnInstructions(
        target: MethodNode,
        sourceReturnType: Type,
        targetReturnType: Type,
    ) {
        if (!isReturnAdaptationSupported(sourceReturnType, targetReturnType)) {
            throw IllegalStateException("Cannot adapt return type from $sourceReturnType to $targetReturnType")
        }

        val instructions = target.instructions
        val insns = instructions.toArray()

        for ((insnIndex, insn) in insns.withIndex()) {
            if (insn is InsnNode && insn.opcode in RETURN_OPS) {
                val opcode = insn.opcode
                val sourceOpcode = getReturnOpcode(sourceReturnType)
                val targetOpcode = getReturnOpcode(targetReturnType)

                if (opcode == sourceOpcode) {
                    val il = InsnList()
                    instructions.remove(insn)

                    if (targetReturnType == Type.VOID_TYPE) {
                        il.add(InsnNode(if (sourceReturnType.size == 2) Opcodes.POP2 else Opcodes.POP))
                        il.add(InsnNode(Opcodes.RETURN))
                    } else if (sourceReturnType == Type.VOID_TYPE) {
                        target.maxStack = maxOf(target.maxStack, targetReturnType.size)
                        loadDefaultValue(il, targetReturnType)
                        il.add(InsnNode(targetOpcode))
                    } else {
                        il.add(TypeInsnNode(Opcodes.CHECKCAST, targetReturnType.internalName))
                        il.add(InsnNode(targetOpcode))
                    }

                    if (insnIndex >= 0 && insnIndex + 1 < insns.size) {
                        instructions.insertBefore(insns[insnIndex + 1], il)
                    } else {
                        instructions.add(il)
                    }
                }
            }
        }
    }

    private fun isReturnAdaptationSupported(
        sourceReturnType: Type,
        targetReturnType: Type,
    ): Boolean {
        if (sourceReturnType == targetReturnType) return true
        if (targetReturnType == Type.VOID_TYPE) return true
        if (sourceReturnType == Type.VOID_TYPE) return isDefaultReturnSupported(targetReturnType)
        return sourceReturnType.sort >= Type.ARRAY && targetReturnType.sort >= Type.ARRAY
    }

    private fun isDefaultReturnSupported(type: Type): Boolean =
        when (type.sort) {
            Type.BOOLEAN,
            Type.BYTE,
            Type.SHORT,
            Type.INT,
            Type.LONG,
            Type.FLOAT,
            Type.DOUBLE,
            Type.CHAR,
            Type.OBJECT,
            Type.ARRAY -> true
            else -> false
        }
    /**
     * 适配参数指令
     * 调整所有局部变量索引以匹配目标方法的参数布局
     */
    private fun adaptParameterInstructions(
        target: MethodNode,
        source: MethodNode,
        sourceParamTypes: Array<Type>,
        targetParamTypes: Array<Type>,
    ) {
        val sourceIsStatic = (source.access and Opcodes.ACC_STATIC) != 0
        val targetIsStatic = (target.access and Opcodes.ACC_STATIC) != 0

        // 计算源方法和目标方法的参数占用的局部变量数
        val sourceParamSlots = calculateParamSlots(source)
        val targetParamSlots = calculateParamSlots(target)

        // 计算参数差异
        val paramDiff = targetParamSlots - sourceParamSlots

        // 构建完整的索引映射（包括参数区域和非参数区域）
        val indexMap = LocalSlots.parameterMap(source, target, sourceParamTypes, targetParamTypes)

        // 遍历所有指令，调整局部变量索引
        val instructions = target.instructions
        val insns = instructions.toArray()
        val toRemove = mutableListOf<AbstractInsnNode>()
        val toInsert = mutableMapOf<AbstractInsnNode, AbstractInsnNode>() // 要插入的指令

        // 第一遍：调整所有局部变量索引
        for (insn in insns) {
            val oldIndex: Int
            val isThisParam: Boolean

            when (insn) {
                is VarInsnNode -> {
                    oldIndex = insn.`var`
                    isThisParam = !sourceIsStatic && targetIsStatic && oldIndex == 0

                    // 如果源方法是实例方法而目标方法是静态方法，且访问的是 this（索引 0），需要处理
                    if (isThisParam) {
                        // 标记需要移除的指令
                        when (insn.opcode) {
                            Opcodes.ALOAD -> {
                                if (isKotlinObject()) {
                                    val instanceType = asmInfo.asmClass.type
                                    instructions[insn] =
                                        FieldInsnNode(
                                            Opcodes.GETSTATIC,
                                            instanceType.internalName,
                                            "INSTANCE",
                                            "L${instanceType.internalName};",
                                        )
                                } else {
                                    // 如果是加载指令（aload_0），移除它
                                    // 注意：这可能会导致栈不平衡，但 this 在静态方法中不应该被使用
                                    toRemove.add(insn)
                                }
                            }
                            Opcodes.ASTORE -> {
                                // 如果是存储指令（astore_0），移除它并用 POP 替换
                                toRemove.add(insn)
                                toInsert[insn] = InsnNode(Opcodes.POP)
                            }
                            Opcodes.ILOAD, Opcodes.LLOAD, Opcodes.FLOAD, Opcodes.DLOAD -> {
                                // 其他加载指令不应该出现在 this 上，移除它
                                toRemove.add(insn)
                            }
                            Opcodes.ISTORE, Opcodes.LSTORE, Opcodes.FSTORE, Opcodes.DSTORE -> {
                                // 其他存储指令不应该出现在 this 上，移除它并用相应的 POP 替换
                                toRemove.add(insn)
                                val popOpcode =
                                    when (insn.opcode) {
                                        Opcodes.LSTORE, Opcodes.DSTORE -> Opcodes.POP2
                                        else -> Opcodes.POP
                                    }
                                toInsert[insn] = InsnNode(popOpcode)
                            }
                        }
                        // 注意：这里不 continue，因为我们已经标记了要移除的指令
                        // 但为了安全，我们仍然需要确保索引调整逻辑不会处理这个指令
                        continue
                    }
                }
                is IincInsnNode -> {
                    oldIndex = insn.`var`
                    isThisParam = !sourceIsStatic && targetIsStatic && oldIndex == 0

                    // 如果是对 this 参数的自增操作，移除它（this 不应该被修改）
                    if (isThisParam) {
                        toRemove.add(insn)
                        continue
                    }
                }
                else -> continue
            }

            // 计算新索引
            val newIndex =
                if (oldIndex < sourceParamSlots) {
                    // 参数区域：使用映射表
                    val mapped = indexMap[oldIndex]
                    if (mapped == null) {
                        // 源方法实际读取了目标没有提供的参数，不能生成有效的方法体。
                        throw IllegalStateException(
                            "Local variable index $oldIndex not found in parameter index map. " +
                                "Source is static: $sourceIsStatic, Target is static: $targetIsStatic, " +
                                "Source param slots: $sourceParamSlots, Target param slots: $targetParamSlots",
                        )
                    }
                    mapped
                } else {
                    // 非参数区域：加上参数差异
                    val adjusted = oldIndex + paramDiff
                    // 确保索引在有效范围内
                    if (adjusted >= 0 && adjusted < 65535) {
                        adjusted
                    } else {
                        // 如果调整后的索引无效，这是一个严重错误
                        throw IllegalStateException(
                            "Invalid local variable index adjustment: old=$oldIndex, paramDiff=$paramDiff, adjusted=$adjusted",
                        )
                    }
                }

            // 更新索引（必须更新，确保所有指令的索引都一致）
            if (newIndex >= 0 && newIndex < 65535) {
                when (insn) {
                    is VarInsnNode -> insn.`var` = newIndex
                    is IincInsnNode -> insn.`var` = newIndex
                }
            } else {
                // 如果新索引无效，这是一个严重错误
                throw IllegalStateException("Invalid local variable index: $newIndex (old: $oldIndex, paramDiff: $paramDiff)")
            }
        }

        // 第二遍：插入 POP 指令（在移除之前）
        for ((insn, popInsn) in toInsert) {
            instructions.insert(insn, popInsn)
        }

        // 第三遍：移除标记的指令
        for (insn in toRemove) {
            instructions.remove(insn)
        }
    }

    /**
     * 获取返回操作码
     */
    private fun getReturnOpcode(returnType: Type): Int =
        when (returnType.sort) {
            Type.VOID -> Opcodes.RETURN
            Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT -> Opcodes.IRETURN
            Type.LONG -> Opcodes.LRETURN
            Type.FLOAT -> Opcodes.FRETURN
            Type.DOUBLE -> Opcodes.DRETURN
            else -> Opcodes.ARETURN
        }

    /**
     * 加载默认值
     */
    private fun loadDefaultValue(
        il: InsnList,
        type: Type,
    ) {
        when (type.sort) {
            Type.BOOLEAN, Type.BYTE, Type.SHORT, Type.INT, Type.CHAR -> {
                il.add(InsnNode(Opcodes.ICONST_0))
            }
            Type.LONG -> {
                il.add(InsnNode(Opcodes.LCONST_0))
            }
            Type.FLOAT -> {
                il.add(InsnNode(Opcodes.FCONST_0))
            }
            Type.DOUBLE -> {
                il.add(InsnNode(Opcodes.DCONST_0))
            }
            else -> {
                il.add(InsnNode(Opcodes.ACONST_NULL))
            }
        }
    }

    /**
     * 重新计算 maxLocals
     * 确保包含所有使用的局部变量索引
     */
    private fun recalculateMaxLocals(target: MethodNode) {
        val isStatic = (target.access and Opcodes.ACC_STATIC) != 0
        var maxIndex = if (isStatic) 0 else 1

        // 计算参数占用的局部变量数（使用 getSize() 方法）
        val paramTypes = Type.getArgumentTypes(target.desc)
        for (paramType in paramTypes) {
            maxIndex += paramType.size
        }

        // 遍历所有局部变量表项，找出最大的索引
        for (localVar in target.localVariables) {
            // 使用 Type 来准确判断大小
            val varType =
                try {
                    Type.getType(localVar.desc)
                } catch (e: Exception) {
                    // 如果描述符无效，假设是单槽
                    null
                }
            val varSize = varType?.size ?: 1
            val endIndex = localVar.index + varSize
            // 确保索引在有效范围内
            if (endIndex < 65535) {
                maxIndex = maxOf(maxIndex, endIndex)
            }
        }

        // 遍历所有指令，找出使用的最大局部变量索引
        for (insn in target.instructions.toArray()) {
            if (insn is VarInsnNode) {
                val needsDoubleSlot =
                    when (insn.opcode) {
                        Opcodes.LLOAD, Opcodes.LSTORE, Opcodes.DLOAD, Opcodes.DSTORE -> true
                        else -> false
                    }
                val endIndex = insn.`var` + (if (needsDoubleSlot) 2 else 1)
                // 确保索引在有效范围内
                if (endIndex < 65535) {
                    maxIndex = maxOf(maxIndex, endIndex)
                }
            }
        }

        // 确保 maxLocals 至少为 1（即使是静态方法也可能有局部变量）
        // 并且不超过有效范围
        target.maxLocals = maxOf(1, minOf(maxIndex, 65535))
    }

    /**
     * 将 AddField/Shadow 字段和 Shadow/Copy 方法引用改写到目标类。
     */
    private fun transformMemberReferences(
        target: MethodNode,
        targetClassName: String,
    ) {
        val asmClassName = asmInfo.asmClass.type.internalName

        MixinFieldReferences.remap(target.instructions, asmInfo.asmClass, targetClassName)

        // 构建 Shadow 方法映射：ASM 方法签名 -> 目标方法名
        val shadowMethodMap = mutableMapOf<String, String>()
        val shadowMethodNames = mutableSetOf<String>()
        // 构建 Copy 方法映射：ASM 方法名 -> 目标方法名（通过 @Copy 复制的方法）
        val copyMethodMap = mutableMapOf<String, String>()

        for (method in asmInfo.asmClass.methods) {
            val shadowAnnotation = method.getAnnotation(MixinAnnotations.SHADOW)
            if (shadowAnnotation != null) {
                val methodName = method.name
                val methodDesc = method.descriptor
                val targetMethodName = MixinMemberNames.shadowTargetName(shadowAnnotation.method, methodName)

                shadowMethodMap["$methodName$methodDesc"] = targetMethodName
                shadowMethodNames.add(methodName)
            }

            // 检查是否是 @Copy 方法
            val copyAnnotation = method.getAnnotation(MixinAnnotations.COPY)
            if (copyAnnotation != null) {
                val methodName = method.name
                val methodDesc = method.descriptor

                // 确定目标方法名
                val targetMethodName =
                    copyMethodNames["$methodName$methodDesc"]
                        ?: if (copyAnnotation.method.isEmpty()) {
                            // 如果 method 为空，使用 ASM 方法名
                            methodName
                        } else {
                            // 解析方法签名
                            val (name, _) = parseMethodSignature(copyAnnotation.method)
                            name
                        }

                // 使用方法名和描述符作为键，确保唯一性
                copyMethodMap["$methodName$methodDesc"] = targetMethodName
            }
        }

        // 字段引用已统一处理，继续改写 Shadow/Copy 方法调用。
        val instructions = target.instructions
        val insns = instructions.toArray()
        for (insn in insns) {
            when (insn) {
                is MethodInsnNode -> {
                    // 如果是调用 ASM 类的方法
                    if (insn.owner == asmClassName) {
                        // 检查是否是 Shadow 方法
                        val shadowMethodKey = "${insn.name}${insn.desc}"
                        if (shadowMethodMap.containsKey(shadowMethodKey)) {
                            val targetMethodName = shadowMethodMap[shadowMethodKey]!!
                            insn.owner = targetClassName
                            insn.name = targetMethodName
                        } else if (shadowMethodNames.contains(insn.name)) {
                            throw IllegalStateException(
                                "Shadow method call ${insn.name}${insn.desc} does not match declared shadow method signature",
                            )
                        }
                        // 检查是否是 @Copy 方法（通过方法名和描述符匹配）
                        else {
                            val methodKey = "${insn.name}${insn.desc}"
                            if (copyMethodMap.containsKey(methodKey)) {
                                val targetMethodName = copyMethodMap[methodKey]!!
                                // 将调用转换为目标类方法
                                insn.owner = targetClassName
                                insn.name = targetMethodName
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 解析方法签名
     * 格式: methodName(Ljava/lang/String;)V 或 methodName
     */
    private fun parseMethodSignature(signature: String): Pair<String, String> {
        if (signature.isEmpty()) {
            return Pair("", "")
        }

        val parenIndex = signature.indexOf('(')
        return if (parenIndex > 0) {
            val methodName = signature.substring(0, parenIndex)
            val desc = signature.substring(parenIndex)
            Pair(methodName, desc)
        } else {
            Pair(signature, "")
        }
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

