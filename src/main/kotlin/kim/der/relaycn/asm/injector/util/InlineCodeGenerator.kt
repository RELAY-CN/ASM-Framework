/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector.util

import kim.der.relaycn.asm.api.annotation.Copy
import kim.der.relaycn.asm.api.annotation.Shadow
import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.utils.transformer.ClassHierarchy
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.*
import kim.der.relaycn.asm.data.MixinMethod
import kim.der.relaycn.asm.data.MixinAnnotations

/**
 * 内联代码生成器
 * 将 ASM 方法的字节码直接内联到目标方法中
 *
 * @author Dr (dr@der.kim)
 */
object InlineCodeGenerator {
    /**
     * 一次 inline 生成结果。
     *
     * try/catch block 的 label 必须和实际插入的指令副本同源；RETURN 注入可能复制多份指令，
     * 因此不能只把异常表挂到原始指令上复用。
     */
    data class InlineCode(
        /**
         * 已适配到目标方法槽位的指令副本。
         */
        val instructions: InsnList,
        /**
         * 与 [instructions] 同源的 try/catch 表；label 必须指向本份指令副本。
         */
        val tryCatchBlocks: List<TryCatchBlockNode>,
    ) {
        /**
         * 深拷贝当前内联结果。
         *
         * RETURN 等多锚点注入可能把同一份 handler 字节码插入多次；每次插入都需要独立的
         * 指令与 try/catch label 映射，避免多个插入点共享同一组 LabelNode。
         *
         * @return 与当前结果语义等价、但 label/指令节点互不共享的新副本
         *
         * @author Dr (dr@der.kim)
         * @date 2026-07-09
         */
        fun deepCopy(): InlineCode {
            val labelMap = mutableMapOf<LabelNode, LabelNode>()
            instructions.toArray().filterIsInstance<LabelNode>().forEach { label ->
                labelMap[label] = LabelNode()
            }
            tryCatchBlocks.forEach { tryCatch ->
                labelMap.getOrPut(tryCatch.start) { LabelNode() }
                labelMap.getOrPut(tryCatch.end) { LabelNode() }
                tryCatch.handler?.let { labelMap.getOrPut(it) { LabelNode() } }
            }

            val clonedInstructions = InsnList()
            for (insn in instructions) {
                clonedInstructions.add(insn.clone(labelMap))
            }

            return InlineCode(
                instructions = clonedInstructions,
                tryCatchBlocks = cloneTryCatchBlocks(tryCatchBlocks, labelMap),
            )
        }
    }

    /**
     * 提取并内联 ASM 方法的字节码
     *
     * 直接调用时用 [asmInfo] 的 classfile 来源解析参数类型。跨加载器转换应使用
     * [kim.der.relaycn.asm.transformer.AsmProcessor]，由目标类提供依赖和实际插入位置。
     *
     * @param target 目标方法节点
     * @param asmMethod ASM 方法
     * @param asmInfo ASM 信息
     * @param targetClassName 目标类名（内部名称，如 "com/example/MyClass"）
     * @param copyMethodNames 同一 ASM 类内 @Copy 方法复制到目标类后的方法名映射
     * @return 内联后的指令列表
     */
    fun inlineMethodCode(
        target: MethodNode,
        asmMethod: MixinMethod,
        asmInfo: AsmInfo,
        targetClassName: String,
        copyMethodNames: Map<String, String> = emptyMap(),
    ): InlineCode = inlineMethodCode(
        target, asmMethod, asmInfo, targetClassName, copyMethodNames,
        ClassHierarchy(asmInfo.asmClass.source, asmInfo.targetClassNode), checkExit = false,
    )

    /** 试注入和真实注入均使用转换入口提供的目标类型视图。 */
    internal fun inlineMethodCode(
        target: MethodNode,
        asmMethod: MixinMethod,
        asmInfo: AsmInfo,
        targetClassName: String,
        copyMethodNames: Map<String, String>,
        hierarchy: ClassHierarchy,
        checkExit: Boolean,
    ): InlineCode {
        // 获取 ASM 方法的字节码
        val asmMethodNode =
            extractAsmMethodNode(asmInfo, asmMethod)
                ?: throw IllegalStateException("Cannot extract method ${asmMethod.name} from asm class ${asmInfo.asmClass.name}")

        // copyMethodNode 已返回独立副本，只有多锚点插入时才需要再次复制。
        val il = asmMethodNode.instructions

        // 调整局部变量索引和参数映射
        adjustLocalVariables(asmMethodNode, target, asmInfo, hierarchy, checkExit)

        // 转换目标字段以及 Shadow/Copy 方法引用
        transformMemberReferences(il, asmInfo, targetClassName, copyMethodNames)
        normalizeInlineReturns(il)
        val blocks = asmMethodNode.tryCatchBlocks
        if (HandlerInstances.needsSelfRemap(asmMethodNode, target, asmInfo.asmClass)) {
            // 分析时保留异常入口，临时补齐正常出口，避免把临时返回指令写入目标方法。
            val body = MethodNode(target.access, target.name, target.desc, null, null)
            body.instructions = il
            body.tryCatchBlocks.addAll(blocks)
            val exits = appendSyntheticReturnForAnalysis(il, Type.getReturnType(target.desc))
            try {
                HandlerInstances.remapSelfCalls(body, asmInfo.asmClass.internalName)
            } finally {
                exits.forEach { il.remove(it) }
            }
        }

        return InlineCode(il, blocks)
    }

