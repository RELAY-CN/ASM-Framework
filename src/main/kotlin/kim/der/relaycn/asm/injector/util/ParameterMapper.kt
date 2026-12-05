/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector.util

import kim.der.relaycn.asm.api.annotation.AllArguments
import kim.der.relaycn.asm.api.annotation.Argument
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.FieldValue
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Local
import kim.der.relaycn.asm.api.annotation.Origin
import kim.der.relaycn.asm.api.annotation.This
import kim.der.relaycn.asm.api.annotation.Thrown
import kim.der.relaycn.asm.utils.transformer.InstructionUtil
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.FieldNode
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.LocalVariableNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TypeInsnNode
import org.objectweb.asm.tree.VarInsnNode
import java.lang.reflect.Method

/**
 * 参数映射工具。
 *
 * 用于在生成 ASM 方法调用指令时，把目标方法的局部变量槽位映射到 ASM 方法参数。
 * 未标注参数按声明顺序匹配；[Argument]、[This]、[AllArguments]、[Thrown]、[Origin]、[FieldValue] 显式选择来源，
 * 不消耗顺序游标。调用点参数与目标参数分别计数，异常出口从注入器保存的槽位读取。
 * 普通注入的推荐顺序是：可选 [CallbackInfo] → 可选目标 `this` → 目标方法参数前缀 → 可选 [Local]。
 * 若把 [CallbackInfo] 放在末尾，框架不会自动纠正，后续参数映射会失败。
 * handler 参数显式标记 [Local] 时，会从调用方提供的局部变量捕获上下文读取当前注入点可见的槽位值。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
object ParameterMapper {
    /**
     * 生成加载参数的指令。
     *
     * 该方法会向 [il] 追加 `load` 指令；若 ASM 方法参数无法映射到目标方法参数，会抛出异常而不是静默跳过。
     *
     * @param il 指令列表
     * @param targetMethod 目标方法
     * @param asmMethod ASM 方法
     * @param skipCallbackInfo 是否跳过 CallbackInfo 参数
     * @param targetClassName 目标类名（用于传递 this 参数）
     * @param localCaptureContext 局部变量捕获锚点；存在 [Local] 参数时必须提供
     * @throws IllegalStateException ASM 方法参数无法映射到目标方法参数时抛出
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun loadParameters(
        il: InsnList,
        targetMethod: MethodNode,
        asmMethod: Method,
        skipCallbackInfo: Boolean = true,
        targetClassName: String? = null,
        localCaptureContext: LocalCaptureContext? = null,
    ) = loadParameters(
        il, targetMethod, asmMethod, skipCallbackInfo, targetClassName, localCaptureContext, BindingContext(),
    )

    /**
     * 按绑定上下文生成参数读取指令，统一普通注入、调用点和异常出口的顺序映射。
     *
     * 显式绑定不推进未标注参数的游标；生成的显式 load 由转换上下文按真实插入位置验证。
     *
     * @param il 待追加读取指令的列表
     * @param targetMethod 目标方法
     * @param asmMethod handler 反射方法
     * @param skipCallbackInfo 框架回调首参是否已由调用方压栈
     * @param targetClassName 目标类名，用于显式或隐式 receiver 绑定
     * @param localCaptureContext 局部变量捕获上下文；不支持的路径传 null
     * @param bindings 注入器保存的值及调用点参数来源
     * @throws IllegalStateException 参数越界、类型不兼容、多绑定冲突或当前位置不支持绑定
     * @author Codex
     * @date 2026-12-03
     */
    internal fun loadParameters(
        il: InsnList,
        targetMethod: MethodNode,
        asmMethod: Method,
        skipCallbackInfo: Boolean,
        targetClassName: String?,
        localCaptureContext: LocalCaptureContext?,
        bindings: BindingContext,
    ) {
        val isStatic = (targetMethod.access and Opcodes.ACC_STATIC) != 0
        val paramTypes = asmMethod.parameterTypes
        val targetParamTypes = Type.getArgumentTypes(targetMethod.desc)
        val annotations = parameterBindings(asmMethod)
        var nextSlot = if (isStatic) 0 else 1
        val targetSlots = bindings.argumentSlots ?: IntArray(targetParamTypes.size) { index ->
            nextSlot.also { nextSlot += targetParamTypes[index].size }
        }

        var asmParamIndex = 0
        // 参数序号与 JVM 槽位独立递增，Long/Double 占两个槽位但仍只有一个参数。
        var targetParamIndex = 0
        var callParamIndex = 0

        // 第一个参数可能是 CallbackInfo
        if (skipCallbackInfo && paramTypes.isNotEmpty() && AsmMethodCallGenerator.isCallbackInfoType(paramTypes[0])) {
            check(annotations[0] == null) { "CallbackInfo cannot declare a parameter binding" }
            asmParamIndex++
        }

        if (bindings.callSite) {
            val requestedCount = annotations.drop(asmParamIndex).count { it == null }
            val targetCount = (requestedCount - bindings.callArgumentTypes.size).coerceAtLeast(0)
            if (targetCount > targetParamTypes.size) {
                throw ParameterBindingException(
                    "Invoke handler ${asmMethod.name} requests $targetCount target parameter(s), " +
                        "but target method ${targetMethod.name}${targetMethod.desc} has only ${targetParamTypes.size}",
                )
            }
        }

        // 检查第一个参数是否是目标类的 this
        if (!bindings.callSite && !isStatic && asmParamIndex < paramTypes.size && targetClassName != null &&
            annotations[asmParamIndex] == null && annotations.none { it is This }
        ) {
            val firstParamType = paramTypes[asmParamIndex]
            val targetClassType = Type.getObjectType(targetClassName.replace('.', '/'))

            // 如果第一个参数是目标类的类型，加载 this (ALOAD 0)
            if (canAssign(firstParamType, targetClassType, asmMethod.declaringClass.classLoader)) {
                il.add(VarInsnNode(Opcodes.ALOAD, bindings.receiverSlot))
                asmParamIndex++
            }
        }

        // 映射其他参数
        while (asmParamIndex < paramTypes.size) {
            val asmParamType = paramTypes[asmParamIndex]
            val binding = annotations[asmParamIndex]
            if (binding is Local) {
                loadLocalParameter(
                    il = il,
                    targetMethod = targetMethod,
                    asmMethod = asmMethod,
                    asmParamIndex = asmParamIndex,
                    asmParamType = asmParamType,
                    local = binding,
                    localCaptureContext = localCaptureContext,
                )
                asmParamIndex++
                continue
            }

            if (binding != null) {
                when (binding) {
                    is Argument -> {
                        if (binding.index !in targetParamTypes.indices) {
                            throw ParameterBindingException(
                                "@Argument(index=${binding.index}) in ${asmMethod.name}: " +
                                    "target ${targetMethod.name}${targetMethod.desc} has " +
                                    "${targetParamTypes.size} parameter(s)",
                            )
                        }
                        val type = targetParamTypes[binding.index]
                        if (!canAssign(asmParamType, type, asmMethod.declaringClass.classLoader)) {
                            throw ParameterBindingException(
                                "@Argument(index=${binding.index}) cannot assign $type " +
                                    "to ${Type.getType(asmParamType)}",
                            )
                        }
                        il.add(ParameterBindingValidator.Load(type, targetSlots[binding.index]))
                    }
                    is This -> {
                        if (isStatic || targetMethod.name == "<init>" || targetClassName == null) {
                            throw ParameterBindingException(
                                "@This requires an initialized instance method: " +
                                    "${targetMethod.name}${targetMethod.desc}",
                            )
                        }
                        if (!canAssign(
                            asmParamType, Type.getObjectType(targetClassName.replace('.', '/')),
                            asmMethod.declaringClass.classLoader,
                        )) {
                            throw ParameterBindingException(
                                "@This cannot assign $targetClassName to ${asmParamType.name}",
                            )
                        }
                        il.add(ParameterBindingValidator.Load(
                            Type.getObjectType(targetClassName.replace('.', '/')), bindings.receiverSlot, receiver = true,
                        ))
                    }
                    is AllArguments -> {
                        il.add(LdcInsnNode(targetParamTypes.size))
                        il.add(TypeInsnNode(Opcodes.ANEWARRAY, "java/lang/Object"))
                        for (index in targetParamTypes.indices) {
                            il.add(InsnNode(Opcodes.DUP))
                            il.add(LdcInsnNode(index))
                            il.add(ParameterBindingValidator.Load(targetParamTypes[index], targetSlots[index]))
                            InstructionUtil.box(targetParamTypes[index])?.let(il::add)
                            il.add(InsnNode(Opcodes.AASTORE))
                        }
                    }
                    is Thrown -> {
                        val slot = checkNotNull(bindings.throwableSlot) { "@Thrown requires EXCEPTION_EXIT" }
                        il.add(VarInsnNode(Opcodes.ALOAD, slot))
                    }
                    is Origin -> {
                        val owner = checkNotNull(targetClassName) { "@Origin requires a target class name" }
                        il.add(LdcInsnNode("${owner.replace('/', '.')}.${targetMethod.name}${targetMethod.desc}"))
                    }
                    is FieldValue -> {
                        val owner = checkNotNull(bindings.targetClassNode) {
                            "@FieldValue requires target class metadata; use AsmProcessor"
                        }
                        val field = resolveField(binding, owner)
                        val type = Type.getType(field.desc)
                        if (!canAssign(asmParamType, type, asmMethod.declaringClass.classLoader)) {
                            throw ParameterBindingException(
                                "@FieldValue(${binding.value}) cannot assign $type to ${Type.getType(asmParamType)}",
                            )
                        }
                        val staticField = field.access and Opcodes.ACC_STATIC != 0
                        if (!staticField) {
                            if (isStatic || targetMethod.name == "<init>") {
                                throw ParameterBindingException(
                                    "@FieldValue(${binding.value}) requires an initialized instance method: " +
                                        "${targetMethod.name}${targetMethod.desc}",
                                )
                            }
                            // 调用点用外围 this，异常出口用入口保存的 receiver；读取的是此刻的字段值。
                            il.add(ParameterBindingValidator.Load(
                                Type.getObjectType(owner.name), bindings.receiverSlot, receiver = true,
                            ))
                        }
                        il.add(FieldInsnNode(
                            if (staticField) Opcodes.GETSTATIC else Opcodes.GETFIELD, owner.name, field.name, field.desc,
                        ))
                    }
                }
                asmParamIndex++
                continue
            }

            if (callParamIndex < bindings.callArgumentTypes.size) {
                val type = bindings.callArgumentTypes[callParamIndex]
                if (!canAssign(asmParamType, type, asmMethod.declaringClass.classLoader)) {
                    throw ParameterBindingException(
                        "Invoke handler ${asmMethod.name} parameter #$asmParamIndex mismatch: " +
                            "expected call argument $type",
                    )
                }
                loadParameter(il, type, bindings.callArgumentSlots[callParamIndex++])
                asmParamIndex++
                continue
            }

            // 如果 ASM 参数类型与目标参数类型匹配，加载对应的参数
            if (targetParamIndex < targetParamTypes.size) {
                val targetParamType = targetParamTypes[targetParamIndex]

                if (canAssign(asmParamType, targetParamType, asmMethod.declaringClass.classLoader)) {
                    loadParameter(il, targetParamType, targetSlots[targetParamIndex])
                    targetParamIndex++
                    asmParamIndex++
                } else {
                    throw ParameterBindingException(
                        "Cannot map ASM method parameter #$asmParamIndex " +
                            "(${Type.getType(asmParamType)}) to target method ${targetMethod.name}${targetMethod.desc}: " +
                            "target parameter type is $targetParamType",
                    )
                }
            } else {
                throw ParameterBindingException(
                    "Cannot map ASM method parameter #$asmParamIndex " +
                        "(${Type.getType(asmParamType)}) to target method ${targetMethod.name}${targetMethod.desc}: " +
                        "target method has only ${targetParamTypes.size} parameter(s)",
                )
            }
        }
    }

    /**
     * 加载单个参数。
     *
     * @param il 指令列表
     * @param paramType 参数类型
     * @param varIndex 局部变量槽位索引
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    private fun loadParameter(
        il: InsnList,
        paramType: Type,
        varIndex: Int,
    ) {
        il.add(InstructionUtil.loadParam(paramType, varIndex))
    }

    /**
     * 加载 [Local] 标记的 handler 参数。
     *
     * 局部变量捕获必须由具体注入器提供锚点；缺少锚点、缺少匹配变量或类型不兼容都会快速失败，
     * 避免参数被误映射为目标方法参数前缀。
     */
    private fun loadLocalParameter(
        il: InsnList,
        targetMethod: MethodNode,
        asmMethod: Method,
        asmParamIndex: Int,
        asmParamType: Class<*>,
        local: Local,
        localCaptureContext: LocalCaptureContext?,
    ) {
        val context =
            localCaptureContext
                ?: throw IllegalStateException(
                    "@Local parameter #$asmParamIndex in handler ${asmMethod.name} requires a local capture anchor",
                )
        val requestedName = local.name.ifBlank { local.value }
        val inferType = requestedName.isBlank() && local.index < 0
        val descriptor = Type.getDescriptor(asmParamType)
        val label = if (inferType) "${localLabel(local)} type=$descriptor" else localLabel(local)
        val visibleLocals = visibleLocals(targetMethod, context.anchor)
        val matchedLocals = if (inferType) {
            // 类型推断不做向上转型；序号按唯一槽位排序，避免 LVT 记录顺序和宽类型第二槽影响选择。
            visibleLocals.filter {
                it.desc == descriptor && (it.index != 0 || targetMethod.access and Opcodes.ACC_STATIC != 0)
            }.sortedBy { it.index }.distinctBy { it.index }
        } else {
            visibleLocals.filter { variable ->
                (requestedName.isBlank() || variable.name == requestedName) &&
                    (local.index < 0 || variable.index == local.index)
            }
        }

        if (matchedLocals.isEmpty()) {
            throw ParameterBindingException(
                "$label cannot find visible local variable for " +
                    "${context.targetClassName}.${targetMethod.name}${targetMethod.desc}",
            )
        }

        val compatibleLocals = matchedLocals.filter {
            canAssign(asmParamType, Type.getType(it.desc), asmMethod.declaringClass.classLoader)
        }
        if (compatibleLocals.isEmpty()) {
            val actualTypes = matchedLocals.joinToString { "${it.name}:${it.desc}@${it.index}" }
            throw ParameterBindingException(
                "$label cannot assign visible local variable for " +
                    "${context.targetClassName}.${targetMethod.name}${targetMethod.desc} " +
                    "to handler parameter #$asmParamIndex ${Type.getType(asmParamType)}; candidates: $actualTypes",
            )
        }
        if (local.ordinal >= compatibleLocals.size || local.ordinal < 0 && compatibleLocals.size > 1) {
            val candidates = compatibleLocals.joinToString { "${it.name}:${it.desc}@${it.index}" }
            val reason = if (local.ordinal >= 0) "ordinal is out of range" else "matches multiple visible local variables"
            throw ParameterBindingException(
                "$label $reason for " +
                    "${context.targetClassName}.${targetMethod.name}${targetMethod.desc}: $candidates",
            )
        }

        val capturedLocal = if (local.ordinal >= 0) compatibleLocals[local.ordinal] else compatibleLocals.single()
        loadParameter(il, Type.getType(capturedLocal.desc), capturedLocal.index)
    }

    /**
     * 查找当前锚点可见的 LocalVariableTable 记录。
     */
    private fun visibleLocals(
        targetMethod: MethodNode,
        anchor: AbstractInsnNode,
    ): List<LocalVariableNode> {
        val insns = targetMethod.instructions
        val anchorIndex = insns.ownedIndexOf(anchor)
        if (anchorIndex < 0) {
            return emptyList()
        }
        return targetMethod.localVariables.filter { it.containsInstruction(insns, anchorIndex) }
    }

    /**
     * 判断局部变量表记录是否覆盖给定指令下标。
     */
    private fun LocalVariableNode.containsInstruction(
        insns: InsnList,
        instructionIndex: Int,
    ): Boolean {
        val startIndex = insns.ownedIndexOf(start)
        val endIndex = insns.ownedIndexOf(end)
        return startIndex >= 0 &&
            endIndex >= 0 &&
            instructionIndex >= startIndex &&
            instructionIndex < endIndex
    }

    /**
     * 复用 InsnList 随结构修改失效的索引缓存，避免每个捕获参数复制并反复扫描整份指令数组。
     * ASM 的 indexOf 不校验节点所有权，必须用同一缓存中的节点身份拒绝外来或已移除的节点。
     */
    private fun InsnList.ownedIndexOf(insn: AbstractInsnNode): Int {
        val index = indexOf(insn)
        return if (index >= 0 && index < size() && get(index) === insn) index else -1
    }

    /**
     * 仅识别本框架的显式绑定，不干扰 Nullable 等第三方参数注解。
     *
     * @param annotation handler 参数上的运行时注解
     * @return 是否为 Argument、This、AllArguments、Thrown、Origin 或 FieldValue
     * @author Codex
     * @date 2026-12-03
     */
    internal fun isBinding(annotation: Annotation): Boolean =
        annotation is Argument || annotation is This || annotation is AllArguments || annotation is Thrown ||
            annotation is Origin || annotation is FieldValue

    /**
     * 解析并校验与目标候选无关的绑定声明，零命中与自动推断也必须先执行此检查。
     *
     * @param method handler 反射方法
     * @return 按 handler 参数顺序排列的绑定；未声明绑定的位置为 null
     * @throws IllegalStateException 绑定冲突、非法序号或选择器组合、错误参数类型或非法 Thrown 声明
     * @author Codex
     * @date 2026-12-04
     */
    internal fun parameterBindings(method: Method): List<Annotation?> =
        method.parameterAnnotations.mapIndexed { index, values ->
            val bindings = values.filter { isBinding(it) || it is Local }
            check(bindings.size <= 1) { "Handler ${method.name} parameter #$index has multiple parameter bindings" }
            val binding = bindings.singleOrNull()
            when (binding) {
                is Argument -> check(binding.index >= 0) { "@Argument(index=${binding.index}) must be non-negative" }
                is FieldValue -> check(binding.value.isNotBlank()) { "@FieldValue requires a non-blank field name" }
                is AllArguments -> check(method.parameterTypes[index] == Array<Any>::class.java) {
                    "@AllArguments requires Object[] / Array<Any?>"
                }
                is Origin -> check(method.parameterTypes[index] == String::class.java) {
                    "@Origin requires java.lang.String"
                }
                is Local -> {
                    check(binding.ordinal >= -1) { "@Local(ordinal=${binding.ordinal}) must be -1 or non-negative" }
                    check(binding.ordinal < 0 || binding.name.isBlank() && binding.value.isBlank() && binding.index < 0) {
                        "@Local ordinal cannot be combined with name/value or index"
                    }
                }
                is Thrown -> {
                    check(method.getAnnotation(AsmInject::class.java)?.target == InjectionPoint.EXCEPTION_EXIT) {
                        "@Thrown requires EXCEPTION_EXIT"
                    }
                    check(method.parameterTypes[index].isAssignableFrom(Throwable::class.java)) {
                        "@Thrown parameter must accept java.lang.Throwable"
                    }
                }
            }
            binding
        }

    /** 字段添加完成后、候选匹配前校验字段名，避免可选零命中或重载推断掩盖配置错误。 */
    internal fun validateFieldBindings(method: Method, owner: ClassNode) {
        method.parameterAnnotations.forEach { annotations ->
            annotations.filterIsInstance<FieldValue>().forEach { resolveField(it, owner) }
        }
    }

    private fun resolveField(binding: FieldValue, owner: ClassNode): FieldNode {
        val fields = owner.fields.filter { it.name == binding.value }
        check(fields.isNotEmpty()) { "@FieldValue(${binding.value}) cannot find declared field in ${owner.name}" }
        check(fields.size == 1) { "@FieldValue(${binding.value}) matches multiple fields in ${owner.name}" }
        return fields.single()
    }

    /**
     * 注入器提供的参数来源；保存槽位避免异常合流读取被复用的形参槽。
     *
     * @property argumentSlots 目标方法入口快照槽位；null 表示读取当前形参槽
     * @property receiverSlot 目标 receiver 的槽位；普通注入为 0
     * @property throwableSlot 逸出异常的保存槽位；仅异常出口提供
     * @property callSite 是否按调用点协议映射，不执行隐式 receiver 推断
     * @property callArgumentTypes 调用点形参类型，不包含调用 receiver
     * @property callArgumentSlots 与 callArgumentTypes 一一对应的已保存实参槽位
     * @property targetClassNode 本次转换中的目标类字段元数据；不通过反射加载目标类
     * @author Codex
     * @date 2026-12-03
     */
    internal data class BindingContext(
        val argumentSlots: IntArray? = null,
        val receiverSlot: Int = 0,
        val throwableSlot: Int? = null,
        val callSite: Boolean = false,
        val callArgumentTypes: Array<Type> = emptyArray(),
        val callArgumentSlots: IntArray = intArrayOf(),
        val targetClassNode: ClassNode? = null,
    )

    private fun localLabel(local: Local): String {
        val requestedName = local.name.ifBlank { local.value }
        return when {
            requestedName.isNotBlank() && local.index >= 0 -> "@Local(name=$requestedName,index=${local.index})"
            requestedName.isNotBlank() -> "@Local(name=$requestedName)"
            local.index >= 0 -> "@Local(index=${local.index})"
            local.ordinal >= 0 -> "@Local(ordinal=${local.ordinal})"
            else -> "@Local"
        }
    }

    /**
     * 检查 ASM 方法参数类型是否可以接收目标方法参数类型。
     *
     * 基本类型必须完全匹配；引用类型按完整描述符或不触发初始化的继承关系判断，无法解析时拒绝赋值。
     *
     * @param from ASM 方法参数类型
     * @param toType 目标方法参数类型
     * @param loader handler 所属类加载器，用于解析目标引用类型
     * @return 可以赋值时返回 `true`
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    private fun canAssign(
        from: Class<*>,
        toType: Type,
        loader: ClassLoader?,
    ): Boolean {
        val fromType = Type.getType(from)

        // 基本类型必须完全匹配
        if (fromType.sort in PRIMITIVE_TYPES || toType.sort in PRIMITIVE_TYPES) {
            return fromType.sort == toType.sort
        }

        if (fromType == toType || from == Any::class.java) {
            return true
        }
        // 数组的维数和协变关系交给 JVM 判断；只解析类型，不初始化目标类。
        val className = if (toType.sort == Type.ARRAY) toType.descriptor.replace('/', '.') else toType.className
        return try {
            from.isAssignableFrom(Class.forName(className, false, loader))
        } catch (_: ClassNotFoundException) {
            false
        } catch (_: LinkageError) {
            false
        }
    }

    private val PRIMITIVE_TYPES =
        setOf(
            Type.BOOLEAN,
            Type.BYTE,
            Type.CHAR,
            Type.SHORT,
            Type.INT,
            Type.LONG,
            Type.FLOAT,
            Type.DOUBLE,
        )

    /**
     * 局部变量捕获上下文。
     *
     * @property anchor 注入器正在处理的目标方法指令，作为 LocalVariableTable 作用域判断锚点
     * @property targetClassName 目标类名，用于生成可诊断的失败消息
     */
    data class LocalCaptureContext(
        val anchor: AbstractInsnNode,
        val targetClassName: String,
    )
}