    private fun cloneTryCatchBlocks(
        tryCatchBlocks: List<TryCatchBlockNode>,
        labelMap: Map<LabelNode, LabelNode>,
    ): List<TryCatchBlockNode> =
        tryCatchBlocks.map { tryCatch ->
            TryCatchBlockNode(
                labelMap.getValue(tryCatch.start),
                labelMap.getValue(tryCatch.end),
                tryCatch.handler?.let { labelMap.getValue(it) },
                tryCatch.type,
            ).also { copy ->
                // ASM 写回时会按异常表顺序修改 typeRef，多个 RETURN 不能共享注解节点。
                copy.visibleTypeAnnotations = tryCatch.visibleTypeAnnotations?.map(::copyTypeAnnotation)
                copy.invisibleTypeAnnotations = tryCatch.invisibleTypeAnnotations?.map(::copyTypeAnnotation)
            }
        }

    private fun copyTypeAnnotation(source: TypeAnnotationNode): TypeAnnotationNode =
        TypeAnnotationNode(source.typeRef, source.typePath, source.desc).also { source.accept(it) }

    /**
     * inline handler 的 return 只表示 handler 结束，不能变成目标方法 return。
     */
    private fun normalizeInlineReturns(il: InsnList) {
        val returnInsns = il.toArray().filterIsInstance<InsnNode>().filter { it.opcode in RETURN_OPS }
        if (returnInsns.isEmpty()) {
            return
        }

        val endLabel = LabelNode()
        for (returnInsn in returnInsns) {
            val replacement = InsnList()
            when (returnInsn.opcode) {
                Opcodes.IRETURN, Opcodes.FRETURN, Opcodes.ARETURN -> replacement.add(InsnNode(Opcodes.POP))
                Opcodes.LRETURN, Opcodes.DRETURN -> replacement.add(InsnNode(Opcodes.POP2))
            }
            replacement.add(JumpInsnNode(Opcodes.GOTO, endLabel))
            il.insertBefore(returnInsn, replacement)
            il.remove(returnInsn)
        }
        il.add(endLabel)
    }

    /**
     * 从 ASM 类中提取方法节点
     */
    private fun extractAsmMethodNode(
        asmInfo: AsmInfo,
        asmMethod: MixinMethod,
    ): MethodNode? =
        asmInfo.asmClass.copyMethodNode(asmMethod.name, asmMethod.descriptor)

    private class Parameter(val index: Int, val slot: Int, val sourceType: Type, val targetType: Type) {
        private var readable = sourceType == targetType

        fun accepts(opcode: Int, hierarchy: ClassHierarchy): Boolean {
            if (opcode == sourceType.getOpcode(Opcodes.ILOAD)) {
                if (!readable) readable = hierarchy.isAssignableFrom(sourceType, targetType)
                return readable
            }
            // STORE 和 IINC 写回目标形参，即使同一槽的只读访问通过，也必须重新检查。
            if (sourceType != targetType) return false
            return if (opcode == Opcodes.IINC) sourceType.getOpcode(Opcodes.ILOAD) == Opcodes.ILOAD
                else opcode == sourceType.getOpcode(Opcodes.ISTORE)
        }
    }

    /** 仅绑定实际访问的参数。读可以放宽到父类型，写回共享槽时必须保持目标的声明类型。 */
    private fun adjustLocalVariables(
        source: MethodNode,
        target: MethodNode,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
        checkExit: Boolean,
    ) {
        val il = source.instructions
        val sourceParamTypes = Type.getArgumentTypes(source.desc)
        val targetParamTypes = Type.getArgumentTypes(target.desc)

        val sourceIsStatic = (source.access and Opcodes.ACC_STATIC) != 0
        val targetIsStatic = (target.access and Opcodes.ACC_STATIC) != 0
        val sourceParamSlots = sourceParamTypes.sumOf { it.size } + if (sourceIsStatic) 0 else 1
        val parameters = arrayOfNulls<Parameter>(sourceParamSlots)
        LocalSlots.forEachArgument(source, target, sourceParamTypes, targetParamTypes) { index, from, to ->
            parameters[from] = Parameter(index, to, sourceParamTypes[index], targetParamTypes[index])
        }
        // 参数之后可能还有目标局部变量或前置 Mixin 的入口快照。只有临时变量才需要扫描目标。
        val temporaryStart by lazy(LazyThreadSafetyMode.NONE) { LocalSlots.nextFree(target) }
        for (insn in il) {
            val index = when (insn) {
                is VarInsnNode -> insn.`var`
                is IincInsnNode -> insn.`var`
                else -> continue
            }
            if (!sourceIsStatic && index == 0) {
                if (!targetIsStatic && insn.opcode == Opcodes.ALOAD) continue
                val singleton = HandlerInstances.singletonField(asmInfo.asmClass)
                if (singleton == null || insn.opcode != Opcodes.ALOAD) {
                    throw ParameterBindingException(
                        "Cannot bind inline this of ${source.name}${source.desc} to ${target.name}${target.desc}",
                    )
                }
                il[insn] = FieldInsnNode(Opcodes.GETSTATIC, asmInfo.asmClass.internalName, singleton.name, singleton.descriptor)
                continue
            }

            val slot: Int
            if (index < sourceParamSlots) {
                val parameter = parameters[index] ?: throw ParameterBindingException(
                    "No target parameter for inline slot $index in ${target.name}${target.desc}",
                )
                if (!parameter.accepts(insn.opcode, hierarchy)) {
                    throw ParameterBindingException(
                        "Cannot bind inline parameter #${parameter.index} (${parameter.sourceType}) of ${source.name}${source.desc} " +
                            "to ${target.name}${target.desc} (${parameter.targetType}), opcode=${insn.opcode}",
                    )
                }
                slot = parameter.slot
                // HEAD 直接读取入口参数。出口处的目标代码可能已将参数槽复用。
                if (checkExit && insn.opcode in Opcodes.ILOAD..Opcodes.ALOAD) {
                    il[insn] = ParameterBindingValidator.Load(parameter.targetType, slot)
                    continue
                }
                if (checkExit && insn is IincInsnNode) {
                    il[insn] = ParameterBindingValidator.Increment(slot, insn.incr)
                    continue
                }
            } else {
                slot = temporaryStart + (index - sourceParamSlots)
                if (slot + LocalSlots.width(insn.opcode) > 65535) {
                    throw ParameterBindingException("No local slot for inline temporary in ${target.name}${target.desc}")
                }
            }
            when (insn) {
                is VarInsnNode -> insn.`var` = slot
                is IincInsnNode -> insn.`var` = slot
            }
        }
    }

    private fun appendSyntheticReturnForAnalysis(
        il: InsnList,
        returnType: Type,
    ): List<AbstractInsnNode> {
        val nodes =
            when (returnType.sort) {
                Type.VOID -> listOf(InsnNode(Opcodes.RETURN))
                Type.LONG -> listOf(InsnNode(Opcodes.LCONST_0), InsnNode(Opcodes.LRETURN))
                Type.FLOAT -> listOf(InsnNode(Opcodes.FCONST_0), InsnNode(Opcodes.FRETURN))
                Type.DOUBLE -> listOf(InsnNode(Opcodes.DCONST_0), InsnNode(Opcodes.DRETURN))
                Type.BOOLEAN, Type.BYTE, Type.SHORT, Type.INT, Type.CHAR ->
                    listOf(InsnNode(Opcodes.ICONST_0), InsnNode(Opcodes.IRETURN))
                else -> listOf(InsnNode(Opcodes.ACONST_NULL), InsnNode(Opcodes.ARETURN))
            }

        nodes.forEach { il.add(it) }
        return nodes
    }

    /**
     * 将 AddField/Shadow 字段和 Shadow/Copy 方法引用改写到目标类。
     */
    private fun transformMemberReferences(
        il: InsnList,
        asmInfo: AsmInfo,
        targetClassName: String,
        copyMethodNames: Map<String, String>,
    ) {
        val asmClassName = asmInfo.asmClass.type.internalName

        MixinFieldReferences.remap(il, asmInfo.asmClass, targetClassName)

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
        val insns = il.toArray()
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

