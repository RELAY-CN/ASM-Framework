/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.transformer

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.injector.AsmInjectorFactory
import kim.der.relaycn.asm.injector.impl.DefaultReturnValueProvider
import kim.der.relaycn.asm.injector.util.InlineCodeGenerator
import kim.der.relaycn.asm.injector.util.MixinMemberNames
import kim.der.relaycn.asm.injector.util.OperationLinker
import kim.der.relaycn.asm.injector.util.ParameterBindingException
import kim.der.relaycn.asm.injector.util.ParameterBindingValidator
import kim.der.relaycn.asm.injector.util.ParameterMapper
import kim.der.relaycn.asm.injector.util.SliceBoundaryResolver
import kim.der.relaycn.asm.utils.transformer.BytecodeUtil
import kim.der.relaycn.asm.utils.transformer.InstructionUtil
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.*
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * 目标类改写上下文。
 *
 * 该上下文负责把单个 ASM 类（[AsmInfo.asmClass]）解析为注入/替换/重定向等操作，
 * 并将这些操作应用到目标 [ClassNode] 上。
 *
 * ## 处理顺序
 *
 * 该上下文会按固定顺序处理注入点，以尽量贴近 Mixin 的行为并避免注入之间互相干扰：
 *
 * 1. RETURN 与 TAIL 注入
 * 2. 其他非 HEAD 注入（如 INVOKE）
 * 3. HEAD 注入
 * 4. EXCEPTION_EXIT 包裹当前方法
 * 5. 最后执行 [AsmDelete] 成员删除
 *
 * 以上顺序用于避免 HEAD 注入创建的 RETURN 指令被 RETURN 注入二次处理，导致“取消分支仍触发 RETURN 注入”这类行为偏差。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
class TargetClassContext(
    private val className: String,
    private val classNode: ClassNode,
    private val asmInfo: AsmInfo,
    private val originalFieldAccessBySignature: Map<String, Int> = emptyMap(),
) {
    private val groupStates = linkedMapOf<String, GroupState>()

    /** 仅属于本次转换；放在类体内以保留原公开构造器的 JVM 签名。 */
    internal var transformationBoundFieldNames: Set<String> = emptySet()

    private data class AsmDeletePlan(
        val methodSignatures: List<String>,
        val fieldNames: List<String>,
    )

    /**
     * 应用 ASM 到目标类。
     *
     * @return 如果至少一个改写生效则返回 true
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun applyAsm(): Boolean {
        var transformed = false
        val methodsToProcess = asmInfo.asmClass.declaredMethods.toList()
        val fieldsToProcess = asmInfo.asmClass.declaredFields.toList()
        validateInlineInjections(methodsToProcess)
        validateParameterBindings(methodsToProcess)
        validateAtOffsets(methodsToProcess)
        val asmDeletePlan = buildAsmDeletePlan(methodsToProcess, fieldsToProcess)

        // 检查是否需要为 class 类型的 Mixin 创建静态字段
        ensureSingletonField()

        // 检查是否有 @AddInterface 注解
        val addInterfaceAnnotation = asmInfo.asmClass.getAnnotation(AddInterface::class.java)
        if (addInterfaceAnnotation != null) {
            if (applyAddInterface(addInterfaceAnnotation)) {
                transformed = true
            }
        }

        // 检查是否有 @RemoveInterface 注解
        val removeInterfaceAnnotation = asmInfo.asmClass.getAnnotation(RemoveInterface::class.java)
        if (removeInterfaceAnnotation != null) {
            if (applyRemoveInterface(removeInterfaceAnnotation)) {
                transformed = true
            }
        }

        // 检查是否有 @ReplaceAllMethods 注解
        val replaceAllAnnotation = asmInfo.asmClass.getAnnotation(ReplaceAllMethods::class.java)
        if (replaceAllAnnotation != null) {
            if (applyReplaceAllMethods(replaceAllAnnotation)) {
                transformed = true
            }
        }

        // 检查是否有 @RedirectAllMethods 注解
        val redirectAllAnnotation = asmInfo.asmClass.getAnnotation(RedirectAllMethods::class.java)
        if (redirectAllAnnotation != null) {
            if (applyRedirectAllMethods(redirectAllAnnotation)) {
                transformed = true
            }
        }

        // 处理 ASM 类中的所有字段
        if (applyFields()) {
            transformed = true
        }

        // 收集所有需要处理的方法，按注入点类型分组
        // 注意：必须按照特定的顺序处理注入，以确保行为一致
        val copyMethodNames = buildCopyMethodNames(methodsToProcess)

        // 第一轮：处理 RETURN 和 TAIL 注入（必须在 HEAD 注入之前）
        //
        // 原因：
        // 1. HEAD 注入如果取消方法执行，会在取消分支中创建一个新的 RETURN 指令
        // 2. RETURN 注入会查找所有 RETURN 指令并在其之前插入代码
        // 3. 如果 RETURN 注入在 HEAD 注入之后执行，会错误地在 HEAD 注入创建的 RETURN 指令之前插入代码
        // 4. 这会导致即使 HEAD 注入取消了方法，RETURN 注入仍然会被执行（不符合预期）
        //
        // 解决方案：
        // - 先处理 RETURN/TAIL 注入，它们只会在原始的 RETURN 指令之前插入代码
        // - 后处理 HEAD 注入，HEAD 注入创建的 RETURN 指令不会被 RETURN 注入处理
        // - 这样确保：当 HEAD 注入取消方法时，RETURN 注入不会被执行（贴近 Mixin-master 的行为）
        for (method in methodsToProcess) {
            val injectAnnotation = method.getAnnotation(AsmInject::class.java)
            if (injectAnnotation != null &&
                (injectAnnotation.target == InjectionPoint.RETURN || injectAnnotation.target == InjectionPoint.TAIL)
            ) {
                if (applyInject(method, injectAnnotation, copyMethodNames)) {
                    transformed = true
                }
            }
        }

        // 处理其他非 HEAD 注入（如 INVOKE 等）
        // 这些注入不涉及 RETURN 指令的创建，可以在 HEAD 注入之前或之后处理
        for (method in methodsToProcess) {
            val injectAnnotation = method.getAnnotation(AsmInject::class.java)
            val modifyArgAnnotation = method.getAnnotation(ModifyArg::class.java)
            val modifyArgsAnnotation = method.getAnnotation(ModifyArgs::class.java)
            val modifyReceiverAnnotation = method.getAnnotation(ModifyReceiver::class.java)
            val wrapOperationAnnotation = method.getAnnotation(WrapOperation::class.java)
            val wrapMethodAnnotation = method.getAnnotation(WrapMethod::class.java)
            val wrapWithConditionAnnotation = method.getAnnotation(WrapWithCondition::class.java)
            val modifyExpressionValueAnnotation = method.getAnnotation(ModifyExpressionValue::class.java)
            val modifyVariableAnnotation = method.getAnnotation(ModifyVariable::class.java)
            val redirectAnnotation = method.getAnnotation(Redirect::class.java)
            val overwriteAnnotation = method.getAnnotation(Overwrite::class.java)
            val copyAnnotation = method.getAnnotation(Copy::class.java)
            val modifyReturnValueAnnotation = method.getAnnotation(ModifyReturnValue::class.java)
            val modifyConstantAnnotation = method.getAnnotation(ModifyConstant::class.java)
            val removeFieldAnnotation = method.getAnnotation(RemoveField::class.java)
            val removeMethodAnnotation = method.getAnnotation(RemoveMethod::class.java)
            val removeSynchronizedAnnotation = method.getAnnotation(RemoveSynchronized::class.java)
            val accessorAnnotation = method.getAnnotation(Accessor::class.java)
            val invokerAnnotation = method.getAnnotation(Invoker::class.java)
            val shadowAnnotation = method.getAnnotation(Shadow::class.java)

            when {
                injectAnnotation != null -> {
                    // HEAD 注入在下一轮处理（确保在 RETURN 注入之后）
                    // RETURN 和 TAIL 注入已在第一轮处理完成
                    if (injectAnnotation.target != InjectionPoint.HEAD &&
                        injectAnnotation.target != InjectionPoint.RETURN &&
                        injectAnnotation.target != InjectionPoint.TAIL &&
                        injectAnnotation.target != InjectionPoint.EXCEPTION_EXIT
                    ) {
                        if (applyInject(method, injectAnnotation, copyMethodNames)) {
                            transformed = true
                        }
                    }
                }
                modifyArgAnnotation != null -> {
                    if (applyModifyArg(method, modifyArgAnnotation)) {
                        transformed = true
                    }
                }
                modifyArgsAnnotation != null -> {
                    if (applyModifyArgs(method, modifyArgsAnnotation)) {
                        transformed = true
                    }
                }
                modifyReceiverAnnotation != null -> {
                    if (applyModifyReceiver(method, modifyReceiverAnnotation)) {
                        transformed = true
                    }
                }
                wrapOperationAnnotation != null -> {
                    if (applyWrapOperation(method, wrapOperationAnnotation)) {
                        transformed = true
                    }
                }
                wrapMethodAnnotation != null -> {
                    if (applyWrapMethod(method, wrapMethodAnnotation)) {
                        transformed = true
                    }
                }
                wrapWithConditionAnnotation != null -> {
                    if (applyWrapWithCondition(method, wrapWithConditionAnnotation)) {
                        transformed = true
                    }
                }
                modifyExpressionValueAnnotation != null -> {
                    if (applyModifyExpressionValue(method, modifyExpressionValueAnnotation)) {
                        transformed = true
                    }
                }
                modifyVariableAnnotation != null -> {
                    if (applyModifyVariable(method, modifyVariableAnnotation)) {
                        transformed = true
                    }
                }
                redirectAnnotation != null && redirectAllAnnotation == null -> {
                    if (applyRedirect(method, redirectAnnotation)) {
                        transformed = true
                    }
                }
                overwriteAnnotation != null -> {
                    if (applyOverwrite(method, overwriteAnnotation, copyMethodNames)) {
                        transformed = true
                    }
                }
                copyAnnotation != null -> {
                    if (applyCopy(method, copyAnnotation, copyMethodNames)) {
                        transformed = true
                    }
                }
                modifyReturnValueAnnotation != null -> {
                    if (applyModifyReturnValue(method, modifyReturnValueAnnotation)) {
                        transformed = true
                    }
                }
                modifyConstantAnnotation != null -> {
                    if (applyModifyConstant(method, modifyConstantAnnotation)) {
                        transformed = true
                    }
                }
                removeFieldAnnotation != null -> {
                    if (applyRemoveField(method, removeFieldAnnotation)) {
                        transformed = true
                    }
                }
                removeMethodAnnotation != null -> {
                    if (applyRemoveMethod(method, removeMethodAnnotation)) {
                        transformed = true
                    }
                }
                removeSynchronizedAnnotation != null -> {
                    if (applyRemoveSynchronized(method, removeSynchronizedAnnotation)) {
                        transformed = true
                    }
                }
                accessorAnnotation != null -> {
                    if (applyAccessor(method, accessorAnnotation)) {
                        transformed = true
                    }
                }
                invokerAnnotation != null -> {
                    if (applyInvoker(method, invokerAnnotation)) {
                        transformed = true
                    }
                }
                shadowAnnotation != null -> {
                    // Shadow 方法只需要验证，不需要转换
                    applyShadowMethod(method, shadowAnnotation)
                }
            }
        }

        // 第二轮：最后处理 HEAD 注入（确保在 RETURN 注入之后）
        //
        // 处理顺序的重要性：
        // - HEAD 注入在方法开头插入代码，如果取消方法执行，会在取消分支中创建 RETURN 指令
        // - RETURN 注入已在第一轮处理完成，只会处理当时存在的原始 RETURN 指令
        // - HEAD 注入创建的 RETURN 指令不会被 RETURN 注入处理
        // - 这确保了当 HEAD 注入取消方法时，RETURN 注入不会被执行（符合预期行为）
        //
        // 参考 Mixin-master 的行为：
        // - 当 HEAD 注入取消方法时，方法立即返回，不会执行方法体
        // - 因此 RETURN 注入不应该被执行（因为方法体从未执行）
        for (method in methodsToProcess) {
            val injectAnnotation = method.getAnnotation(AsmInject::class.java)
            if (injectAnnotation != null && injectAnnotation.target == InjectionPoint.HEAD) {
                if (applyInject(method, injectAnnotation, copyMethodNames)) {
                    transformed = true
                }
            }
        }

        // 异常出口最后包住当前方法，包括已插入的 HEAD；原 catch/finally 保持更高优先级。
        for (method in methodsToProcess) {
            val annotation = method.getAnnotation(AsmInject::class.java)
            if (annotation?.target == InjectionPoint.EXCEPTION_EXIT &&
                applyInject(method, annotation, copyMethodNames)
            ) {
                transformed = true
            }
        }

        verifyGroupCounts()
        if (applyAsmDeletePlan(asmDeletePlan)) {
            transformed = true
        }
        return transformed
    }

    /** 在自动推断目标前拒绝不支持的内联位置，避免配置错误被候选筛选吞掉。 */
    private fun validateInlineInjections(methods: List<Method>) {
        for (method in methods) {
            val inject = method.getAnnotation(AsmInject::class.java) ?: continue
            if (!inject.inline) continue
            check(inject.target in setOf(InjectionPoint.HEAD, InjectionPoint.TAIL, InjectionPoint.RETURN)) {
                "${inject.target} does not support inline handlers: ${method.name}"
            }
        }
    }

    /**
     * 在修改类结构前拒绝不能消费显式绑定的 handler 路径。
     *
     * @param methods 当前 Mixin 声明的方法
     * @throws IllegalStateException 绑定声明无效，或用于 inline、专用 handler、INVOKE REPLACE
     */
    private fun validateParameterBindings(methods: List<Method>) {
        for (method in methods) {
            val inject = method.getAnnotation(AsmInject::class.java)
            val bindings = ParameterMapper.parameterBindings(method)
            if (bindings.none { it != null && ParameterMapper.isBinding(it) }) {
                continue
            }
            check(inject != null && !inject.inline) {
                "Explicit parameter bindings on ${method.name} require non-inline @AsmInject"
            }
            check(inject.target !in setOf(InjectionPoint.INVOKE, InjectionPoint.INVOKE_ASSIGN) ||
                inject.at.shift != Shift.REPLACE
            ) { "Explicit parameter bindings do not support INVOKE REPLACE on ${method.name}" }
        }
    }

    /** 只有普通指令点注入消费 by；在任何类级改写前拒绝其他路径静默丢弃偏移。 */
    private fun validateAtOffsets(methods: List<Method>) {
        for (method in methods) {
            for (annotation in method.declaredAnnotations) {
                val at = when (annotation) {
                    is AsmInject -> {
                        // 指令点路径自身负责 NEW、CONSTANT REPLACE 和偏移越界等更细的限制。
                        if (!annotation.inline && annotation.target !in setOf(
                                InjectionPoint.HEAD, InjectionPoint.TAIL, InjectionPoint.RETURN,
                                InjectionPoint.INVOKE, InjectionPoint.INVOKE_ASSIGN, InjectionPoint.EXCEPTION_EXIT,
                            )
                        ) continue
                        annotation.at
                    }
                    is ModifyArg -> annotation.at
                    is ModifyArgs -> annotation.at
                    is ModifyReceiver -> annotation.at
                    is WrapOperation -> annotation.at
                    is WrapWithCondition -> annotation.at
                    is ModifyExpressionValue -> annotation.at
                    is ModifyVariable -> annotation.at
                    is Redirect -> annotation.at
                    else -> continue
                }
                if (at.by != 0) {
                    throw IllegalStateException(
                        "@${annotation.annotationClass.simpleName} on ${method.name} does not support At.by=${at.by}",
                    )
                }
            }
        }
    }

    /**
     * 在改写目标类前解析并校验全部 @AsmDelete 声明。
     *
     * 删除固定在最终阶段执行；预检保证配置错误不会在目标 [ClassNode] 已被部分改写后才暴露。
     */
    private fun buildAsmDeletePlan(
        methods: List<Method>,
        fields: List<java.lang.reflect.Field>,
    ): AsmDeletePlan {
        if (asmInfo.asmClass.getAnnotation(AsmDelete::class.java) != null) {
            throw IllegalStateException(
                "@AsmDelete on asm class ${asmInfo.asmClass.name} cannot delete target class $className; " +
                    "apply it to a method or field declaration instead",
            )
        }

        methods
            .firstOrNull { method ->
                method.getAnnotation(AsmDelete::class.java) != null && hasConflictingAsmDeleteAnnotation(method)
            }?.let { method ->
                throw IllegalStateException(
                    "@AsmDelete cannot be combined with another transformation annotation on " +
                        "${asmInfo.asmClass.name}.${method.name}",
                )
            }
        fields
            .firstOrNull { field ->
                field.getAnnotation(AsmDelete::class.java) != null && hasConflictingAsmDeleteAnnotation(field)
            }?.let { field ->
                throw IllegalStateException(
                    "@AsmDelete cannot be combined with another field transformation annotation on " +
                        "${asmInfo.asmClass.name}.${field.name}",
                )
            }

        val methodSignatures =
            methods.mapNotNull { method ->
                val annotation = method.getAnnotation(AsmDelete::class.java) ?: return@mapNotNull null
                val methodSignature = annotation.value.ifEmpty { buildMethodSignature(method) }
                val (methodName, methodDesc) = parseMethodSignature(methodSignature)
                if (methodName == "<init>" || methodName == "<clinit>") {
                    throw IllegalStateException("Cannot remove lifecycle method $methodSignature in class $className")
                }
                if (methodName.isEmpty() || methodDesc.isEmpty()) {
                    throw IllegalStateException(
                        "@AsmDelete method target must use a complete JVM signature: $methodSignature",
                    )
                }
                val validDescriptor =
                    try {
                        val argumentTypes = Type.getArgumentTypes(methodDesc)
                        val returnType = Type.getReturnType(methodDesc)
                        Type.getMethodDescriptor(returnType, *argumentTypes) == methodDesc
                    } catch (_: IllegalArgumentException) {
                        false
                    } catch (_: IndexOutOfBoundsException) {
                        false
                    }
                if (!validDescriptor) {
                    throw IllegalStateException(
                        "@AsmDelete method target has an invalid JVM descriptor: $methodSignature",
                    )
                }
                val targetMethod = requireTargetMethod(methodSignature)
                "${targetMethod.name}${targetMethod.desc}"
            }
        val fieldNames =
            fields.mapNotNull { field ->
                val annotation = field.getAnnotation(AsmDelete::class.java) ?: return@mapNotNull null
                val fieldName = annotation.value.ifEmpty { field.name }
                requireTargetField(fieldName)
                fieldName
            }

        val removeFieldNames = mutableSetOf<String>()
        methods.forEach { method ->
            method.getAnnotation(RemoveField::class.java)?.let { annotation ->
                removeFieldNames += annotation.field.ifEmpty { inferFieldNameFromRemoveFieldMethod(method.name) }
            }
        }
        fields.forEach { field ->
            field.getAnnotation(RemoveField::class.java)?.let { annotation ->
                removeFieldNames += annotation.field.ifEmpty { field.name }
            }
        }
        val boundFieldNames = methods.flatMap { method ->
            method.parameterAnnotations.flatMap { it.filterIsInstance<FieldValue>() }.map { it.value }
        }.toSet() + transformationBoundFieldNames
        // RETURN/TAIL 早于方法级 RemoveField；即使没有 AsmDelete，也不能先绑定再留下悬空读取。
        removeFieldNames.firstOrNull(boundFieldNames::contains)?.let { target ->
            throw IllegalStateException(
                "@RemoveField target field $target cannot also be referenced by @FieldValue in target class $className",
            )
        }

        if (methodSignatures.isEmpty() && fieldNames.isEmpty()) {
            return AsmDeletePlan(emptyList(), emptyList())
        }

        methodSignatures
            .groupingBy { it }
            .eachCount()
            .entries
            .firstOrNull { it.value > 1 }
            ?.let { duplicate ->
                throw IllegalStateException(
                    "@AsmDelete target method ${duplicate.key} is declared more than once in ${asmInfo.asmClass.name}",
                )
            }
        fieldNames
            .groupingBy { it }
            .eachCount()
            .entries
            .firstOrNull { it.value > 1 }
            ?.let { duplicate ->
                throw IllegalStateException(
                    "@AsmDelete target field ${duplicate.key} is declared more than once in ${asmInfo.asmClass.name}",
                )
            }

        val removeMethodSignatures =
            methods.mapNotNull { method ->
                val annotation = method.getAnnotation(RemoveMethod::class.java) ?: return@mapNotNull null
                val selector = annotation.method.ifEmpty { buildMethodSignature(method) }
                findTargetMethod(selector)?.let { targetMethod -> "${targetMethod.name}${targetMethod.desc}" }
            }.toSet()
        methodSignatures.firstOrNull(removeMethodSignatures::contains)?.let { duplicate ->
            throw IllegalStateException(
                "@AsmDelete target method $duplicate is also targeted by @RemoveMethod in ${asmInfo.asmClass.name}",
            )
        }

        fieldNames.firstOrNull(removeFieldNames::contains)?.let { duplicate ->
            throw IllegalStateException(
                "@AsmDelete target field $duplicate is also targeted by @RemoveField in ${asmInfo.asmClass.name}",
            )
        }

        val generatedMethodReferences = mutableMapOf<String, String>()
        methods.forEach { method ->
            method.getAnnotation(WrapMethod::class.java)?.let { annotation ->
                val targetMethod =
                    if (annotation.method.isNotEmpty()) {
                        findTargetMethod(annotation.method)
                    } else {
                        resolveWrapMethodTargetMethod(method, annotation).first
                    }
                targetMethod?.let {
                    generatedMethodReferences.putIfAbsent("${it.name}${it.desc}", "@WrapMethod")
                }
            }
            method.getAnnotation(Invoker::class.java)?.let { annotation ->
                val targetMethodName = annotation.value.ifEmpty { inferMethodNameFromInvoker(method.name) }
                if (targetMethodName != "<init>") {
                    generatedMethodReferences.putIfAbsent(
                        "$targetMethodName${Type.getMethodDescriptor(method)}",
                        "@Invoker",
                    )
                }
            }
            method.getAnnotation(Shadow::class.java)?.let { annotation ->
                val targetMethodName = MixinMemberNames.shadowTargetName(annotation.method, method.name)
                generatedMethodReferences.putIfAbsent(
                    "$targetMethodName${Type.getMethodDescriptor(method)}",
                    "@Shadow",
                )
            }
        }
        methodSignatures.firstOrNull(generatedMethodReferences::containsKey)?.let { target ->
            throw IllegalStateException(
                "@AsmDelete target method $target cannot also be referenced by " +
                    "${generatedMethodReferences.getValue(target)} in ${asmInfo.asmClass.name}",
            )
        }

        val generatedFieldReferences = mutableMapOf<String, String>()
        methods.forEach { method ->
            method.getAnnotation(Accessor::class.java)?.let { annotation ->
                val targetFieldName = annotation.value.ifEmpty { inferFieldNameFromMethod(method.name) }
                generatedFieldReferences.putIfAbsent(targetFieldName, "@Accessor")
            }
        }
        boundFieldNames.forEach { generatedFieldReferences.putIfAbsent(it, "@FieldValue") }
        fields.forEach { field ->
            field.getAnnotation(Shadow::class.java)?.let { annotation ->
                val targetFieldName = MixinMemberNames.shadowTargetName(annotation.method, field.name)
                generatedFieldReferences.putIfAbsent(targetFieldName, "@Shadow")
            }
        }
        fieldNames.firstOrNull(generatedFieldReferences::containsKey)?.let { target ->
            throw IllegalStateException(
                "@AsmDelete target field $target cannot also be referenced by " +
                    "${generatedFieldReferences.getValue(target)} in ${asmInfo.asmClass.name}",
            )
        }

        return AsmDeletePlan(methodSignatures, fieldNames)
    }

    private fun applyAsmDeletePlan(plan: AsmDeletePlan): Boolean {
        plan.methodSignatures.forEach { removeTargetMethod(it) }
        plan.fieldNames.forEach { removeTargetField(it) }
        return plan.methodSignatures.isNotEmpty() || plan.fieldNames.isNotEmpty()
    }

    /**
     * 确保为 class 类型的 Mixin 创建单例静态字段
     * 参考 Mixin-master 的实现，为需要实例调用的 Mixin 方法创建静态字段缓存实例
     */
    private fun ensureSingletonField() {
        // 检查是否是 Kotlin object（有 INSTANCE 字段）
        val isKotlinObject =
            try {
                asmInfo.asmClass.getDeclaredField("INSTANCE")
                true
            } catch (e: NoSuchFieldException) {
                false
            }

        // 如果是 Kotlin object，不需要创建静态字段
        if (isKotlinObject) {
            return
        }

        // 检查是否有非静态方法需要实例调用
        val hasNonStaticMethod =
            asmInfo.asmClass.declaredMethods.any { method ->
                val isStatic = (method.modifiers and java.lang.reflect.Modifier.STATIC) != 0
                val hasAnnotation =
                        // 内联代码在目标对象上执行，不需要运行时持有 Mixin 实例。
                        method.getAnnotation(AsmInject::class.java)?.inline == false ||
                        method.getAnnotation(ModifyArg::class.java) != null ||
                        method.getAnnotation(ModifyArgs::class.java) != null ||
                        method.getAnnotation(ModifyReceiver::class.java) != null ||
                        method.getAnnotation(WrapOperation::class.java) != null ||
                        method.getAnnotation(WrapMethod::class.java) != null ||
                        method.getAnnotation(WrapWithCondition::class.java) != null ||
                        method.getAnnotation(ModifyExpressionValue::class.java) != null ||
                        method.getAnnotation(ModifyVariable::class.java) != null ||
                        method.getAnnotation(Redirect::class.java) != null ||
                        method.getAnnotation(ModifyReturnValue::class.java) != null ||
                        method.getAnnotation(ModifyConstant::class.java) != null
                !isStatic && hasAnnotation
            }

        // 如果没有非静态方法，不需要创建静态字段
        if (!hasNonStaticMethod) {
            return
        }

        // 创建静态字段名
        val singletonFieldName = "\$asmInstance\$${asmInfo.asmClass.simpleName}"
        val mixinType = Type.getType(asmInfo.asmClass)
        val singletonFieldDesc = "L${mixinType.internalName};"

        // 检查字段是否已存在
        val existingField = classNode.fields.find { it.name == singletonFieldName }
        if (existingField != null) {
            return // 字段已存在
        }

        // 创建静态字段
        val fieldNode =
            FieldNode(
                Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_SYNTHETIC,
                singletonFieldName,
                singletonFieldDesc,
                null,
                null,
            )
        classNode.fields.add(fieldNode)
    }

    /**
     * 应用字段声明、校验与修饰符；AddField 决定名称后仍需进入统一修饰符处理。
     */
    private fun applyFields(): Boolean {
        var transformed = false

        for (field in asmInfo.asmClass.declaredFields) {
            val shadowAnnotation = field.getAnnotation(Shadow::class.java)
            val mutableAnnotation = field.getAnnotation(Mutable::class.java)
            val finalAnnotation = field.getAnnotation(Final::class.java)
            val makeVolatile = field.isAnnotationPresent(VolatileField::class.java)
            val asmDeleteAnnotation = field.getAnnotation(AsmDelete::class.java)
            val addFieldAnnotation = field.getAnnotation(AddField::class.java)
            val removeFieldAnnotation = field.getAnnotation(RemoveField::class.java)

            if (asmDeleteAnnotation != null) {
                continue
            }

            if (addFieldAnnotation != null) {
                if (applyAddField(field)) {
                    transformed = true
                }
            } else if (removeFieldAnnotation != null) {
                if (applyRemoveField(field, removeFieldAnnotation)) {
                    transformed = true
                }
                continue
            } else if (shadowAnnotation != null) {
                applyShadowField(field, shadowAnnotation)
            }

            if (mutableAnnotation != null || finalAnnotation != null || makeVolatile) {
                if (applyFieldModifiers(field, mutableAnnotation != null, finalAnnotation != null, makeVolatile)) {
                    transformed = true
                }
            }
        }

        return transformed
    }

    private data class GroupState(
        val annotation: Group,
        val ownerMethodName: String,
        var injectionCount: Int = 0,
    )

    /**
     * 应用 @AddField 添加字段。
     */
    private fun applyAddField(
        field: java.lang.reflect.Field,
    ): Boolean {
        val targetFieldName = MixinMemberNames.fieldTargetName(field)
        val existingField = classNode.fields.find { it.name == targetFieldName }
        if (existingField != null) {
            validateFieldContract(field, existingField, "AddField")
            return false
        }

        classNode.fields.add(
            FieldNode(
                toFieldAccess(field),
                targetFieldName,
                Type.getDescriptor(field.type),
                null,
                null,
            ),
        )
        return true
    }

    private fun toFieldAccess(field: java.lang.reflect.Field): Int {
        var access = field.modifiers and (
            Modifier.PUBLIC or
                Modifier.PRIVATE or
                Modifier.PROTECTED or
                Modifier.STATIC or
                Modifier.FINAL or
                Modifier.VOLATILE or
                Modifier.TRANSIENT
        )

        if (field.isSynthetic) {
            access = access or Opcodes.ACC_SYNTHETIC
        }
        if (field.isEnumConstant) {
            access = access or Opcodes.ACC_ENUM
        }

        return access
    }

    /**
     * 应用 Shadow 字段
     */
    private fun applyShadowField(
        field: java.lang.reflect.Field,
        annotation: Shadow,
    ) {
        val fieldName = field.name
        val targetFieldName = MixinMemberNames.shadowTargetName(annotation.method, fieldName)

        // 查找目标字段
        val targetField = findAccessorTargetField(targetFieldName)
            ?: throw IllegalStateException("Shadow field $targetFieldName not found in $className")

        validateFieldContract(field, targetField.field, "Shadow")
    }

    /** 字段指令保留描述符和 opcode，因此同名字段的类型与 static 属性必须一致。 */
    private fun validateFieldContract(field: java.lang.reflect.Field, targetField: FieldNode, annotationName: String) {
        val declaredType = Type.getType(field.type)
        val targetType = Type.getType(targetField.desc)
        if (declaredType != targetType) {
            throw IllegalStateException(
                "$annotationName field ${targetField.name} type ($declaredType) must match target field type ($targetType)",
            )
        }
        if (Modifier.isStatic(field.modifiers) != (targetField.access and Opcodes.ACC_STATIC != 0)) {
            throw IllegalStateException("$annotationName field ${targetField.name} static modifier must match target field in $className")
        }
    }

    /**
     * 应用 Shadow 方法
     */
    private fun applyShadowMethod(
        method: Method,
        annotation: Shadow,
    ) {
        val methodName = method.name
        val targetMethodName = MixinMemberNames.shadowTargetName(annotation.method, methodName)

        // 验证目标方法是否存在（Shadow 方法只是引用，不需要转换）
        val methodSignature = "$targetMethodName${Type.getMethodDescriptor(method)}"
        val targetMethod = findShadowTargetMethod(methodSignature)
        if (targetMethod == null) {
            throw IllegalStateException("Shadow method $methodSignature not found in $className")
        }
        // JVM 方法描述符不包含 static 信息，单独校验才能避免改写后调用 opcode 与目标不符。
        if (Modifier.isStatic(method.modifiers) != (targetMethod.access and Opcodes.ACC_STATIC != 0)) {
            throw IllegalStateException("Shadow method $methodSignature static modifier must match target method in $className")
        }
    }

    private fun findShadowTargetMethod(methodSignature: String): MethodNode? =
        findTargetMethod(methodSignature) ?: findInheritedShadowTargetMethod(methodSignature)

    private fun findInheritedShadowTargetMethod(methodSignature: String): MethodNode? {
        var parentName = classNode.superName
        val interfaceNames = classNode.interfaces.toMutableList()
        while (parentName != null && parentName != "java/lang/Object") {
            val parentClass = loadParentClass(parentName) ?: return null
            parentClass.methods.find {
                "${it.name}${it.desc}" == methodSignature && isShadowInheritedClassMethodVisible(parentName, it)
            }?.let { return it }
            interfaceNames += parentClass.interfaces
            parentName = parentClass.superName
        }
        return findInterfaceShadowTargetMethod(interfaceNames, methodSignature)
    }

    private fun findInterfaceShadowTargetMethod(
        interfaceNames: List<String>,
        methodSignature: String,
        visited: MutableSet<String> = mutableSetOf(),
    ): MethodNode? {
        for (interfaceName in interfaceNames) {
            if (!visited.add(interfaceName)) {
                continue
            }
            val interfaceClass = loadParentClass(interfaceName) ?: continue
            interfaceClass.methods.find {
                "${it.name}${it.desc}" == methodSignature && isShadowInheritedInterfaceMethodVisible(it)
            }?.let { return it }
            findInterfaceShadowTargetMethod(interfaceClass.interfaces, methodSignature, visited)?.let { return it }
        }
        return null
    }

    private fun isShadowInheritedInterfaceMethodVisible(method: MethodNode): Boolean =
        (method.access and (Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC)) == 0

    private fun isShadowInheritedClassMethodVisible(
        owner: String,
        method: MethodNode,
    ): Boolean = isInheritedClassMemberVisible(owner, method.access)

    /**
     * 应用字段修饰符
     */
    private fun applyFieldModifiers(
        field: java.lang.reflect.Field,
        mutable: Boolean,
        final: Boolean,
        makeVolatile: Boolean,
    ): Boolean {
        val targetFieldName = MixinMemberNames.fieldTargetName(field)
        val targetField = if (makeVolatile) {
            // JVM 字段由名字和描述符共同标识，拒绝把 volatile 加到同名的另一字段。
            classNode.fields.singleOrNull { it.name == targetFieldName && it.desc == Type.getDescriptor(field.type) }
                ?: error("VolatileField requires a declared field $className.$targetFieldName:${Type.getDescriptor(field.type)}")
        } else {
            classNode.fields.find { it.name == targetFieldName } ?: return false
        }
        if (makeVolatile) {
            validateFieldContract(field, targetField, "VolatileField")
            check(classNode.access and Opcodes.ACC_INTERFACE == 0) { "Interface field $className.$targetFieldName cannot be volatile" }
        }
        // 接口字段必须保持 public static final；与继承字段一致，Mutable 不改写接口声明。
        if (classNode.access and Opcodes.ACC_INTERFACE != 0) return false
        val originalAccess = targetField.access
        var access = originalAccess
        if (mutable) access = access and Opcodes.ACC_FINAL.inv()
        if (final) access = access or Opcodes.ACC_FINAL
        if (makeVolatile) access = access or Opcodes.ACC_VOLATILE
        // JVM 禁止 final 与 volatile 共存；保留明确的转换错误，不输出无法加载的 class。
        if (access and Opcodes.ACC_FINAL != 0 && access and Opcodes.ACC_VOLATILE != 0) {
            throw IllegalStateException("Field $targetFieldName in $className cannot be both final and volatile")
        }
        targetField.access = access
        return access != originalAccess
    }

    /**
     * 应用 @ModifyConstant 修改常量
     */
    private fun applyModifyConstant(
        method: Method,
        annotation: ModifyConstant,
    ): Boolean {
        val (targetMethod, methodSignature) = resolveModifyConstantTargetMethod(method, annotation)
        val injector =
            AsmInjectorFactory.createModifyConstantInjector(
                method,
                asmInfo,
                if (annotation.constant.isEmpty()) null else annotation.constant,
                annotation.ordinal,
                annotation.slice,
            )
        val injectionCount = injector.injectCount(targetMethod)
        if (annotation.require > 0 || annotation.allow >= 0 || annotation.expect != 1) {
            return requireModifyConstantCount(
                injectionCount,
                annotation,
                method,
                methodSignature,
            )
        }
        // 未指定 constant 仅表示按类型匹配任意常量，未分组处理器仍必须遵守默认命中契约。
        return requireInjectorMatched(
            injectionCount,
            "@ModifyConstant",
            method,
            methodSignature,
        )
    }

    private fun resolveModifyConstantTargetMethod(
        method: Method,
        annotation: ModifyConstant,
    ): Pair<MethodNode, String> {
        if (annotation.method.isNotEmpty()) {
            val methodSignature = annotation.method
            return requireTargetMethod(methodSignature) to methodSignature
        }

        val compatibleTargets =
            classNode.methods.filter { candidate ->
                candidate.name == method.name &&
                    hasCompatibleModifyConstantCandidate(method, annotation, candidate)
            }

        if (compatibleTargets.isEmpty()) {
            throw IllegalStateException(buildMissingTargetMethodMessage(method.name))
        }
        if (compatibleTargets.size > 1) {
            val candidates = compatibleTargets.joinToString(", ") { "${it.name}${it.desc}" }
            throw IllegalStateException(
                "@ModifyConstant handler ${method.name} matches multiple target methods in $className: [$candidates]. " +
                    "Specify method explicitly to disambiguate.",
            )
        }

        val targetMethod = compatibleTargets.single()
        return targetMethod to "${targetMethod.name}${targetMethod.desc}"
    }

    private fun hasCompatibleModifyConstantCandidate(
        handlerMethod: Method,
        annotation: ModifyConstant,
        targetMethod: MethodNode,
    ): Boolean {
        // Slice 边界属于用户配置错误时必须保留原始异常，不能降级成“目标方法不兼容”。
        val candidateTypes = collectModifyConstantCandidateTypes(targetMethod, annotation)
        return candidateTypes.any { candidate ->
            validateModifyConstantHandlerSignature(handlerMethod, targetMethod, candidate.type, candidate.nullConstant)
        }
    }

    private fun collectModifyConstantCandidateTypes(
        targetMethod: MethodNode,
        annotation: ModifyConstant,
    ): List<ModifyConstantCandidate> {
        val requestedValue = annotation.constant.ifEmpty { null }
        val insns = targetMethod.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) =
            SliceBoundaryResolver.resolveRange(
                insns,
                annotation.slice,
                "@ModifyConstant",
                SliceBoundaryResolver.MODIFY_CONSTANT_BOUNDARIES,
            )
        val candidates = mutableListOf<ModifyConstantCandidate>()

        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            if (!BytecodeUtil.isConstant(insn)) {
                continue
            }
            if (requestedValue != null && !matchesModifyConstantValue(insn, BytecodeUtil.getConstant(insn), requestedValue)) {
                continue
            }
            val constantType = resolveModifyConstantType(insn, requestedValue) ?: continue
            candidates.add(ModifyConstantCandidate(constantType, BytecodeUtil.getConstant(insn) == null))
        }

        return candidates
    }

    private fun matchesModifyConstantValue(
        insn: AbstractInsnNode,
        constant: Any?,
        value: String,
    ): Boolean {
        if (constant == null) {
            return value == "null"
        }
        if (value == "true" || value == "false") {
            return isModifyConstantBooleanInsn(insn, value == "true")
        }

        return when (constant) {
            is Int -> constant.toString() == value
            is Long -> constant.toString() == value
            is Float -> constant.toString() == value
            is Double -> constant.toString() == value
            is String -> constant == value
            is Type -> {
                if (constant.sort == Type.METHOD) {
                    constant.descriptor == value
                } else {
                    constant.internalName == value.replace('.', '/')
                }
            }
            is Handle -> "${constant.owner}.${constant.name}${constant.desc}" == value
            is ConstantDynamic -> constant.name == value || "${constant.name}:${constant.descriptor}" == value
            else -> false
        }
    }

    private fun isModifyConstantBooleanInsn(
        insn: AbstractInsnNode,
        expected: Boolean,
    ): Boolean =
        (expected && insn.opcode == Opcodes.ICONST_1) ||
            (!expected && insn.opcode == Opcodes.ICONST_0)

    private fun resolveModifyConstantType(
        insn: AbstractInsnNode,
        requestedValue: String?,
    ): Type? {
        if (requestedValue != null &&
            (requestedValue == "true" || requestedValue == "false") &&
            isModifyConstantBooleanInsn(insn, requestedValue == "true")
        ) {
            return Type.BOOLEAN_TYPE
        }
        return BytecodeUtil.getConstantType(insn)
    }

    private fun validateModifyConstantHandlerSignature(
        handlerMethod: Method,
        targetMethod: MethodNode,
        constantType: Type,
        nullConstant: Boolean,
    ): Boolean {
        val handlerParamTypes = Type.getArgumentTypes(handlerMethod)
        if (handlerParamTypes.isEmpty()) {
            return false
        }

        val acceptsConstant =
            if (nullConstant) {
                handlerParamTypes[0].isReferenceType()
            } else {
                isModifyConstantParameterCompatible(constantType, handlerParamTypes[0])
            }
        if (!acceptsConstant) {
            return false
        }

        val handlerReturnType = Type.getReturnType(handlerMethod)
        if (!isModifyConstantReturnCompatible(constantType, handlerReturnType, handlerMethod.returnType)) {
            return false
        }

        val targetParamTypes = Type.getArgumentTypes(targetMethod.desc)
        val requestedTargetParamCount = handlerParamTypes.size - 1
        if (requestedTargetParamCount > targetParamTypes.size) {
            return false
        }

        for (index in 0 until requestedTargetParamCount) {
            val expected = targetParamTypes[index]
            val actual = handlerParamTypes[index + 1]
            if (!isModifyConstantParameterCompatible(expected, actual)) {
                return false
            }
        }

        return true
    }

    private fun isModifyConstantParameterCompatible(
        expected: Type,
        actual: Type,
    ): Boolean {
        if (expected == actual) {
            return true
        }
        if (!expected.isReferenceType() || !actual.isReferenceType()) {
            return false
        }
        if (actual.sort == Type.OBJECT &&
            (actual.internalName == "java/lang/Object" || actual.internalName == "kotlin/Any")
        ) {
            return true
        }
        return runCatching {
            val expectedClass = loadReferenceClass(expected)
            loadReferenceClass(actual).isAssignableFrom(expectedClass)
        }.getOrDefault(false)
    }

    private fun isModifyConstantReturnCompatible(
        constantType: Type,
        handlerReturnType: Type,
        handlerReturnClass: Class<*>,
    ): Boolean {
        if (constantType == handlerReturnType) {
            return true
        }
        if (handlerReturnType == Type.VOID_TYPE) {
            return false
        }
        if (!constantType.isReferenceType() || !handlerReturnType.isReferenceType()) {
            return false
        }
        if (handlerReturnType.sort == Type.OBJECT &&
            (handlerReturnType.internalName == "java/lang/Object" || handlerReturnType.internalName == "kotlin/Any")
        ) {
            return true
        }
        return runCatching {
            val constantClass = loadReferenceClass(constantType)
            constantClass.isAssignableFrom(handlerReturnClass)
        }.getOrDefault(false)
    }

    private data class ModifyConstantCandidate(
        val type: Type,
        val nullConstant: Boolean,
    )

    /**
     * 应用 @Accessor 访问器
     */
    private fun applyAccessor(
        method: Method,
        annotation: Accessor,
    ): Boolean {
        val targetFieldName =
            if (annotation.value.isEmpty()) {
                // 从方法名推断字段名
                inferFieldNameFromMethod(method.name)
            } else {
                annotation.value
            }

        val targetField =
            findAccessorTargetField(targetFieldName)
                ?: throw IllegalStateException("Accessor target field $targetFieldName not found in $className")

        // 生成访问器方法
        val accessorMethod = generateAccessorMethod(method, targetField, targetFieldName)
        ensureGeneratedMethodAbsent(accessorMethod.name, accessorMethod.desc)
        classNode.methods.add(accessorMethod)

        return true
    }

    private fun findAccessorTargetField(fieldName: String): AccessorTargetField? {
        classNode.fields.find { it.name == fieldName }?.let {
            return AccessorTargetField(
                className,
                it,
                isInterfaceOwner = classNode.access and Opcodes.ACC_INTERFACE != 0,
                wasFinalAtTransformStart = wasFinalAtTransformStart(className, it),
            )
        }
        return findInheritedAccessorTargetField(fieldName)
    }

    private fun findInheritedAccessorTargetField(fieldName: String): AccessorTargetField? {
        var parentName = classNode.superName
        val interfaceNames = classNode.interfaces.toMutableList()
        while (parentName != null && parentName != "java/lang/Object") {
            val parentClass = loadParentClass(parentName) ?: return null
            parentClass.fields.find { it.name == fieldName && isAccessorInheritedFieldVisible(parentName, it) }?.let {
                return AccessorTargetField(
                    parentClass.name,
                    it,
                    isInterfaceOwner = false,
                    wasFinalAtTransformStart = wasFinalAtTransformStart(parentClass.name, it),
                )
            }
            interfaceNames += parentClass.interfaces
            parentName = parentClass.superName
        }
        return findInterfaceAccessorTargetField(interfaceNames, fieldName)
    }

    private fun findInterfaceAccessorTargetField(
        interfaceNames: List<String>,
        fieldName: String,
        visited: MutableSet<String> = mutableSetOf(),
    ): AccessorTargetField? {
        for (interfaceName in interfaceNames) {
            if (!visited.add(interfaceName)) {
                continue
            }
            val interfaceClass = loadParentClass(interfaceName) ?: continue
            interfaceClass.fields.find { it.name == fieldName && isAccessorInheritedInterfaceFieldVisible(it) }?.let {
                return AccessorTargetField(
                    interfaceName,
                    it,
                    isInterfaceOwner = true,
                    wasFinalAtTransformStart = wasFinalAtTransformStart(interfaceName, it),
                )
            }
            findInterfaceAccessorTargetField(interfaceClass.interfaces, fieldName, visited)?.let { return it }
        }
        return null
    }

    private fun wasFinalAtTransformStart(
        owner: String,
        field: FieldNode,
    ): Boolean {
        val fieldAccess =
            if (owner == className) {
                originalFieldAccessBySignature["${field.name}:${field.desc}"] ?: field.access
            } else {
                field.access
            }
        return (fieldAccess and Opcodes.ACC_FINAL) != 0
    }

    private fun isAccessorInheritedFieldVisible(
        owner: String,
        field: FieldNode,
    ): Boolean = isInheritedClassMemberVisible(owner, field.access)

    private fun isAccessorInheritedInterfaceFieldVisible(field: FieldNode): Boolean =
        (field.access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC)) ==
            (Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC)

    private fun isInheritedClassMemberVisible(
        owner: String,
        access: Int,
    ): Boolean {
        if ((access and Opcodes.ACC_PRIVATE) != 0) {
            return false
        }
        if ((access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_PROTECTED)) != 0) {
            return true
        }
        // package-private 成员只在同一 JVM internal package 内可见；跨包子类不能桥接访问。
        return internalPackageName(owner) == internalPackageName(className)
    }

    private fun internalPackageName(internalName: String): String =
        internalName.substringBeforeLast('/', missingDelimiterValue = "")

    /**
     * 应用 @Invoker 调用器
     */
    private fun applyInvoker(
        method: Method,
        annotation: Invoker,
    ): Boolean {
        val targetMethodName =
            if (annotation.value.isEmpty()) {
                // 从方法名推断目标方法名
                inferMethodNameFromInvoker(method.name)
            } else {
                annotation.value
            }

        val targetMethod =
            if (targetMethodName == "<init>") {
                val constructorSignature = buildConstructorSignature(method)
                findTargetMethod(constructorSignature)?.let {
                    InvokerTargetMethod(className, it, isInterfaceOwner = false)
                }
                    ?: throw IllegalStateException("Invoker target constructor $constructorSignature not found in $className")
            } else {
                val methodSignature = "$targetMethodName${Type.getMethodDescriptor(method)}"
                findInvokerTargetMethod(methodSignature)
                    ?: throw IllegalStateException("Invoker target method $targetMethodName not found in $className")
            }

        // 生成调用器方法
        val invokerMethod = generateInvokerMethod(method, targetMethod, targetMethodName)
        ensureGeneratedMethodAbsent(invokerMethod.name, invokerMethod.desc)
        classNode.methods.add(invokerMethod)

        return true
    }

    /**
     * 从方法名推断字段名
     */
    private fun inferFieldNameFromMethod(methodName: String): String {
        // 支持 get/set/is 前缀
        return when {
            methodName.startsWith("get") && methodName.length > 3 -> {
                decapitalizeAccessorSuffix(methodName.substring(3))
            }
            methodName.startsWith("set") && methodName.length > 3 -> {
                decapitalizeAccessorSuffix(methodName.substring(3))
            }
            methodName.startsWith("is") && methodName.length > 2 -> {
                decapitalizeAccessorSuffix(methodName.substring(2))
            }
            else -> methodName
        }
    }

    /**
     * 按 JavaBeans/Mixin 的 acronym 规则还原访问器后缀，避免 `getURL` 被误推断为 `uRL`。
     */
    private fun decapitalizeAccessorSuffix(suffix: String): String =
        if (suffix.length >= 2 && suffix[0].isUpperCase() && suffix[1].isUpperCase()) {
            suffix
        } else {
            suffix[0].lowercaseChar() + suffix.substring(1)
        }

    /**
     * 从调用器方法名推断目标方法名
     */
    private fun inferMethodNameFromInvoker(methodName: String): String {
        // 支持 call/invoke 前缀
        return when {
            methodName.startsWith("call") && methodName.length > 4 -> {
                decapitalizeAccessorSuffix(methodName.substring(4))
            }
            methodName.startsWith("invoke") && methodName.length > 6 -> {
                decapitalizeAccessorSuffix(methodName.substring(6))
            }
            else -> methodName
        }
    }

    private fun findInvokerTargetMethod(methodSignature: String): InvokerTargetMethod? =
        findTargetMethod(methodSignature)?.let {
            InvokerTargetMethod(
                owner = className,
                method = it,
                isInterfaceOwner = (classNode.access and Opcodes.ACC_INTERFACE) != 0,
            )
        } ?: findInheritedInvokerTargetMethod(methodSignature)

    private fun findInheritedInvokerTargetMethod(methodSignature: String): InvokerTargetMethod? {
        var parentName = classNode.superName
        val interfaceNames = classNode.interfaces.toMutableList()
        while (parentName != null && parentName != "java/lang/Object") {
            val parentClass = loadParentClass(parentName) ?: return null
            val parentMethod = parentClass.methods.find { "${it.name}${it.desc}" == methodSignature }
            if (parentMethod != null && isInvokerInheritedMethodVisible(parentName, parentMethod)) {
                return InvokerTargetMethod(parentName, parentMethod, isInterfaceOwner = false)
            }
            interfaceNames += parentClass.interfaces
            parentName = parentClass.superName
        }
        return findInterfaceInvokerTargetMethod(interfaceNames, methodSignature)
    }

    private fun findInterfaceInvokerTargetMethod(
        interfaceNames: List<String>,
        methodSignature: String,
        visited: MutableSet<String> = mutableSetOf(),
    ): InvokerTargetMethod? {
        for (interfaceName in interfaceNames) {
            if (!visited.add(interfaceName)) {
                continue
            }
            val interfaceClass = loadParentClass(interfaceName) ?: continue
            val interfaceMethod = interfaceClass.methods.find { "${it.name}${it.desc}" == methodSignature }
            if (interfaceMethod != null && isInvokerInheritedInterfaceMethodVisible(interfaceMethod)) {
                return InvokerTargetMethod(interfaceName, interfaceMethod, isInterfaceOwner = true)
            }
            findInterfaceInvokerTargetMethod(interfaceClass.interfaces, methodSignature, visited)?.let { return it }
        }
        return null
    }

    private fun isInvokerInheritedMethodVisible(
        owner: String,
        method: MethodNode,
    ): Boolean = isInheritedClassMemberVisible(owner, method.access)

    private fun isInvokerInheritedInterfaceMethodVisible(method: MethodNode): Boolean =
        (method.access and (Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC)) == 0

    private data class InvokerTargetMethod(
        val owner: String,
        val method: MethodNode,
        val isInterfaceOwner: Boolean,
    )

    /**
     * 生成访问器方法
     */
    private fun generateAccessorMethod(
        asmMethod: Method,
        targetField: AccessorTargetField,
        fieldName: String,
    ): MethodNode {
        val isGetter = asmMethod.parameterCount == 0
        val fieldNode = targetField.field
        val isStatic = (fieldNode.access and Opcodes.ACC_STATIC) != 0
        val fieldType = Type.getType(fieldNode.desc)
        val asmMethodStatic =
            java.lang.reflect.Modifier
                .isStatic(asmMethod.modifiers)

        // 验证访问器方法签名
        if (isGetter) {
            // Getter 必须返回字段类型且无参数
            val returnType = Type.getReturnType(asmMethod)
            if (returnType != fieldType) {
                throw IllegalStateException("Accessor getter return type ($returnType) must match field type ($fieldType)")
            }
        } else {
            if (targetField.isInterfaceOwner) {
                throw IllegalStateException("Accessor setter cannot target interface field $fieldName")
            }
            // Setter 必须返回 void 且有一个参数
            val returnType = Type.getReturnType(asmMethod)
            if (returnType != Type.VOID_TYPE) {
                throw IllegalStateException("Accessor setter must return void")
            }
            if (asmMethod.parameterCount != 1) {
                throw IllegalStateException("Accessor setter must take exactly 1 argument")
            }
            val paramType = Type.getType(asmMethod.parameterTypes[0])
            if (paramType != fieldType) {
                throw IllegalStateException("Accessor setter parameter type ($paramType) must match field type ($fieldType)")
            }
        }

        // 检查静态性匹配
        if (asmMethodStatic != isStatic) {
            throw IllegalStateException("Accessor method static modifier must match target field static modifier")
        }

        val methodNode =
            MethodNode(
                (Opcodes.ACC_PUBLIC or Opcodes.ACC_SYNTHETIC) or (if (isStatic) Opcodes.ACC_STATIC else 0),
                asmMethod.name,
                Type.getMethodDescriptor(asmMethod),
                null,
                null,
            )

        val il = InsnList()

        if (isGetter) {
            // Getter: 加载字段值并返回
            if (isStatic) {
                il.add(FieldInsnNode(Opcodes.GETSTATIC, targetField.owner, fieldName, fieldNode.desc))
            } else {
                il.add(VarInsnNode(Opcodes.ALOAD, 0))
                il.add(FieldInsnNode(Opcodes.GETFIELD, targetField.owner, fieldName, fieldNode.desc))
            }
            il.add(InstructionUtil.makeReturn(fieldType))
        } else {
            // Setter: 接收参数并设置字段值
            val mutable = asmMethod.isAnnotationPresent(Mutable::class.java)
            val finalField = targetField.wasFinalAtTransformStart || (fieldNode.access and Opcodes.ACC_FINAL) != 0
            if (finalField) {
                if (!mutable) {
                    throw IllegalStateException("Accessor setter for final field $fieldName requires @Mutable")
                }
                if (targetField.owner != className) {
                    throw IllegalStateException("Accessor setter cannot make inherited final field $fieldName mutable")
                }
                // final 字段只能在声明类初始化阶段写入；@Mutable 必须先移除目标类自身字段的 final 标志。
                fieldNode.access = fieldNode.access and Opcodes.ACC_FINAL.inv()
            }

            if (isStatic) {
                il.add(InstructionUtil.loadParam(fieldType, 0))
                il.add(FieldInsnNode(Opcodes.PUTSTATIC, targetField.owner, fieldName, fieldNode.desc))
            } else {
                il.add(VarInsnNode(Opcodes.ALOAD, 0))
                il.add(InstructionUtil.loadParam(fieldType, 1))
                il.add(FieldInsnNode(Opcodes.PUTFIELD, targetField.owner, fieldName, fieldNode.desc))
            }
            il.add(InsnNode(Opcodes.RETURN))
        }

        methodNode.instructions = il
        val fieldSize = if (fieldType.sort == Type.LONG || fieldType.sort == Type.DOUBLE) 2 else 1
        methodNode.maxLocals = fieldSize + (if (isStatic) 0 else 1)
        methodNode.maxStack = fieldSize + (if (isStatic) 0 else 1)

        return methodNode
    }

    private data class AccessorTargetField(
        val owner: String,
        val field: FieldNode,
        val isInterfaceOwner: Boolean,
        val wasFinalAtTransformStart: Boolean,
    )

    /**
     * 生成调用器方法
     */
    private fun generateInvokerMethod(
        asmMethod: Method,
        targetMethod: InvokerTargetMethod,
        methodName: String,
    ): MethodNode {
        if (methodName == "<init>") {
            return generateConstructorInvokerMethod(asmMethod, targetMethod.method)
        }

        val targetMethodNode = targetMethod.method
        val isStatic = (targetMethodNode.access and Opcodes.ACC_STATIC) != 0
        val asmMethodStatic =
            java.lang.reflect.Modifier
                .isStatic(asmMethod.modifiers)
        val paramTypes = Type.getArgumentTypes(targetMethodNode.desc)
        val returnType = Type.getReturnType(targetMethodNode.desc)
        val isInterface = targetMethod.isInterfaceOwner
        val isPrivate = (targetMethodNode.access and Opcodes.ACC_PRIVATE) != 0
        val isSynthetic = (targetMethodNode.access and Opcodes.ACC_SYNTHETIC) != 0

        // 验证方法签名匹配
        val asmParamTypes = Type.getArgumentTypes(asmMethod)
        val asmReturnType = Type.getReturnType(asmMethod)
        if (!asmParamTypes.contentEquals(paramTypes) || asmReturnType != returnType) {
            throw IllegalStateException("Invoker method signature must match target method signature")
        }

        // 检查静态性匹配（构造函数除外）
        if (methodName != "<init>" && asmMethodStatic != isStatic) {
            throw IllegalStateException("Invoker method static modifier must match target method static modifier")
        }

        val methodNode =
            MethodNode(
                (Opcodes.ACC_PUBLIC or Opcodes.ACC_SYNTHETIC) or (if (asmMethodStatic) Opcodes.ACC_STATIC else 0),
                asmMethod.name,
                Type.getMethodDescriptor(asmMethod),
                null,
                null,
            )

        val il = InsnList()

        // 加载参数
        if (!isStatic && methodName != "<init>") {
            il.add(VarInsnNode(Opcodes.ALOAD, 0))
        }

        var varIndex = if (isStatic || methodName == "<init>") 0 else 1
        for (paramType in paramTypes) {
            il.add(InstructionUtil.loadParam(paramType, varIndex))
            varIndex += if (paramType.sort == Type.LONG || paramType.sort == Type.DOUBLE) 2 else 1
        }

        // 调用目标方法
        val opcode =
            when {
                isStatic -> Opcodes.INVOKESTATIC
                methodName == "<init>" -> Opcodes.INVOKESPECIAL
                isInterface -> {
                    if (isPrivate) Opcodes.INVOKESPECIAL else Opcodes.INVOKEINTERFACE
                }
                isPrivate -> Opcodes.INVOKESPECIAL
                else -> Opcodes.INVOKEVIRTUAL
            }

        il.add(
            MethodInsnNode(
                opcode,
                targetMethod.owner,
                methodName,
                targetMethodNode.desc,
                isInterface,
            ),
        )

        // 返回
        il.add(InstructionUtil.makeReturn(returnType))

        methodNode.instructions = il
        methodNode.maxLocals = varIndex
        // 计算 maxStack: 参数 + 实例（如果不是静态） + 返回值（如果不是 void）
        var maxStack =
            paramTypes.sumOf { if (it.sort == Type.LONG || it.sort == Type.DOUBLE) 2 else 1 } +
                (if (isStatic || methodName == "<init>") 0 else 1)
        if (returnType != Type.VOID_TYPE) {
            maxStack += if (returnType.sort == Type.LONG || returnType.sort == Type.DOUBLE) 2 else 1
        }
        methodNode.maxStack = maxStack

        return methodNode
    }

    /**
     * 构建构造器调用器目标签名。
     *
     * `@Invoker("<init>")` 的 ASM 方法返回类型用于生成工厂方法签名，目标构造器本身始终返回 `void`。
     */
    private fun buildConstructorSignature(asmMethod: Method): String {
        val argumentDesc = Type.getArgumentTypes(asmMethod).joinToString(separator = "") { it.descriptor }
        return "<init>($argumentDesc)V"
    }

    /**
     * 生成构造器调用器方法。
     *
     * 构造器调用器会在目标类中生成一个静态工厂方法，创建目标类实例并调用匹配构造器。
     */
    private fun generateConstructorInvokerMethod(
        asmMethod: Method,
        targetMethod: MethodNode,
    ): MethodNode {
        if (!java.lang.reflect.Modifier.isStatic(asmMethod.modifiers)) {
            throw IllegalStateException("Constructor invoker method must be static")
        }

        val asmParamTypes = Type.getArgumentTypes(asmMethod)
        val constructorParamTypes = Type.getArgumentTypes(targetMethod.desc)
        if (!asmParamTypes.contentEquals(constructorParamTypes)) {
            throw IllegalStateException("Constructor invoker parameters must match target constructor parameters")
        }

        val returnType = Type.getReturnType(asmMethod)
        if (!isConstructorInvokerReturnTypeAllowed(returnType)) {
            throw IllegalStateException("Constructor invoker return type must be $className, a declared supertype, or java/lang/Object")
        }

        val methodNode =
            MethodNode(
                Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_SYNTHETIC,
                asmMethod.name,
                Type.getMethodDescriptor(asmMethod),
                null,
                null,
            )
        val il = InsnList()
        il.add(TypeInsnNode(Opcodes.NEW, className))
        il.add(InsnNode(Opcodes.DUP))

        var varIndex = 0
        for (paramType in constructorParamTypes) {
            il.add(InstructionUtil.loadParam(paramType, varIndex))
            varIndex += paramType.size
        }

        il.add(MethodInsnNode(Opcodes.INVOKESPECIAL, className, "<init>", targetMethod.desc, false))
        il.add(InsnNode(Opcodes.ARETURN))

        methodNode.instructions = il
        methodNode.maxLocals = varIndex
        methodNode.maxStack = 2 + constructorParamTypes.sumOf { it.size }

        return methodNode
    }

    private fun isConstructorInvokerReturnTypeAllowed(returnType: Type): Boolean {
        if (returnType.sort != Type.OBJECT) {
            return false
        }
        if (returnType.internalName == className ||
            returnType.internalName == "java/lang/Object" ||
            returnType.internalName == classNode.superName ||
            classNode.interfaces.contains(returnType.internalName)
        ) {
            return true
        }
        return runCatching {
            val returnClass = loadReferenceClass(returnType)
            constructorInvokerDeclaredSupertypes().any { returnClass.isAssignableFrom(it) }
        }.getOrDefault(false)
    }

    private fun constructorInvokerDeclaredSupertypes(): List<Class<*>> {
        val classLoader = asmInfo.asmClass.classLoader ?: ClassLoader.getSystemClassLoader()
        return sequenceOf(classNode.superName)
            .plus(classNode.interfaces.asSequence())
            .filter { it != null && it != "java/lang/Object" }
            .map { it!!.replace('/', '.') }
            .mapNotNull { runCatching { Class.forName(it, false, classLoader) }.getOrNull() }
            .toList()
    }

    private fun ensureGeneratedMethodAbsent(
        methodName: String,
        methodDesc: String,
    ) {
        val existingMethod = classNode.methods.find { it.name == methodName && it.desc == methodDesc }
        if (existingMethod != null) {
            throw IllegalStateException("Generated method $methodName$methodDesc already exists in $className")
        }
    }

    /**
     * 应用 @AsmInject 注入并验证实际生成的显式参数读取。
     *
     * 注意：此方法由 applyAsm() 按照特定顺序调用：
     * 1. 第一轮：RETURN 和 TAIL 注入
     * 2. 第二轮：其他注入（如 INVOKE）
     * 3. 第三轮：HEAD 注入
     * 4. 第四轮：EXCEPTION_EXIT 包裹当前方法
     *
     * 这个顺序确保了当 HEAD 注入取消方法时，RETURN 注入不会被执行。
     *
     * @param method handler 反射方法
     * @param annotation 注入与命中数配置
     * @param copyMethodNames 当前 Mixin 中 Copy 方法的目标名称映射
     * @return 至少命中一次且满足命中数约束时返回 true
     * @throws IllegalStateException 目标无法唯一确定、绑定不兼容或命中数违反约束
     */
    private fun applyInject(
        method: Method,
        annotation: AsmInject,
        copyMethodNames: Map<String, String>,
    ): Boolean {
        ParameterMapper.validateFieldBindings(method, classNode)
        val (targetMethod, methodSignature) = resolveAsmInjectTargetMethod(method, annotation, copyMethodNames)

        // 如果设置了 inline=true，则内联 ASM 方法的字节码
        val injectionCount =
            if (annotation.inline) {
                injectInlineCode(targetMethod, method, annotation, copyMethodNames)
            } else {
                // 否则使用普通的注入器在指定位置注入代码
                val injector = AsmInjectorFactory.createInjector(annotation.target, method, injectionInfo())
                injector.injectCount(targetMethod)
            }

        ParameterBindingValidator.validate(targetMethod, classNode, method.declaringClass.classLoader)
        return requireAsmInjectCount(
            injectionCount,
            annotation,
            method,
            methodSignature,
        )
    }

    private fun resolveAsmInjectTargetMethod(
        method: Method,
        annotation: AsmInject,
        copyMethodNames: Map<String, String>,
    ): Pair<MethodNode, String> {
        if (annotation.method.isNotEmpty()) {
            val methodSignature = annotation.method
            return requireTargetMethod(methodSignature) to methodSignature
        }

        val compatibleTargets =
            classNode.methods.filter { candidate ->
                candidate.name == method.name &&
                    hasCompatibleAsmInjectCandidate(method, annotation, copyMethodNames, candidate)
            }

        if (compatibleTargets.isEmpty()) {
            throw IllegalStateException(buildMissingTargetMethodMessage(method.name))
        }
        if (compatibleTargets.size > 1) {
            val candidates = compatibleTargets.joinToString(", ") { "${it.name}${it.desc}" }
            throw IllegalStateException(
                "@AsmInject handler ${method.name} matches multiple target methods in $className: [$candidates]. " +
                    "Specify method explicitly to disambiguate.",
            )
        }

        val targetMethod = compatibleTargets.single()
        return targetMethod to "${targetMethod.name}${targetMethod.desc}"
    }

    private fun hasCompatibleAsmInjectCandidate(
        method: Method,
        annotation: AsmInject,
        copyMethodNames: Map<String, String>,
        targetMethod: MethodNode,
    ): Boolean =
        runAutoTargetInferenceCandidateCheck {
            val clone = cloneTargetMethod(targetMethod)
            val count = if (annotation.inline) {
                injectInlineCode(clone, method, annotation, copyMethodNames)
            } else {
                val injector = AsmInjectorFactory.createInjector(annotation.target, method, injectionInfo())
                injector.injectCount(clone)
            }
            ParameterBindingValidator.validate(clone, classNode, method.declaringClass.classLoader)
            count > 0
        }

    /** 真实注入和候选试注入共享元数据来源，不把本次的可变 ClassNode 放回注册表缓存。 */
    private fun injectionInfo(): AsmInfo = asmInfo.copy().also {
        it.targetClassName = classNode.name
        it.asmClassBytes = asmInfo.asmClassBytes
        it.targetClassNode = classNode
    }

    /**
     * 内联 ASM 方法的字节码到目标方法
     *
     * 注意：此方法也遵循 applyAsm() 的处理顺序：
     * - RETURN/TAIL 注入在 HEAD 注入之前处理
     * - 因此 RETURN 注入只会处理原始的 RETURN 指令，不会处理 HEAD 注入创建的 RETURN 指令
     */
    private fun injectInlineCode(
        target: MethodNode,
        asmMethod: Method,
        annotation: AsmInject,
        copyMethodNames: Map<String, String>,
    ): Int {
        val inlineCode =
            InlineCodeGenerator.inlineMethodCode(
                target,
                asmMethod,
                asmInfo,
                className,
                copyMethodNames,
            )

        // 根据注入点位置插入代码
        return when (annotation.target) {
            InjectionPoint.HEAD -> {
                // 在方法开头插入
                // 注意：HEAD 注入在最后处理，所以此时 RETURN 注入已经完成
                if (target.instructions.size() == 0) {
                    addInlineCode(target, inlineCode)
                } else {
                    insertInlineCodeBefore(target, target.instructions.first, inlineCode)
                }
                1
            }
            InjectionPoint.TAIL -> {
                // 沿用内联 TAIL 的首个 RETURN 语义。
                // 注意：TAIL 注入在第一轮处理，只处理原始的 RETURN 指令
                val insns = target.instructions.toArray()
                var injectionCount = 0
                for (insn in insns) {
                    if (insn is InsnNode && insn.opcode in RETURN_OPS) {
                        insertInlineCodeBefore(target, insn, inlineCode)
                        injectionCount = 1
                        break
                    }
                }
                // 如果没有找到 RETURN，在末尾添加
                if (injectionCount == 0) {
                    addInlineCode(target, inlineCode)
                    injectionCount = 1
                }
                injectionCount
            }
            InjectionPoint.RETURN -> {
                // 在每个 RETURN 之前插入
                // 注意：RETURN 注入在第一轮处理，只处理原始的 RETURN 指令
                // HEAD 注入创建的 RETURN 指令不会被处理（因为 HEAD 注入在 RETURN 注入之后执行）
                val insns = target.instructions.toArray()
                var injectionCount = 0
                var matchedOrdinal = 0
                for (insn in insns) {
                    if (insn is InsnNode && insn.opcode in RETURN_OPS) {
                        val currentOrdinal = matchedOrdinal++
                        if (annotation.ordinal >= 0 && annotation.ordinal != currentOrdinal) continue
                        // 为每个 RETURN 创建新的指令列表副本
                        insertInlineCodeBefore(target, insn, inlineCode.deepCopy())
                        injectionCount++
                    }
                }
                injectionCount
            }
            else -> error("${annotation.target} does not support inline handlers: ${asmMethod.name}")
        }
    }

    private fun addInlineCode(
        target: MethodNode,
        inlineCode: InlineCodeGenerator.InlineCode,
    ) {
        target.instructions.add(inlineCode.instructions)
        addInlineTryCatchBlocks(target, inlineCode)
    }

    private fun insertInlineCodeBefore(
        target: MethodNode,
        location: AbstractInsnNode,
        inlineCode: InlineCodeGenerator.InlineCode,
    ) {
        target.instructions.insertBefore(location, inlineCode.instructions)
        addInlineTryCatchBlocks(target, inlineCode)
    }

    private fun addInlineTryCatchBlocks(
        target: MethodNode,
        inlineCode: InlineCodeGenerator.InlineCode,
    ) {
        // 内联体的局部 catch 必须先于包围它的目标 catch 和 EXCEPTION_EXIT，避免异常被外层抢先捕获。
        // label 引用已插入的同一批节点；两组异常表内部的原有优先级保持不变。
        target.tryCatchBlocks.addAll(0, inlineCode.tryCatchBlocks)
    }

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

    /**
     * 应用 @ModifyArg 修改参数
     */
    private fun applyModifyArg(
        method: Method,
        annotation: ModifyArg,
    ): Boolean {
        val target = resolveModifyArgTargetMethod(method, annotation)
        val injector = AsmInjectorFactory.createModifyArgInjector(
            method,
            asmInfo,
            target.index,
            annotation.at,
            annotation.ordinal,
            annotation.slice,
        )
        val injectionCount = injector.injectCount(target.method)
        if (annotation.require > 0 || annotation.allow >= 0 || annotation.expect != 1) {
            return requireModifyArgCount(
                injectionCount,
                annotation,
                method,
                target.signature,
            )
        }
        return requireInjectorMatched(
            injectionCount,
            "@ModifyArg",
            method,
            target.signature,
        )
    }

    private fun resolveModifyArgTargetMethod(
        method: Method,
        annotation: ModifyArg,
    ): ModifyArgTarget {
        if (annotation.method.isNotEmpty()) {
            val methodSignature = annotation.method
            val targetMethod = requireTargetMethod(methodSignature)
            return ModifyArgTarget(
                targetMethod,
                methodSignature,
                resolveModifyArgIndex(method, annotation, targetMethod),
            )
        }

        val compatibleTargets =
            classNode.methods.mapNotNull { candidate ->
                if (candidate.name != method.name) {
                    null
                } else {
                    resolveModifyArgTarget(method, annotation, candidate)
                }
            }

        if (compatibleTargets.isEmpty()) {
            throw IllegalStateException(buildMissingTargetMethodMessage(method.name))
        }
        if (compatibleTargets.size > 1) {
            val candidates = compatibleTargets.joinToString(", ") { it.signature }
            throw IllegalStateException(
                "@ModifyArg handler ${method.name} matches multiple target methods in $className: [$candidates]. " +
                    "Specify method explicitly to disambiguate.",
            )
        }

        return compatibleTargets.single()
    }

    private data class ModifyArgTarget(
        val method: MethodNode,
        val signature: String,
        val index: Int,
    )

    private fun resolveModifyArgTarget(
        handlerMethod: Method,
        annotation: ModifyArg,
        targetMethod: MethodNode,
    ): ModifyArgTarget? =
        if (isModifyArgTargetCompatible(handlerMethod, annotation, targetMethod)) {
            ModifyArgTarget(
                targetMethod,
                "${targetMethod.name}${targetMethod.desc}",
                resolveModifyArgIndex(handlerMethod, annotation, targetMethod),
            )
        } else {
            null
        }

    private fun isModifyArgTargetCompatible(
        handlerMethod: Method,
        annotation: ModifyArg,
        targetMethod: MethodNode,
    ): Boolean =
        if (annotation.at.value == InjectionPoint.INVOKE) {
            hasCompatibleModifyArgInvokeCandidate(handlerMethod, annotation, targetMethod)
        } else {
            runCatching {
                resolveModifyArgIndex(handlerMethod, annotation, targetMethod)
            }.isSuccess
        }

    private fun resolveModifyArgIndex(
        handlerMethod: Method,
        annotation: ModifyArg,
        targetMethod: MethodNode,
    ): Int {
        if (annotation.at.value == InjectionPoint.INVOKE) {
            return annotation.index
        }

        return resolveModifyArgEntryIndex(handlerMethod, annotation, targetMethod)
    }

    private fun resolveModifyArgEntryIndex(
        handlerMethod: Method,
        annotation: ModifyArg,
        targetMethod: MethodNode,
    ): Int {
        val targetParamTypes = Type.getArgumentTypes(targetMethod.desc)
        if (annotation.index >= 0) {
            require(annotation.index >= 0 && annotation.index < targetParamTypes.size) {
                "Invalid @ModifyArg index ${annotation.index} for ${targetMethod.name}${targetMethod.desc}"
            }

            val targetParamType = targetParamTypes[annotation.index]
            validateModifyArgEntryHandlerSignature(handlerMethod, targetMethod, targetParamType)
            return annotation.index
        }

        val compatibleIndexes =
            targetParamTypes.indices.filter { index ->
                runCatching {
                    validateModifyArgEntryHandlerSignature(handlerMethod, targetMethod, targetParamTypes[index])
                }.isSuccess
            }
        require(compatibleIndexes.isNotEmpty()) {
            "@ModifyArg handler ${handlerMethod.name} cannot infer target parameter index for " +
                "${targetMethod.name}${targetMethod.desc}"
        }
        require(compatibleIndexes.size == 1) {
            "@ModifyArg handler ${handlerMethod.name} matches multiple target parameters in " +
                "${targetMethod.name}${targetMethod.desc}: $compatibleIndexes. Specify index explicitly."
        }
        return compatibleIndexes.single()
    }

    private fun hasCompatibleModifyArgInvokeCandidate(
        handlerMethod: Method,
        annotation: ModifyArg,
        targetMethod: MethodNode,
    ): Boolean =
        runAutoTargetInferenceCandidateCheck {
            val injector = AsmInjectorFactory.createModifyArgInjector(
                handlerMethod,
                asmInfo,
                annotation.index,
                annotation.at,
                annotation.ordinal,
                annotation.slice,
            )
            injector.injectCount(cloneTargetMethod(targetMethod)) > 0
        }

    private fun validateModifyArgEntryHandlerSignature(
        handlerMethod: Method,
        targetMethod: MethodNode,
        targetParamType: Type,
    ) {
        val handlerParamTypes = Type.getArgumentTypes(handlerMethod)
        if (handlerParamTypes.isEmpty() || !isModifyArgParameterCompatible(targetParamType, handlerParamTypes[0])) {
            throw IllegalArgumentException(
                "@ModifyArg handler ${handlerMethod.name} first parameter must be $targetParamType " +
                    "or compatible Object/Any, actual ${handlerParamTypes.toList()}",
            )
        }

        val handlerReturnType = Type.getReturnType(handlerMethod)
        if (!isModifyArgReturnCompatible(targetParamType, handlerReturnType, handlerMethod.returnType)) {
            throw IllegalArgumentException(
                "@ModifyArg handler ${handlerMethod.name} return type $handlerReturnType " +
                    "must match parameter type $targetParamType",
            )
        }

        val targetParamTypes = Type.getArgumentTypes(targetMethod.desc)
        val requestedTargetParamCount = handlerParamTypes.size - 1
        if (requestedTargetParamCount > targetParamTypes.size) {
            throw IllegalArgumentException(
                "@ModifyArg handler ${handlerMethod.name} requests $requestedTargetParamCount target parameter(s), " +
                    "but target method ${targetMethod.name}${targetMethod.desc} has only ${targetParamTypes.size}",
            )
        }

        for (index in 0 until requestedTargetParamCount) {
            val expected = targetParamTypes[index]
            val actual = handlerParamTypes[index + 1]
            if (!isModifyArgParameterCompatible(expected, actual)) {
                throw IllegalArgumentException(
                    "@ModifyArg handler ${handlerMethod.name} target parameter #$index mismatch: " +
                        "expected $expected, actual $actual",
                )
            }
        }
    }

    private fun isModifyArgParameterCompatible(
        expected: Type,
        actual: Type,
    ): Boolean {
        if (expected == actual) {
            return true
        }
        if (!expected.isReferenceType() || !actual.isReferenceType()) {
            return false
        }
        if (actual.sort == Type.OBJECT &&
            (actual.internalName == "java/lang/Object" || actual.internalName == "kotlin/Any")
        ) {
            return true
        }
        return runCatching {
            val expectedClass = loadReferenceClass(expected)
            loadReferenceClass(actual).isAssignableFrom(expectedClass)
        }.getOrDefault(false)
    }

    private fun isModifyArgReturnCompatible(
        targetParamType: Type,
        handlerReturnType: Type,
        handlerReturnClass: Class<*>,
    ): Boolean {
        if (targetParamType == handlerReturnType) {
            return true
        }
        if (handlerReturnType == Type.VOID_TYPE) {
            return false
        }
        if (!targetParamType.isReferenceType() || !handlerReturnType.isReferenceType()) {
            return false
        }
        if (handlerReturnType.sort == Type.OBJECT &&
            (handlerReturnType.internalName == "java/lang/Object" || handlerReturnType.internalName == "kotlin/Any")
        ) {
            return true
        }
        return runCatching {
            val targetParamClass = loadReferenceClass(targetParamType)
            targetParamClass.isAssignableFrom(handlerReturnClass)
        }.getOrDefault(false)
    }

    /**
     * 应用 @ModifyArgs 修改调用参数组。
     */
    private fun applyModifyArgs(
        method: Method,
        annotation: ModifyArgs,
    ): Boolean {
        val (targetMethod, methodSignature) = resolveModifyArgsTargetMethod(method, annotation)
        val injector = AsmInjectorFactory.createModifyArgsInjector(
            method,
            asmInfo,
            annotation.at,
            annotation.ordinal,
            annotation.slice,
        )
        val injectionCount = injector.injectCount(targetMethod)
        if (annotation.require > 0 || annotation.allow >= 0 || annotation.expect != 1) {
            return requireModifyArgsCount(
                injectionCount,
                annotation,
                method,
                methodSignature,
            )
        }
        return requireInjectorMatched(
            injectionCount,
            "@ModifyArgs",
            method,
            methodSignature,
        )
    }

    private fun resolveModifyArgsTargetMethod(
        method: Method,
        annotation: ModifyArgs,
    ): Pair<MethodNode, String> {
        if (annotation.method.isNotEmpty()) {
            val methodSignature = annotation.method
            return requireTargetMethod(methodSignature) to methodSignature
        }

        val compatibleTargets =
            classNode.methods.filter { candidate ->
                candidate.name == method.name &&
                    isModifyArgsTargetCompatible(method, annotation, candidate)
            }

        if (compatibleTargets.isEmpty()) {
            throw IllegalStateException(buildMissingTargetMethodMessage(method.name))
        }
        if (compatibleTargets.size > 1) {
            val candidates = compatibleTargets.joinToString(", ") { "${it.name}${it.desc}" }
            throw IllegalStateException(
                "@ModifyArgs handler ${method.name} matches multiple target methods in $className: [$candidates]. " +
                    "Specify method explicitly to disambiguate.",
            )
        }

        val targetMethod = compatibleTargets.single()
        return targetMethod to "${targetMethod.name}${targetMethod.desc}"
    }

    private fun isModifyArgsTargetCompatible(
        handlerMethod: Method,
        annotation: ModifyArgs,
        targetMethod: MethodNode,
    ): Boolean =
        runAutoTargetInferenceCandidateCheck {
            require(annotation.at.value == InjectionPoint.INVOKE) {
                "@ModifyArgs currently supports only INVOKE injection point"
            }
            validateModifyArgsHandlerSignature(handlerMethod, targetMethod)
            require(hasCompatibleModifyArgsCandidate(handlerMethod, annotation, targetMethod)) {
                "@ModifyArgs target ${targetMethod.name}${targetMethod.desc} has no matching call site"
            }
            true
        }

    private fun validateModifyArgsHandlerSignature(
        handlerMethod: Method,
        targetMethod: MethodNode,
    ) {
        val handlerParamTypes = Type.getArgumentTypes(handlerMethod)
        val argsType = Type.getType(Args::class.java)
        if (handlerParamTypes.isEmpty() || handlerParamTypes[0] != argsType) {
            throw IllegalArgumentException(
                "@ModifyArgs handler ${handlerMethod.name} first parameter must be Args, " +
                    "actual ${handlerParamTypes.toList()}",
            )
        }

        val handlerReturnType = Type.getReturnType(handlerMethod)
        if (handlerReturnType != Type.VOID_TYPE) {
            throw IllegalArgumentException("@ModifyArgs handler ${handlerMethod.name} must return void, actual $handlerReturnType")
        }

        val targetParamTypes = Type.getArgumentTypes(targetMethod.desc)
        val requestedTargetParamCount = handlerParamTypes.size - 1
        if (requestedTargetParamCount > targetParamTypes.size) {
            throw IllegalArgumentException(
                "@ModifyArgs handler ${handlerMethod.name} requests $requestedTargetParamCount target parameter(s), " +
                    "but target method ${targetMethod.name}${targetMethod.desc} has only ${targetParamTypes.size}",
            )
        }

        for (index in 0 until requestedTargetParamCount) {
            val expected = targetParamTypes[index]
            val actual = handlerParamTypes[index + 1]
            if (!isModifyArgsParameterCompatible(expected, actual)) {
                throw IllegalArgumentException(
                    "@ModifyArgs handler ${handlerMethod.name} target parameter #$index mismatch: " +
                        "expected $expected, actual $actual",
                )
            }
        }
    }

    private fun hasCompatibleModifyArgsCandidate(
        handlerMethod: Method,
        annotation: ModifyArgs,
        targetMethod: MethodNode,
    ): Boolean =
        runAutoTargetInferenceCandidateCheck {
            val injector = AsmInjectorFactory.createModifyArgsInjector(
                handlerMethod,
                asmInfo,
                annotation.at,
                annotation.ordinal,
                annotation.slice,
            )
            injector.injectCount(cloneTargetMethod(targetMethod)) > 0
        }

    private fun isModifyArgsParameterCompatible(
        expected: Type,
        actual: Type,
    ): Boolean {
        if (expected == actual) {
            return true
        }
        if (!expected.isReferenceType() || !actual.isReferenceType()) {
            return false
        }
        if (actual.sort == Type.OBJECT &&
            (actual.internalName == "java/lang/Object" || actual.internalName == "kotlin/Any")
        ) {
            return true
        }
        return runCatching {
            val expectedClass = loadReferenceClass(expected)
            loadReferenceClass(actual).isAssignableFrom(expectedClass)
        }.getOrDefault(false)
    }

    /**
     * 应用 @ModifyReceiver 修改调用 receiver。
     */
    private fun applyModifyReceiver(
        method: Method,
        annotation: ModifyReceiver,
    ): Boolean {
        val (targetMethod, methodSignature) = resolveModifyReceiverTargetMethod(method, annotation)
        val injector = AsmInjectorFactory.createModifyReceiverInjector(
            method,
            asmInfo,
            annotation.at,
            annotation.ordinal,
            annotation.slice,
        )
        val injectionCount = injector.injectCount(targetMethod)
        if (annotation.require > 0 || annotation.allow >= 0 || annotation.expect != 1) {
            return requireModifyReceiverCount(
                injectionCount,
                annotation,
                method,
                methodSignature,
            )
        }
        return requireInjectorMatched(
            injectionCount,
            "@ModifyReceiver",
            method,
            methodSignature,
        )
    }

    private fun resolveModifyReceiverTargetMethod(
        method: Method,
        annotation: ModifyReceiver,
    ): Pair<MethodNode, String> {
        if (annotation.method.isNotEmpty()) {
            val methodSignature = annotation.method
            return requireTargetMethod(methodSignature) to methodSignature
        }

        val compatibleTargets =
            classNode.methods.filter { candidate ->
                candidate.name == method.name &&
                    hasCompatibleModifyReceiverCandidate(method, annotation, candidate)
            }

        if (compatibleTargets.isEmpty()) {
            throw IllegalStateException(buildMissingTargetMethodMessage(method.name))
        }
        if (compatibleTargets.size > 1) {
            val candidates = compatibleTargets.joinToString(", ") { "${it.name}${it.desc}" }
            throw IllegalStateException(
                "@ModifyReceiver handler ${method.name} matches multiple target methods in $className: [$candidates]. " +
                    "Specify method explicitly to disambiguate.",
            )
        }

        val targetMethod = compatibleTargets.single()
        return targetMethod to "${targetMethod.name}${targetMethod.desc}"
    }

    private fun hasCompatibleModifyReceiverCandidate(
        method: Method,
        annotation: ModifyReceiver,
        targetMethod: MethodNode,
    ): Boolean =
        runAutoTargetInferenceCandidateCheck {
            val injector = AsmInjectorFactory.createModifyReceiverInjector(
                method,
                asmInfo,
                annotation.at,
                annotation.ordinal,
                annotation.slice,
            )
            injector.injectCount(cloneTargetMethod(targetMethod)) > 0
        }

    /**
     * 自动推断跳过签名或绑定槽不兼容的候选；绑定声明和 Slice 边界等配置错误必须原样冒泡。
     */
    private inline fun runAutoTargetInferenceCandidateCheck(block: () -> Boolean): Boolean =
        try {
            block()
        } catch (_: ParameterBindingException) {
            false
        } catch (error: IllegalArgumentException) {
            if (error.message?.contains("slice boundary") == true) {
                throw error
            }
            false
        }

    private fun validateModifyReceiverHandlerSignature(
        handlerMethod: Method,
        targetMethod: MethodNode,
        receiverType: Type,
    ) {
        val handlerParamTypes = Type.getArgumentTypes(handlerMethod)
        if (handlerParamTypes.isEmpty() || !isModifyReceiverParameterCompatible(receiverType, handlerParamTypes[0])) {
            throw IllegalArgumentException(
                "@ModifyReceiver handler ${handlerMethod.name} first parameter must be $receiverType, " +
                    "actual ${handlerParamTypes.toList()}",
            )
        }

        val handlerReturnType = Type.getReturnType(handlerMethod)
        if (!isModifyReceiverReturnCompatible(receiverType, handlerReturnType, handlerMethod.returnType)) {
            throw IllegalArgumentException(
                "@ModifyReceiver handler ${handlerMethod.name} return type $handlerReturnType " +
                    "must be compatible with receiver type $receiverType",
            )
        }

        val targetParamTypes = Type.getArgumentTypes(targetMethod.desc)
        val requestedTargetParamCount = handlerParamTypes.size - 1
        if (requestedTargetParamCount > targetParamTypes.size) {
            throw IllegalArgumentException(
                "@ModifyReceiver handler ${handlerMethod.name} requests $requestedTargetParamCount target parameter(s), " +
                    "but target method ${targetMethod.name}${targetMethod.desc} has only ${targetParamTypes.size}",
            )
        }

        for (index in 0 until requestedTargetParamCount) {
            val expected = targetParamTypes[index]
            val actual = handlerParamTypes[index + 1]
            if (!isModifyReceiverParameterCompatible(expected, actual)) {
                throw IllegalArgumentException(
                    "@ModifyReceiver handler ${handlerMethod.name} target parameter #$index mismatch: " +
                        "expected $expected, actual $actual",
                )
            }
        }
    }

    private fun isModifyReceiverParameterCompatible(
        expected: Type,
        actual: Type,
    ): Boolean {
        if (expected == actual) {
            return true
        }
        if (!expected.isReferenceType() || !actual.isReferenceType()) {
            return false
        }
        if (actual.sort == Type.OBJECT &&
            (actual.internalName == "java/lang/Object" || actual.internalName == "kotlin/Any")
        ) {
            return true
        }
        return runCatching {
            val expectedClass = loadReferenceClass(expected)
            loadReferenceClass(actual).isAssignableFrom(expectedClass)
        }.getOrDefault(false)
    }

    private fun isModifyReceiverReturnCompatible(
        receiverType: Type,
        handlerReturnType: Type,
        handlerReturnClass: Class<*>,
    ): Boolean {
        if (handlerReturnType == Type.VOID_TYPE) {
            return false
        }
        if (receiverType == handlerReturnType) {
            return true
        }
        if (!receiverType.isReferenceType() || !handlerReturnType.isReferenceType()) {
            return false
        }
        if (handlerReturnType.sort == Type.OBJECT &&
            (handlerReturnType.internalName == "java/lang/Object" || handlerReturnType.internalName == "kotlin/Any")
        ) {
            return true
        }
        return runCatching {
            val receiverClass = loadReferenceClass(receiverType)
            receiverClass.isAssignableFrom(handlerReturnClass)
        }.getOrDefault(false)
    }

    /**
     * 应用 @WrapOperation 包裹原始操作。
     */
    private fun applyWrapOperation(
        method: Method,
        annotation: WrapOperation,
    ): Boolean {
        val (targetMethod, methodSignature) = resolveWrapOperationTargetMethod(method, annotation)
        val injector = AsmInjectorFactory.createWrapOperationInjector(
            method,
            asmInfo,
            annotation.at,
            annotation.ordinal,
            annotation.slice,
            classNode,
        )
        val injectionCount = injector.injectCount(targetMethod)
        if (annotation.require > 0 || annotation.allow >= 0 || annotation.expect != 1) {
            return requireWrapOperationCount(
                injectionCount,
                annotation,
                method,
                methodSignature,
            )
        }
        return requireInjectorMatched(
            injectionCount,
            "@WrapOperation",
            method,
            methodSignature,
        )
    }

    private fun resolveWrapOperationTargetMethod(
        method: Method,
        annotation: WrapOperation,
    ): Pair<MethodNode, String> {
        if (annotation.method.isNotEmpty()) {
            val methodSignature = annotation.method
            return requireTargetMethod(methodSignature) to methodSignature
        }

        val compatibleTargets =
            classNode.methods.filter { candidate ->
                candidate.name == method.name &&
                    hasCompatibleWrapOperationCandidate(method, annotation, candidate)
            }

        if (compatibleTargets.isEmpty()) {
            throw IllegalStateException(buildMissingTargetMethodMessage(method.name))
        }
        if (compatibleTargets.size > 1) {
            val candidates = compatibleTargets.joinToString(", ") { "${it.name}${it.desc}" }
            throw IllegalStateException(
                "@WrapOperation handler ${method.name} matches multiple target methods in $className: [$candidates]. " +
                    "Specify method explicitly to disambiguate.",
            )
        }

        val targetMethod = compatibleTargets.single()
        return targetMethod to "${targetMethod.name}${targetMethod.desc}"
    }

    private fun hasCompatibleWrapOperationCandidate(
        method: Method,
        annotation: WrapOperation,
        targetMethod: MethodNode,
    ): Boolean =
        runAutoTargetInferenceCandidateCheck {
            // 候选推断会试注入，辅助方法必须写入隔离的容器，不能污染真实目标类。
            val scratchClass = ClassNode().also {
                it.name = classNode.name
                it.version = classNode.version
                it.access = classNode.access
                it.methods.addAll(classNode.methods)
            }
            val injector = AsmInjectorFactory.createWrapOperationInjector(
                method,
                asmInfo,
                annotation.at,
                annotation.ordinal,
                annotation.slice,
                scratchClass,
            )
            injector.injectCount(cloneTargetMethod(targetMethod)) > 0
        }

    /**
     * 应用 @WrapWithCondition 条件包裹调用。
     */
    private fun applyWrapWithCondition(
        method: Method,
        annotation: WrapWithCondition,
    ): Boolean {
        val (targetMethod, methodSignature) = resolveWrapWithConditionTargetMethod(method, annotation)
        val injector = AsmInjectorFactory.createWrapWithConditionInjector(
            method,
            asmInfo,
            annotation.at,
            annotation.ordinal,
            annotation.slice,
        )
        val injectionCount = injector.injectCount(targetMethod)
        if (annotation.require > 0 || annotation.allow >= 0 || annotation.expect != 1) {
            return requireWrapWithConditionCount(
                injectionCount,
                annotation,
                method,
                methodSignature,
            )
        }
        return requireInjectorMatched(
            injectionCount,
            "@WrapWithCondition",
            method,
            methodSignature,
        )
    }

    private fun resolveWrapWithConditionTargetMethod(
        method: Method,
        annotation: WrapWithCondition,
    ): Pair<MethodNode, String> {
        if (annotation.method.isNotEmpty()) {
            val methodSignature = annotation.method
            return requireTargetMethod(methodSignature) to methodSignature
        }

        val compatibleTargets =
            classNode.methods.filter { candidate ->
                candidate.name == method.name &&
                    hasCompatibleWrapWithConditionCandidate(method, annotation, candidate)
            }

        if (compatibleTargets.isEmpty()) {
            throw IllegalStateException(buildMissingTargetMethodMessage(method.name))
        }
        if (compatibleTargets.size > 1) {
            val candidates = compatibleTargets.joinToString(", ") { "${it.name}${it.desc}" }
            throw IllegalStateException(
                "@WrapWithCondition handler ${method.name} matches multiple target methods in $className: [$candidates]. " +
                    "Specify method explicitly to disambiguate.",
            )
        }

        val targetMethod = compatibleTargets.single()
        return targetMethod to "${targetMethod.name}${targetMethod.desc}"
    }

    private fun hasCompatibleWrapWithConditionCandidate(
        method: Method,
        annotation: WrapWithCondition,
        targetMethod: MethodNode,
    ): Boolean =
        runAutoTargetInferenceCandidateCheck {
            val injector = AsmInjectorFactory.createWrapWithConditionInjector(
                method,
                asmInfo,
                annotation.at,
                annotation.ordinal,
                annotation.slice,
            )
            injector.injectCount(cloneTargetMethod(targetMethod)) > 0
        }

    /**
     * 应用 @ModifyExpressionValue 修改表达式值。
     */
    private fun applyModifyExpressionValue(
        method: Method,
        annotation: ModifyExpressionValue,
    ): Boolean {
        val (targetMethod, methodSignature) = resolveModifyExpressionValueTargetMethod(method, annotation)
        val injector = AsmInjectorFactory.createModifyExpressionValueInjector(
            method,
            asmInfo,
            annotation.at,
            annotation.ordinal,
            annotation.slice,
        )
        val injectionCount = injector.injectCount(targetMethod)
        if (annotation.require > 0 || annotation.allow >= 0 || annotation.expect != 1) {
            return requireModifyExpressionValueCount(
                injectionCount,
                annotation,
                method,
                methodSignature,
            )
        }
        return requireInjectorMatched(
            injectionCount,
            "@ModifyExpressionValue",
            method,
            methodSignature,
        )
    }

    private fun resolveModifyExpressionValueTargetMethod(
        method: Method,
        annotation: ModifyExpressionValue,
    ): Pair<MethodNode, String> {
        if (annotation.method.isNotEmpty()) {
            val methodSignature = annotation.method
            return requireTargetMethod(methodSignature) to methodSignature
        }

        val compatibleTargets =
            classNode.methods.filter { candidate ->
                candidate.name == method.name &&
                    hasCompatibleModifyExpressionValueCandidate(method, annotation, candidate)
            }

        if (compatibleTargets.isEmpty()) {
            throw IllegalStateException(buildMissingTargetMethodMessage(method.name))
        }
        if (compatibleTargets.size > 1) {
            val candidates = compatibleTargets.joinToString(", ") { "${it.name}${it.desc}" }
            throw IllegalStateException(
                "@ModifyExpressionValue handler ${method.name} matches multiple target methods in $className: [$candidates]. " +
                    "Specify method explicitly to disambiguate.",
            )
        }

        val targetMethod = compatibleTargets.single()
        return targetMethod to "${targetMethod.name}${targetMethod.desc}"
    }

    private fun hasCompatibleModifyExpressionValueCandidate(
        method: Method,
        annotation: ModifyExpressionValue,
        targetMethod: MethodNode,
    ): Boolean =
        runAutoTargetInferenceCandidateCheck {
            val injector = AsmInjectorFactory.createModifyExpressionValueInjector(
                method,
                asmInfo,
                annotation.at,
                annotation.ordinal,
                annotation.slice,
            )
            injector.injectCount(cloneTargetMethod(targetMethod)) > 0
        }

    private fun cloneTargetMethod(method: MethodNode): MethodNode {
        val clone = MethodNode(
            method.access,
            method.name,
            method.desc,
            method.signature,
            method.exceptions?.toTypedArray(),
        )
        method.accept(clone)
        return clone
    }

    /**
     * 应用 @ModifyVariable 修改局部变量。
     */
    private fun applyModifyVariable(
        method: Method,
        annotation: ModifyVariable,
    ): Boolean {
        val (targetMethod, methodSignature) = resolveModifyVariableTargetMethod(method, annotation)
        val injector =
            AsmInjectorFactory.createModifyVariableInjector(
                method,
                asmInfo,
                annotation.at.value,
                annotation.index,
                annotation.name,
                annotation.ordinal,
                annotation.slice,
                argsOnly = annotation.argsOnly,
            )
        val injectionCount = injector.injectCount(targetMethod)
        if (annotation.require > 0 || annotation.allow >= 0 || annotation.expect != 1) {
            return requireModifyVariableCount(
                injectionCount,
                annotation,
                method,
                methodSignature,
            )
        }
        return requireInjectorMatched(
            injectionCount,
            "@ModifyVariable",
            method,
            methodSignature,
        )
    }

    private fun resolveModifyVariableTargetMethod(
        method: Method,
        annotation: ModifyVariable,
    ): Pair<MethodNode, String> {
        if (annotation.method.isNotEmpty()) {
            val methodSignature = annotation.method
            return requireTargetMethod(methodSignature) to methodSignature
        }

        // 自动推断候选检查会吞掉普通不兼容异常；name 过滤是用户配置错误，必须先校验并原样暴露。
        normalizeModifyVariableNames(annotation)

        val compatibleTargets =
            classNode.methods.filter { candidate ->
                candidate.name == method.name &&
                    isModifyVariableTargetCompatible(method, annotation, candidate)
            }

        if (compatibleTargets.isEmpty()) {
            throw IllegalStateException(buildMissingTargetMethodMessage(method.name))
        }
        if (compatibleTargets.size > 1) {
            val candidates = compatibleTargets.joinToString(", ") { "${it.name}${it.desc}" }
            throw IllegalStateException(
                "@ModifyVariable handler ${method.name} matches multiple target methods in $className: [$candidates]. " +
                    "Specify method explicitly to disambiguate.",
            )
        }

        val targetMethod = compatibleTargets.single()
        return targetMethod to "${targetMethod.name}${targetMethod.desc}"
    }

    private fun isModifyVariableTargetCompatible(
        handlerMethod: Method,
        annotation: ModifyVariable,
        targetMethod: MethodNode,
    ): Boolean =
        if (annotation.at.value == InjectionPoint.LOAD || annotation.at.value == InjectionPoint.STORE) {
            hasCompatibleModifyVariableInstructionCandidate(handlerMethod, annotation, targetMethod)
        } else {
            runCatching {
                val variableType = resolveModifyVariableType(handlerMethod, annotation, targetMethod)
                validateModifyVariableHandlerSignature(handlerMethod, targetMethod, variableType)
            }.isSuccess
        }

    private fun hasCompatibleModifyVariableInstructionCandidate(
        handlerMethod: Method,
        annotation: ModifyVariable,
        targetMethod: MethodNode,
    ): Boolean =
        runAutoTargetInferenceCandidateCheck {
            val injector =
                AsmInjectorFactory.createModifyVariableInjector(
                    handlerMethod,
                    asmInfo,
                    annotation.at.value,
                    annotation.index,
                    annotation.name,
                    annotation.ordinal,
                    annotation.slice,
                    argsOnly = annotation.argsOnly,
                )
            injector.injectCount(cloneTargetMethod(targetMethod)) > 0
        }

    private fun resolveModifyVariableType(
        handlerMethod: Method,
        annotation: ModifyVariable,
        targetMethod: MethodNode,
    ): Type {
        val handlerParams = Type.getArgumentTypes(handlerMethod)
        if (handlerParams.isEmpty()) {
            throw IllegalArgumentException(
                "@ModifyVariable handler ${handlerMethod.name} must take at least one argument for the original variable value",
            )
        }

        return when (annotation.at.value) {
            InjectionPoint.HEAD -> resolveModifyVariableHeadType(annotation, targetMethod, handlerParams[0])
            InjectionPoint.LOAD,
            InjectionPoint.STORE,
            -> handlerParams[0]
            else -> throw IllegalArgumentException(
                "@ModifyVariable currently supports only HEAD, LOAD and STORE injection points",
            )
        }
    }

    private fun resolveModifyVariableHeadType(
        annotation: ModifyVariable,
        targetMethod: MethodNode,
        handlerVariableType: Type,
    ): Type {
        val requestedNames = normalizeModifyVariableNames(annotation)
        val variables = collectModifyVariableHeadParameters(targetMethod)
        val variable =
            if (annotation.index >= 0) {
                variables.find { it.index == annotation.index && it.matchesName(requestedNames) }
            } else {
                val matchingVariables =
                    variables.filter { it.type == handlerVariableType && it.matchesName(requestedNames) }
                if (annotation.ordinal < 0) {
                    matchingVariables.singleOrNull()
                } else {
                    matchingVariables.getOrNull(annotation.ordinal)
                }
            }
        return variable?.type
            ?: throw IllegalArgumentException(
                "@ModifyVariable cannot resolve HEAD variable: index=${annotation.index}, " +
                    "ordinal=${annotation.ordinal}, type=$handlerVariableType",
            )
    }

    // HEAD 类型解析和自动推断入口共用同一套 name 校验，避免省略 method 时绕过配置错误。
    private fun normalizeModifyVariableNames(annotation: ModifyVariable): Set<String> =
        annotation.name.mapTo(linkedSetOf()) { name ->
            name.trim().also { trimmed ->
                require(trimmed.isNotEmpty()) {
                    "@ModifyVariable ${annotation.at.value.name} local variable name filter must not be blank"
                }
            }
        }

    private fun collectModifyVariableHeadParameters(targetMethod: MethodNode): List<ModifyVariableHeadVariable> {
        val isStatic = (targetMethod.access and Opcodes.ACC_STATIC) != 0
        var slot = if (isStatic) 0 else 1
        return buildList {
            for (argumentType in Type.getArgumentTypes(targetMethod.desc)) {
                add(ModifyVariableHeadVariable(slot, argumentType, localVariableNameAtSlot(targetMethod, slot)))
                slot += argumentType.size
            }
        }
    }

    private fun localVariableNameAtSlot(
        targetMethod: MethodNode,
        index: Int,
    ): String? =
        targetMethod.localVariables
            .firstOrNull { it.index == index }
            ?.name

    private data class ModifyVariableHeadVariable(
        val index: Int,
        val type: Type,
        val name: String?,
    ) {
        /**
         * 判断该入口参数是否匹配请求的局部变量名集合。
         *
         * 空集合表示不按名称过滤；有名称时要求 LocalVariableTable 中的参数名命中集合。
         */
        fun matchesName(requestedNames: Set<String>): Boolean =
            requestedNames.isEmpty() || (name != null && name in requestedNames)
    }

    private fun validateModifyVariableHandlerSignature(
        handlerMethod: Method,
        targetMethod: MethodNode,
        variableType: Type,
    ) {
        val handlerParams = Type.getArgumentTypes(handlerMethod)
        if (handlerParams.isEmpty() || !isModifyVariableParameterCompatible(variableType, handlerParams[0])) {
            throw IllegalArgumentException(
                "@ModifyVariable handler ${handlerMethod.name} first parameter must be $variableType " +
                    "or compatible Object/Any, actual ${handlerParams.toList()}",
            )
        }

        val handlerReturnType = Type.getReturnType(handlerMethod)
        if (!isModifyVariableReturnCompatible(variableType, handlerReturnType, handlerMethod.returnType)) {
            throw IllegalArgumentException(
                "@ModifyVariable handler ${handlerMethod.name} return type $handlerReturnType " +
                    "must match variable type $variableType",
            )
        }

        val targetParamTypes = Type.getArgumentTypes(targetMethod.desc)
        val requestedTargetParamCount = handlerParams.size - 1
        if (requestedTargetParamCount > targetParamTypes.size) {
            throw IllegalArgumentException(
                "@ModifyVariable handler ${handlerMethod.name} requests $requestedTargetParamCount target parameter(s), " +
                    "but target method ${targetMethod.name}${targetMethod.desc} has only ${targetParamTypes.size}",
            )
        }

        for (index in 0 until requestedTargetParamCount) {
            val expected = targetParamTypes[index]
            val actual = handlerParams[index + 1]
            if (!isModifyVariableParameterCompatible(expected, actual)) {
                throw IllegalArgumentException(
                    "@ModifyVariable handler ${handlerMethod.name} target parameter #$index mismatch: " +
                        "expected $expected, actual $actual",
                )
            }
        }
    }

    private fun isModifyVariableParameterCompatible(
        expected: Type,
        actual: Type,
    ): Boolean {
        if (expected == actual) {
            return true
        }
        if (!expected.isReferenceType() || !actual.isReferenceType()) {
            return false
        }
        if (actual.sort == Type.OBJECT &&
            (actual.internalName == "java/lang/Object" || actual.internalName == "kotlin/Any")
        ) {
            return true
        }
        return runCatching {
            val expectedClass = loadReferenceClass(expected)
            loadReferenceClass(actual).isAssignableFrom(expectedClass)
        }.getOrDefault(false)
    }

    private fun isModifyVariableReturnCompatible(
        variableType: Type,
        handlerReturnType: Type,
        handlerReturnClass: Class<*>,
    ): Boolean {
        if (variableType == handlerReturnType) {
            return true
        }
        if (handlerReturnType == Type.VOID_TYPE) {
            return false
        }
        if (!variableType.isReferenceType() || !handlerReturnType.isReferenceType()) {
            return false
        }
        if (handlerReturnType.sort == Type.OBJECT &&
            (handlerReturnType.internalName == "java/lang/Object" || handlerReturnType.internalName == "kotlin/Any")
        ) {
            return true
        }
        return runCatching {
            val variableClass = loadReferenceClass(variableType)
            variableClass.isAssignableFrom(handlerReturnClass)
        }.getOrDefault(false)
    }

    /**
     * 应用 @Redirect 重定向
     */
    private fun applyRedirect(
        method: Method,
        annotation: Redirect,
    ): Boolean {
        // 组合 target 和 at.target 来构建完整的方法签名
        val redirectTarget = buildRedirectTarget(annotation.target, annotation.at.target)
        val (targetMethod, methodSignature) = resolveRedirectTargetMethod(method, annotation, redirectTarget)

        val injector =
            AsmInjectorFactory.createRedirectInjector(
                method,
                asmInfo,
                redirectTarget,
                annotation.at.value,
                annotation.ordinal,
                annotation.slice,
                annotation.at.args,
            )
        val injectionCount = injector.injectCount(targetMethod)
        if (annotation.require > 0 || annotation.allow >= 0 || annotation.expect != 1) {
            return requireRedirectCount(
                injectionCount,
                annotation,
                method,
                methodSignature,
            )
        }
        return requireInjectorMatched(
            injectionCount,
            "@Redirect",
            method,
            methodSignature,
        )
    }

    private fun resolveRedirectTargetMethod(
        method: Method,
        annotation: Redirect,
        redirectTarget: String,
    ): Pair<MethodNode, String> {
        if (annotation.method.isNotEmpty()) {
            val methodSignature = annotation.method
            return requireTargetMethod(methodSignature) to methodSignature
        }

        val compatibleTargets =
            classNode.methods.filter { candidate ->
                candidate.name == method.name &&
                    hasCompatibleRedirectCandidate(method, annotation, redirectTarget, candidate)
            }

        if (compatibleTargets.isEmpty()) {
            throw IllegalStateException(buildMissingTargetMethodMessage(method.name))
        }
        if (compatibleTargets.size > 1) {
            val candidates = compatibleTargets.joinToString(", ") { "${it.name}${it.desc}" }
            throw IllegalStateException(
                "@Redirect handler ${method.name} matches multiple target methods in $className: [$candidates]. " +
                    "Specify method explicitly to disambiguate.",
            )
        }

        val targetMethod = compatibleTargets.single()
        return targetMethod to "${targetMethod.name}${targetMethod.desc}"
    }

    private fun hasCompatibleRedirectCandidate(
        method: Method,
        annotation: Redirect,
        redirectTarget: String,
        targetMethod: MethodNode,
    ): Boolean =
        runAutoTargetInferenceCandidateCheck {
            val injector =
                AsmInjectorFactory.createRedirectInjector(
                    method,
                    asmInfo,
                    redirectTarget,
                    annotation.at.value,
                    annotation.ordinal,
                    annotation.slice,
                    annotation.at.args,
                )
            injector.injectCount(cloneTargetMethod(targetMethod)) > 0
        }

    /**
     * 构建 Redirect 目标方法签名
     * 如果 at.target 存在，则组合为 "owner/method(desc)"
     * 否则直接使用 target
     */
    private fun buildRedirectTarget(
        target: String,
        atTarget: String,
    ): String {
        // 如果 target 为空，直接使用 atTarget
        if (target.isEmpty()) {
            return atTarget
        }
        
        if (atTarget.isEmpty()) {
            return target
        }

        // 如果 target 包含方法名和描述符,组合 owner
        // 格式: "methodName(desc)" 或 "owner.methodName(desc)"
        if (target.contains("(")) {
            val parenIndex = target.indexOf('(')
            val methodPart = target.substring(0, parenIndex)
            val descPart = target.substring(parenIndex)

            // 如果 methodPart 不包含点,说明没有 owner,需要添加
            if (!methodPart.contains(".") && !methodPart.contains("/")) {
                return "$atTarget.$methodPart$descPart"
            }
        }

        return target
    }

    /**
     * 应用 @Overwrite 覆盖
     * 注意：@Overwrite 可以覆写已经被 @ReplaceAllMethods 替换的方法
     * 多个 @Overwrite 可以依次覆写同一个方法，后面的会覆盖前面的
     */
    private fun applyOverwrite(
        method: Method,
        annotation: Overwrite,
        copyMethodNames: Map<String, String>,
    ): Boolean {
        val methodSignature =
            if (annotation.method.isEmpty()) {
                buildMethodSignature(method)
            } else {
                annotation.method
            }
        val targetMethod = findTargetMethod(methodSignature)
        if (targetMethod == null) {
            throw IllegalStateException(buildMissingTargetMethodMessage(methodSignature))
        }

        // 覆写方法：清空原方法体并替换为 asm 方法的内容
        // 这允许后续的 @Overwrite 再次覆写这个方法
        val injector = AsmInjectorFactory.createOverwriteInjector(method, asmInfo, copyMethodNames)
        return injector.inject(targetMethod)
    }

    /**
     * 应用 @Copy 复制
     * 将 ASM 方法复制到目标类中作为新方法
     * 如果目标方法已存在，会创建失败
     */
    private fun applyCopy(
        method: Method,
        annotation: Copy,
        copyMethodNames: Map<String, String>,
    ): Boolean {
        // 确定目标方法签名
        val methodSignature =
            if (annotation.method.isEmpty()) {
                // 如果注解中没有指定方法，则使用 ASM 方法名和描述符
                buildMethodSignature(method)
            } else {
                annotation.method
            }

        val (methodName, methodDesc) = parseMethodSignature(methodSignature)
        val copiedMethodName = copyMethodNames[copyMethodKey(method)] ?: methodName

        // 检查目标方法是否已存在
        val existingMethod = classNode.methods.find { it.name == methodName && it.desc == methodDesc }
        if (existingMethod != null && copiedMethodName == methodName) {
            System.err.println(
                "Warning: Method $methodSignature already exists in class $className. " +
                    "Cannot copy method from ${asmInfo.asmClass.name}. Use @Overwrite to replace it.",
            )
            return false
        }

        // 创建目标方法节点（使用目标方法的签名）
        val targetMethod =
            MethodNode(
                copyMethodAccess(method, copiedMethodName != methodName),
                copiedMethodName,
                methodDesc,
                null,
                null,
            )

        // 使用 CopyInjector 创建新方法
        val injector = AsmInjectorFactory.createCopyInjector(method, asmInfo, copyMethodNames)
        val newMethod = injector.createMethod(targetMethod)

        // 将新方法添加到目标类
        classNode.methods.add(newMethod)

        return true
    }

    private fun buildCopyMethodNames(methods: List<Method>): Map<String, String> {
        val copyMethodNames = mutableMapOf<String, String>()
        val reservedMethodSignatures = classNode.methods.mapTo(mutableSetOf()) { "${it.name}${it.desc}" }

        for (method in methods) {
            val copyAnnotation = method.getAnnotation(Copy::class.java) ?: continue
            val methodSignature =
                if (copyAnnotation.method.isEmpty()) {
                    buildMethodSignature(method)
                } else {
                    copyAnnotation.method
                }
            val (methodName, methodDesc) = parseMethodSignature(methodSignature)
            val copiedMethodName =
                if (method.isAnnotationPresent(Unique::class.java) &&
                    reservedMethodSignatures.contains("$methodName$methodDesc")
                ) {
                    nextUniqueCopyMethodName(methodName, methodDesc, reservedMethodSignatures)
                } else {
                    methodName
                }

            copyMethodNames[copyMethodKey(method)] = copiedMethodName
            reservedMethodSignatures.add("$copiedMethodName$methodDesc")
        }

        return copyMethodNames
    }

    private fun nextUniqueCopyMethodName(
        methodName: String,
        methodDesc: String,
        reservedMethodSignatures: Set<String>,
    ): String {
        val baseName = "$methodName\$asm\$unique"
        var candidate = baseName
        var index = 0
        while (reservedMethodSignatures.contains("$candidate$methodDesc")) {
            index++
            candidate = "$baseName\$$index"
        }
        return candidate
    }

    private fun copyMethodKey(method: Method): String =
        "${method.name}${Type.getMethodDescriptor(method)}"

    private fun copyMethodAccess(
        method: Method,
        unique: Boolean,
    ): Int {
        if (!unique) {
            // 普通 @Copy 方法仍对目标类公开，但必须保留 static/varargs 等 JVM 调用契约，避免调用点或反射语义漂移。
            return Opcodes.ACC_PUBLIC or copyMethodJvmContractAccess(method)
        }

        return Opcodes.ACC_PRIVATE or Opcodes.ACC_SYNTHETIC or copyMethodJvmContractAccess(method)
    }

    private fun copyMethodJvmContractAccess(method: Method): Int {
        var access = 0
        if (Modifier.isStatic(method.modifiers)) {
            access = access or Opcodes.ACC_STATIC
        }
        if (Modifier.isSynchronized(method.modifiers)) {
            access = access or Opcodes.ACC_SYNCHRONIZED
        }
        if (Modifier.isStrict(method.modifiers)) {
            access = access or Opcodes.ACC_STRICT
        }
        if (method.isVarArgs) {
            access = access or Opcodes.ACC_VARARGS
        }
        return access
    }

    /**
     * 应用 @WrapMethod 包裹整个目标方法。
     */
    private fun applyWrapMethod(
        method: Method,
        annotation: WrapMethod,
    ): Boolean {
        if (annotation.method.isNotEmpty()) {
            val methodSignature = annotation.method
            val targetMethod = findTargetMethod(methodSignature)
                ?: return requireMissingGroupedWrapMethodCount(method, annotation, methodSignature)
            wrapMethod(method, targetMethod)
            return requireWrapMethodCount(1, annotation, method, methodSignature)
        }

        val (targetMethod, methodSignature) = resolveWrapMethodTargetMethod(method, annotation)
        wrapMethod(method, targetMethod)
        return requireWrapMethodCount(1, annotation, method, methodSignature)
    }

    private fun resolveWrapMethodTargetMethod(
        method: Method,
        annotation: WrapMethod,
    ): Pair<MethodNode, String> {
        val inferredSignature = buildWrapMethodSignature(method)
        findTargetMethod(inferredSignature)?.let { targetMethod ->
            return targetMethod to inferredSignature
        }

        val compatibleTargets =
            classNode.methods.filter { candidate ->
                candidate.name == method.name &&
                    runCatching {
                        validateWrapMethodHandlerSignature(method, candidate)
                    }.isSuccess
            }

        if (compatibleTargets.isEmpty()) {
            throw IllegalStateException(buildMissingTargetMethodMessage(inferredSignature))
        }
        if (compatibleTargets.size > 1) {
            val candidates = compatibleTargets.joinToString(", ") { "${it.name}${it.desc}" }
            throw IllegalStateException(
                "@WrapMethod handler ${method.name} matches multiple target methods in $className: [$candidates]. " +
                    "Specify method explicitly to disambiguate.",
            )
        }

        val targetMethod = compatibleTargets.single()
        return targetMethod to "${targetMethod.name}${targetMethod.desc}"
    }

    private fun requireMissingGroupedWrapMethodCount(
        method: Method,
        annotation: WrapMethod,
        methodSignature: String,
    ): Boolean {
        if (method.getAnnotation(Group::class.java) == null) {
            throw IllegalStateException(buildMissingTargetMethodMessage(methodSignature))
        }

        // @Group 用于多版本候选：显式目标在当前版本缺失时按 0 命中累计，
        // 但仍交给单处理器计数校验保留 require/allow/expect 的显式契约。
        return requireWrapMethodCount(0, annotation, method, methodSignature)
    }

    private fun wrapMethod(
        handlerMethod: Method,
        targetMethod: MethodNode,
    ) {
        if (targetMethod.name == "<init>" || targetMethod.name == "<clinit>") {
            throw IllegalStateException("@WrapMethod does not support constructor or class initializer targets")
        }
        if ((targetMethod.access and Opcodes.ACC_ABSTRACT) != 0 || (targetMethod.access and Opcodes.ACC_NATIVE) != 0) {
            throw IllegalStateException("@WrapMethod target ${targetMethod.name}${targetMethod.desc} must have a method body")
        }

        validateWrapMethodHandlerSignature(handlerMethod, targetMethod)

        val originalName = targetMethod.name
        val originalAccess = targetMethod.access
        val originalSignature = targetMethod.signature
        val originalExceptions = targetMethod.exceptions?.toTypedArray()
        val wrappedOriginalName = nextWrappedOriginalMethodName(originalName, targetMethod.desc)

        targetMethod.name = wrappedOriginalName
        targetMethod.access = toWrappedOriginalAccess(originalAccess)

        classNode.methods.add(
            buildWrapMethodWrapper(
                handlerMethod,
                originalName,
                originalAccess,
                originalSignature,
                originalExceptions,
                targetMethod.desc,
                wrappedOriginalName,
            ).also { wrapper -> moveWrappedMethodMetadata(targetMethod, wrapper) },
        )
    }

    /** 公开契约留在原方法名上，私有实现只保留代码相关元数据。 */
    private fun moveWrappedMethodMetadata(original: MethodNode, wrapper: MethodNode) {
        wrapper.parameters = original.parameters
        wrapper.annotationDefault = original.annotationDefault
        wrapper.visibleAnnotations = original.visibleAnnotations
        wrapper.invisibleAnnotations = original.invisibleAnnotations
        wrapper.visibleTypeAnnotations = original.visibleTypeAnnotations
        wrapper.invisibleTypeAnnotations = original.invisibleTypeAnnotations
        wrapper.visibleAnnotableParameterCount = original.visibleAnnotableParameterCount
        wrapper.invisibleAnnotableParameterCount = original.invisibleAnnotableParameterCount
        wrapper.visibleParameterAnnotations = original.visibleParameterAnnotations
        wrapper.invisibleParameterAnnotations = original.invisibleParameterAnnotations
        original.parameters = null
        original.annotationDefault = null
        original.visibleAnnotations = null
        original.invisibleAnnotations = null
        original.visibleTypeAnnotations = null
        original.invisibleTypeAnnotations = null
        original.visibleAnnotableParameterCount = 0
        original.invisibleAnnotableParameterCount = 0
        original.visibleParameterAnnotations = null
        original.invisibleParameterAnnotations = null
    }

    private fun buildWrapMethodWrapper(
        handlerMethod: Method,
        originalName: String,
        originalAccess: Int,
        originalSignature: String?,
        originalExceptions: Array<String>?,
        targetDesc: String,
        wrappedOriginalName: String,
    ): MethodNode {
        val wrapper =
            MethodNode(
                originalAccess and Opcodes.ACC_ABSTRACT.inv() and Opcodes.ACC_NATIVE.inv(),
                originalName,
                targetDesc,
                originalSignature,
                originalExceptions,
            )
        val isStaticTarget = (originalAccess and Opcodes.ACC_STATIC) != 0
        val returnType = Type.getReturnType(targetDesc)
        val handlerReturnType = Type.getReturnType(handlerMethod)
        val il = InsnList()

        addWrapMethodHandlerOwner(il, handlerMethod)
        loadWrapMethodParameters(il, targetDesc, isStaticTarget)
        createWrapMethodOperation(il, wrappedOriginalName, targetDesc, isStaticTarget)
        il.add(
            MethodInsnNode(
                wrapMethodHandlerOpcode(handlerMethod),
                Type.getType(asmInfo.asmClass).internalName,
                handlerMethod.name,
                Type.getMethodDescriptor(handlerMethod),
                false,
            ),
        )
        if (returnType != Type.VOID_TYPE && returnType != handlerReturnType && returnType.sort >= Type.ARRAY) {
            il.add(TypeInsnNode(Opcodes.CHECKCAST, returnType.internalName))
        }
        il.add(InstructionUtil.makeReturn(returnType))

        wrapper.instructions = il
        wrapper.maxLocals = methodParameterLocalCount(targetDesc, isStaticTarget)
        wrapper.maxStack = 0
        return wrapper
    }

    private fun buildWrapMethodSignature(method: Method): String {
        val operationType = Type.getType(Operation::class.java)
        val actualParams = Type.getArgumentTypes(method)
        val operationIndex = actualParams.indexOfFirst { it == operationType }
        if (operationIndex < 0) {
            throw IllegalStateException("@WrapMethod handler ${method.name} must declare Operation parameter")
        }
        val targetParamTypes = actualParams.take(operationIndex).toTypedArray()
        return method.name + Type.getMethodDescriptor(Type.getReturnType(method), *targetParamTypes)
    }

    private fun validateWrapMethodHandlerSignature(
        handlerMethod: Method,
        targetMethod: MethodNode,
    ) {
        val targetParamTypes = Type.getArgumentTypes(targetMethod.desc)
        val actualParams = Type.getArgumentTypes(handlerMethod)
        val operationType = Type.getType(Operation::class.java)
        val operationIndex = targetParamTypes.size

        if (actualParams.size != operationIndex + 1 || actualParams[operationIndex] != operationType) {
            throw IllegalArgumentException(
                "@WrapMethod handler ${handlerMethod.name} must declare target parameters followed by Operation, " +
                    "actual ${actualParams.toList()}",
            )
        }

        targetParamTypes.forEachIndexed { index, expected ->
            val actual = actualParams[index]
            if (!isWrapMethodParameterCompatible(expected, actual)) {
                throw IllegalArgumentException(
                    "@WrapMethod handler ${handlerMethod.name} parameter #$index mismatch: " +
                        "expected $expected, actual $actual",
                )
            }
        }

        val targetReturnType = Type.getReturnType(targetMethod.desc)
        val handlerReturnType = Type.getReturnType(handlerMethod)
        if (!isWrapMethodReturnCompatible(targetReturnType, handlerReturnType)) {
            throw IllegalArgumentException(
                "@WrapMethod handler ${handlerMethod.name} return type mismatch: " +
                    "original $targetReturnType, handler $handlerReturnType",
            )
        }
    }

    private fun createWrapMethodOperation(
        il: InsnList,
        methodName: String,
        methodDesc: String,
        isStaticTarget: Boolean,
    ) {
        val operationType = Type.getType(Operation::class.java)
        OperationLinker.append(il, Handle(
            if (isStaticTarget) Opcodes.H_INVOKESTATIC else Opcodes.H_INVOKESPECIAL,
            className, methodName, methodDesc, classNode.access and Opcodes.ACC_INTERFACE != 0,
        ), classNode)
        if (!isStaticTarget) {
            il.add(VarInsnNode(Opcodes.ALOAD, 0))
            il.add(
                MethodInsnNode(
                    Opcodes.INVOKEVIRTUAL,
                    operationType.internalName,
                    "bind",
                    "(Ljava/lang/Object;)L${operationType.internalName};",
                    false,
                ),
            )
        }
    }

    private fun addWrapMethodHandlerOwner(
        il: InsnList,
        handlerMethod: Method,
    ) {
        if (Modifier.isStatic(handlerMethod.modifiers)) {
            return
        }

        val ownerType = Type.getType(asmInfo.asmClass)
        if (isAsmKotlinObject()) {
            il.add(
                FieldInsnNode(
                    Opcodes.GETSTATIC,
                    ownerType.internalName,
                    "INSTANCE",
                    "L${ownerType.internalName};",
                ),
            )
            return
        }

        il.add(TypeInsnNode(Opcodes.NEW, ownerType.internalName))
        il.add(InsnNode(Opcodes.DUP))
        il.add(MethodInsnNode(Opcodes.INVOKESPECIAL, ownerType.internalName, "<init>", "()V", false))
    }

    private fun loadWrapMethodParameters(
        il: InsnList,
        targetDesc: String,
        isStaticTarget: Boolean,
    ) {
        var varIndex = if (isStaticTarget) 0 else 1
        for (paramType in Type.getArgumentTypes(targetDesc)) {
            il.add(InstructionUtil.loadParam(paramType, varIndex))
            varIndex += paramType.size
        }
    }

    private fun methodParameterLocalCount(
        targetDesc: String,
        isStaticTarget: Boolean,
    ): Int {
        var count = if (isStaticTarget) 0 else 1
        for (paramType in Type.getArgumentTypes(targetDesc)) {
            count += paramType.size
        }
        return count
    }

    private fun wrapMethodHandlerOpcode(handlerMethod: Method): Int =
        if (Modifier.isStatic(handlerMethod.modifiers)) {
            Opcodes.INVOKESTATIC
        } else {
            Opcodes.INVOKEVIRTUAL
        }

    private fun toWrappedOriginalAccess(originalAccess: Int): Int =
        (originalAccess and (Opcodes.ACC_PUBLIC or Opcodes.ACC_PROTECTED).inv() and
            Opcodes.ACC_ABSTRACT.inv() and Opcodes.ACC_NATIVE.inv()) or
            Opcodes.ACC_PRIVATE or Opcodes.ACC_SYNTHETIC

    private fun nextWrappedOriginalMethodName(
        originalName: String,
        methodDesc: String,
    ): String {
        val baseName = "\$asm\$wrapMethod\$original\$$originalName\$${methodDesc.hashCode().toUInt().toString(16)}"
        var candidate = baseName
        var index = 0
        while (classNode.methods.any { it.name == candidate && it.desc == methodDesc }) {
            index++
            candidate = "$baseName\$$index"
        }
        return candidate
    }

    private fun isAsmKotlinObject(): Boolean =
        try {
            val instanceField = asmInfo.asmClass.getDeclaredField("INSTANCE")
            instanceField.isAccessible = true
            instanceField.get(null) != null
        } catch (_: NoSuchFieldException) {
            false
        }

    private fun isWrapMethodParameterCompatible(
        expected: Type,
        actual: Type,
    ): Boolean {
        if (expected == actual) {
            return true
        }
        if (!expected.isReferenceType() || !actual.isReferenceType()) {
            return false
        }
        if (actual.sort == Type.OBJECT &&
            (actual.internalName == "java/lang/Object" || actual.internalName == "kotlin/Any")
        ) {
            return true
        }
        return runCatching {
            val expectedClass = loadReferenceClass(expected)
            loadReferenceClass(actual).isAssignableFrom(expectedClass)
        }.getOrDefault(false)
    }

    private fun isWrapMethodReturnCompatible(
        original: Type,
        handler: Type,
    ): Boolean {
        if (original == Type.VOID_TYPE) {
            return handler == Type.VOID_TYPE
        }
        if (handler == Type.VOID_TYPE) {
            return false
        }
        if (original == handler) {
            return true
        }
        return (original.sort == Type.OBJECT || original.sort == Type.ARRAY) && handler.sort >= Type.ARRAY
    }

    private fun Type.isReferenceType(): Boolean = sort == Type.OBJECT || sort == Type.ARRAY

    private fun loadReferenceClass(type: Type): Class<*> {
        val className =
            if (type.sort == Type.ARRAY) {
                type.descriptor.replace('/', '.')
            } else {
                type.className
            }
        val classLoader = asmInfo.asmClass.classLoader ?: ClassLoader.getSystemClassLoader()
        return Class.forName(className, false, classLoader)
    }

    /**
     * 收集父类和接口的方法信息
     */
    private fun collectParentMethods(): Map<String, List<String>> {
        val result = mutableMapOf<String, List<String>>()

        // 尝试加载父类
        if (classNode.superName != null && classNode.superName != "java/lang/Object") {
            try {
                val parentClassNode = loadParentClass(classNode.superName)
                if (parentClassNode != null) {
                    val methods = parentClassNode.methods.map { "${it.name}${it.desc}" }
                    result[classNode.superName] = methods
                }
            } catch (e: Exception) {
                // 忽略加载失败
            }
        }

        // 尝试加载接口
        for (interfaceName in classNode.interfaces) {
            try {
                val interfaceClassNode = loadParentClass(interfaceName)
                if (interfaceClassNode != null) {
                    val methods = interfaceClassNode.methods.map { "${it.name}${it.desc}" }
                    result[interfaceName] = methods
                }
            } catch (e: Exception) {
                // 忽略加载失败
            }
        }

        return result
    }

    /**
     * 加载父类的 ClassNode
     */
    private fun loadParentClass(parentClassName: String): ClassNode? {
        return try {
            val resource = parentClassName + ".class"
            val inputStream =
                asmInfo.asmClass.classLoader?.getResourceAsStream(resource)
                    ?: ClassLoader.getSystemClassLoader().getResourceAsStream(resource)
                    ?: return null

            val bytes = inputStream.use { it.readBytes() }
            val reader = ClassReader(bytes)
            val classNode = ClassNode()
            reader.accept(classNode, ClassReader.EXPAND_FRAMES)
            classNode
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 应用 @ModifyReturnValue 修改返回值
     */
    private fun applyModifyReturnValue(
        method: Method,
        annotation: ModifyReturnValue,
    ): Boolean {
        val (targetMethod, methodSignature) = resolveModifyReturnValueTargetMethod(method, annotation)
        val injector =
            AsmInjectorFactory.createModifyReturnValueInjector(method, asmInfo, annotation.ordinal, annotation.slice)
        val injectionCount = injector.injectCount(targetMethod)
        if (annotation.require > 0 || annotation.allow >= 0 || annotation.expect != 1) {
            return requireModifyReturnValueCount(
                injectionCount,
                annotation,
                method,
                methodSignature,
            )
        }
        return requireInjectorMatched(
            injectionCount,
            "@ModifyReturnValue",
            method,
            methodSignature,
        )
    }

    private fun resolveModifyReturnValueTargetMethod(
        method: Method,
        annotation: ModifyReturnValue,
    ): Pair<MethodNode, String> {
        if (annotation.method.isNotEmpty()) {
            val methodSignature = annotation.method
            return requireTargetMethod(methodSignature) to methodSignature
        }

        val compatibleTargets =
            classNode.methods.filter { candidate ->
                candidate.name == method.name &&
                    hasCompatibleModifyReturnValueCandidate(method, annotation, candidate)
            }

        if (compatibleTargets.isEmpty()) {
            throw IllegalStateException(buildMissingTargetMethodMessage(method.name))
        }
        if (compatibleTargets.size > 1) {
            val candidates = compatibleTargets.joinToString(", ") { "${it.name}${it.desc}" }
            throw IllegalStateException(
                "@ModifyReturnValue handler ${method.name} matches multiple target methods in $className: [$candidates]. " +
                    "Specify method explicitly to disambiguate.",
            )
        }

        val targetMethod = compatibleTargets.single()
        return targetMethod to "${targetMethod.name}${targetMethod.desc}"
    }

    private fun hasCompatibleModifyReturnValueCandidate(
        handlerMethod: Method,
        annotation: ModifyReturnValue,
        targetMethod: MethodNode,
    ): Boolean =
        runAutoTargetInferenceCandidateCheck {
            validateModifyReturnValueHandlerSignature(handlerMethod, targetMethod)
            val injector = AsmInjectorFactory.createModifyReturnValueInjector(
                handlerMethod,
                asmInfo,
                annotation.ordinal,
                annotation.slice,
            )
            injector.injectCount(cloneTargetMethod(targetMethod)) > 0
        }

    private fun validateModifyReturnValueHandlerSignature(
        handlerMethod: Method,
        targetMethod: MethodNode,
    ) {
        val targetReturnType = Type.getReturnType(targetMethod.desc)
        if (targetReturnType == Type.VOID_TYPE) {
            throw IllegalArgumentException("@ModifyReturnValue cannot modify void target ${targetMethod.name}${targetMethod.desc}")
        }

        val handlerReturnType = Type.getReturnType(handlerMethod)
        if (!isModifyReturnValueReturnCompatible(targetReturnType, handlerReturnType, handlerMethod.returnType)) {
            throw IllegalArgumentException(
                "@ModifyReturnValue handler ${handlerMethod.name} return type $handlerReturnType " +
                    "must be compatible with target return type $targetReturnType",
            )
        }

        val handlerParamTypes = Type.getArgumentTypes(handlerMethod)
        val firstParamIsReturnValue =
            handlerParamTypes.isNotEmpty() && isModifyReturnValueParameterCompatible(targetReturnType, handlerParamTypes[0])
        val targetParamStart = if (firstParamIsReturnValue) 1 else 0
        val requestedTargetParamCount = handlerParamTypes.size - targetParamStart
        val targetParamTypes = Type.getArgumentTypes(targetMethod.desc)
        if (requestedTargetParamCount > targetParamTypes.size) {
            throw IllegalArgumentException(
                "@ModifyReturnValue handler ${handlerMethod.name} requests $requestedTargetParamCount target parameter(s), " +
                    "but target method ${targetMethod.name}${targetMethod.desc} has only ${targetParamTypes.size}",
            )
        }

        for (index in 0 until requestedTargetParamCount) {
            val expected = targetParamTypes[index]
            val actual = handlerParamTypes[targetParamStart + index]
            if (!isModifyReturnValueParameterCompatible(expected, actual)) {
                throw IllegalArgumentException(
                    "@ModifyReturnValue handler ${handlerMethod.name} target parameter #$index mismatch: " +
                        "expected $expected, actual $actual",
                )
            }
        }
    }

    private fun isModifyReturnValueParameterCompatible(
        expected: Type,
        actual: Type,
    ): Boolean {
        if (expected == actual) {
            return true
        }
        if (!expected.isReferenceType() || !actual.isReferenceType()) {
            return false
        }
        if (actual.sort == Type.OBJECT &&
            (actual.internalName == "java/lang/Object" || actual.internalName == "kotlin/Any")
        ) {
            return true
        }
        return runCatching {
            val expectedClass = loadReferenceClass(expected)
            loadReferenceClass(actual).isAssignableFrom(expectedClass)
        }.getOrDefault(false)
    }

    private fun isModifyReturnValueReturnCompatible(
        targetReturnType: Type,
        handlerReturnType: Type,
        handlerReturnClass: Class<*>,
    ): Boolean {
        if (targetReturnType == handlerReturnType) {
            return true
        }
        if (handlerReturnType == Type.VOID_TYPE) {
            return false
        }
        if (!targetReturnType.isReferenceType() || !handlerReturnType.isReferenceType()) {
            return false
        }
        if (handlerReturnType.sort == Type.OBJECT &&
            (handlerReturnType.internalName == "java/lang/Object" || handlerReturnType.internalName == "kotlin/Any")
        ) {
            return true
        }
        return runCatching {
            val targetClass = loadReferenceClass(targetReturnType)
            targetClass.isAssignableFrom(handlerReturnClass)
        }.getOrDefault(false)
    }

    /**
     * 查找目标方法
     * 注意：即使方法已经被 @ReplaceAllMethods 替换，也应该能够找到并覆写
     * 注意：即使方法是抽象的（ACC_ABSTRACT），也应该能够找到并覆写
     *       OverwriteInjector 会自动移除 ACC_ABSTRACT 和 ACC_NATIVE 标志
     */
    private fun findTargetMethod(methodSignature: String): MethodNode? {
        val (methodName, methodDesc) = parseMethodSignature(methodSignature)

        // 首先尝试精确匹配（包含描述符）
        if (methodDesc.isNotEmpty()) {
            val exactMatch =
                classNode.methods.find { method ->
                    method.name == methodName && method.desc == methodDesc
                }
            if (exactMatch != null) {
                return exactMatch
            }
        }

        // 如果没有找到精确匹配，尝试只匹配方法名（用于向后兼容）
        return classNode.methods.find { method ->
            method.name == methodName && (methodDesc.isEmpty() || method.desc == methodDesc)
        }
    }

    private fun requireTargetMethod(methodSignature: String): MethodNode =
        findTargetMethod(methodSignature)
            ?: throw IllegalStateException(buildMissingTargetMethodMessage(methodSignature))

    private fun requireTargetField(fieldName: String): FieldNode =
        classNode.fields.find { it.name == fieldName }
            ?: throw IllegalStateException(buildMissingTargetFieldMessage(fieldName))

    private fun recordGroupCount(
        method: Method,
        injectionCount: Int,
    ): Boolean {
        val group = method.getAnnotation(Group::class.java) ?: return false
        validateGroupAnnotation(group, method)

        val state =
            groupStates.getOrPut(group.name) {
                GroupState(group, method.name)
            }
        if (state.annotation.min != group.min || state.annotation.max != group.max || state.annotation.expect != group.expect) {
            throw IllegalStateException(
                "@Group ${group.name} on handler ${method.name} conflicts with handler ${state.ownerMethodName} " +
                    "in class $className: min/max/expect must be consistent within a group",
            )
        }

        // 组级计数延迟到 applyAsm 末尾统一校验，避免 HEAD/RETURN 等多轮调度提前判定失败。
        state.injectionCount += injectionCount
        return true
    }

    private fun validateGroupAnnotation(
        group: Group,
        method: Method,
    ) {
        if (group.name.isBlank()) {
            throw IllegalStateException("@Group on handler ${method.name} must declare a non-blank name in class $className")
        }
        if (group.min < 0) {
            throw IllegalStateException("@Group ${group.name} min must be >= 0 in class $className")
        }
        if (group.max < 0) {
            throw IllegalStateException("@Group ${group.name} max must be >= 0 in class $className")
        }
        if (group.min > group.max) {
            throw IllegalStateException("@Group ${group.name} min must be <= max in class $className")
        }
        if (group.expect < -1) {
            throw IllegalStateException("@Group ${group.name} expect must be >= -1 in class $className")
        }
    }

    private fun verifyGroupCounts() {
        for ((groupName, state) in groupStates) {
            val actual = state.injectionCount
            if (actual < state.annotation.min) {
                throw IllegalStateException(
                    "@Group $groupName requires at least ${state.annotation.min} injection(s), " +
                        "actual $actual in class $className",
                )
            }
            if (actual > state.annotation.max) {
                throw IllegalStateException(
                    "@Group $groupName allows at most ${state.annotation.max} injection(s), " +
                        "actual $actual in class $className",
                )
            }
            if (state.annotation.expect >= 0 && actual != state.annotation.expect) {
                System.err.println(
                    "Warning: @Group $groupName expected ${state.annotation.expect} injection(s), " +
                        "actual $actual in class $className",
                )
            }
        }
    }

    private fun requireAsmInjectCount(
        injectionCount: Int,
        annotation: AsmInject,
        method: Method,
        targetMethodSignature: String,
    ): Boolean =
        requireHandlerCount(
            injectionCount,
            "@AsmInject",
            method,
            targetMethodSignature,
            annotation.require,
            annotation.allow,
            annotation.expect,
        )

    private fun requireModifyArgCount(
        injectionCount: Int,
        annotation: ModifyArg,
        method: Method,
        targetMethodSignature: String,
    ): Boolean =
        requireHandlerCount(
            injectionCount,
            "@ModifyArg",
            method,
            targetMethodSignature,
            annotation.require,
            annotation.allow,
            annotation.expect,
        )

    private fun requireModifyArgsCount(
        injectionCount: Int,
        annotation: ModifyArgs,
        method: Method,
        targetMethodSignature: String,
    ): Boolean =
        requireHandlerCount(
            injectionCount,
            "@ModifyArgs",
            method,
            targetMethodSignature,
            annotation.require,
            annotation.allow,
            annotation.expect,
        )

    private fun requireModifyExpressionValueCount(
        injectionCount: Int,
        annotation: ModifyExpressionValue,
        method: Method,
        targetMethodSignature: String,
    ): Boolean =
        requireHandlerCount(
            injectionCount,
            "@ModifyExpressionValue",
            method,
            targetMethodSignature,
            annotation.require,
            annotation.allow,
            annotation.expect,
        )

    private fun requireModifyReceiverCount(
        injectionCount: Int,
        annotation: ModifyReceiver,
        method: Method,
        targetMethodSignature: String,
    ): Boolean =
        requireHandlerCount(
            injectionCount,
            "@ModifyReceiver",
            method,
            targetMethodSignature,
            annotation.require,
            annotation.allow,
            annotation.expect,
        )

    private fun requireWrapOperationCount(
        injectionCount: Int,
        annotation: WrapOperation,
        method: Method,
        targetMethodSignature: String,
    ): Boolean =
        requireHandlerCount(
            injectionCount,
            "@WrapOperation",
            method,
            targetMethodSignature,
            annotation.require,
            annotation.allow,
            annotation.expect,
        )

    private fun requireWrapMethodCount(
        injectionCount: Int,
        annotation: WrapMethod,
        method: Method,
        targetMethodSignature: String,
    ): Boolean =
        requireHandlerCount(
            injectionCount,
            "@WrapMethod",
            method,
            targetMethodSignature,
            annotation.require,
            annotation.allow,
            annotation.expect,
        )

    private fun requireWrapWithConditionCount(
        injectionCount: Int,
        annotation: WrapWithCondition,
        method: Method,
        targetMethodSignature: String,
    ): Boolean =
        requireHandlerCount(
            injectionCount,
            "@WrapWithCondition",
            method,
            targetMethodSignature,
            annotation.require,
            annotation.allow,
            annotation.expect,
        )

    private fun requireModifyVariableCount(
        injectionCount: Int,
        annotation: ModifyVariable,
        method: Method,
        targetMethodSignature: String,
    ): Boolean =
        requireHandlerCount(
            injectionCount,
            "@ModifyVariable",
            method,
            targetMethodSignature,
            annotation.require,
            annotation.allow,
            annotation.expect,
        )

    private fun requireModifyReturnValueCount(
        injectionCount: Int,
        annotation: ModifyReturnValue,
        method: Method,
        targetMethodSignature: String,
    ): Boolean =
        requireHandlerCount(
            injectionCount,
            "@ModifyReturnValue",
            method,
            targetMethodSignature,
            annotation.require,
            annotation.allow,
            annotation.expect,
        )

    private fun requireModifyConstantCount(
        injectionCount: Int,
        annotation: ModifyConstant,
        method: Method,
        targetMethodSignature: String,
    ): Boolean =
        requireHandlerCount(
            injectionCount,
            "@ModifyConstant",
            method,
            targetMethodSignature,
            annotation.require,
            annotation.allow,
            annotation.expect,
        )

    private fun requireRedirectCount(
        injectionCount: Int,
        annotation: Redirect,
        method: Method,
        targetMethodSignature: String,
    ): Boolean =
        requireHandlerCount(
            injectionCount,
            "@Redirect",
            method,
            targetMethodSignature,
            annotation.require,
            annotation.allow,
            annotation.expect,
        )

    private fun requireInjectorMatched(
        injectionCount: Int,
        annotationName: String,
        method: Method,
        targetMethodSignature: String,
    ): Boolean {
        if (recordGroupCount(method, injectionCount)) {
            return injectionCount > 0
        }
        if (injectionCount <= 0) {
            throw IllegalStateException(
                "$annotationName handler ${method.name} did not match any bytecode in " +
                    "target method $targetMethodSignature of class $className",
            )
        }
        return true
    }

    private fun requireHandlerCount(
        injectionCount: Int,
        annotationName: String,
        method: Method,
        targetMethodSignature: String,
        require: Int,
        allow: Int,
        expect: Int,
    ): Boolean {
        val grouped = recordGroupCount(method, injectionCount)
        val hasExplicitHandlerCount = require > 0 || allow >= 0 || expect != 1
        if (grouped && !hasExplicitHandlerCount) {
            return injectionCount > 0
        }

        val requiredCount = if (require > 0) require else 1
        if (injectionCount < requiredCount) {
            throw IllegalStateException(
                "$annotationName handler ${method.name} requires at least $requiredCount injection(s), " +
                    "actual $injectionCount in target method $targetMethodSignature of class $className",
            )
        }

        if (allow >= 0 && injectionCount > allow) {
            throw IllegalStateException(
                "$annotationName handler ${method.name} allows at most $allow injection(s), " +
                    "actual $injectionCount in target method $targetMethodSignature of class $className",
            )
        }

        if (expect >= 0 && expect != 1 && injectionCount != expect) {
            System.err.println(
                "Warning: $annotationName handler ${method.name} expected $expect injection(s), " +
                    "actual $injectionCount in target method $targetMethodSignature of class $className",
            )
        }

        return injectionCount > 0
    }

    /**
     * 应用 @AddInterface 追加接口。
     *
     * 只改写目标类的接口声明列表；接口方法实现由其他 ASM 操作或目标类已有方法负责。
     */
    private fun applyAddInterface(annotation: AddInterface): Boolean {
        val interfaceNames = normalizeInterfaceNames("@AddInterface", annotation.value, annotation.interfaces)

        var transformed = false
        for (interfaceName in interfaceNames) {
            if (!classNode.interfaces.contains(interfaceName)) {
                classNode.interfaces.add(interfaceName)
                transformed = true
            }
        }

        return transformed
    }

    /**
     * 应用 @RemoveInterface 移除接口。
     *
     * 只改写目标类的接口声明列表；不会删除目标类中已有的方法实现。
     */
    private fun applyRemoveInterface(annotation: RemoveInterface): Boolean {
        val interfaceNames = normalizeInterfaceNames("@RemoveInterface", annotation.value, annotation.interfaces).toSet()
        val originalSize = classNode.interfaces.size

        classNode.interfaces.removeAll(interfaceNames)

        return classNode.interfaces.size != originalSize
    }

    private fun normalizeInterfaceNames(
        annotationName: String,
        value: String,
        interfaces: Array<String>,
    ): List<String> =
        buildList {
            collectInterfaceName(annotationName, value)?.let(::add)
            interfaces.mapNotNull { collectInterfaceName(annotationName, it) }.forEach(::add)
        }.map { it.replace('.', '/') }
            .distinct()

    private fun collectInterfaceName(
        annotationName: String,
        rawName: String,
    ): String? {
        if (rawName.isEmpty()) {
            return null
        }
        val name = rawName.trim()
        if (name.isEmpty()) {
            throw IllegalStateException("$annotationName interface name must not be blank in $className")
        }
        return name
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

    /**
     * 应用 @RemoveField 移除字段。
     */
    private fun applyRemoveField(
        field: java.lang.reflect.Field,
        annotation: RemoveField,
    ): Boolean {
        val targetFieldName =
            annotation.field.ifEmpty {
                field.name
            }
        return removeTargetField(targetFieldName)
    }

    /**
     * 应用 @RemoveField 移除字段。
     */
    private fun applyRemoveField(
        method: Method,
        annotation: RemoveField,
    ): Boolean {
        val targetFieldName =
            annotation.field.ifEmpty {
                inferFieldNameFromRemoveFieldMethod(method.name)
            }
        return removeTargetField(targetFieldName)
    }

    /**
     * 应用 @RemoveMethod 移除方法
     */
    private fun applyRemoveMethod(
        method: Method,
        annotation: RemoveMethod,
    ): Boolean {
        val methodSignature =
            if (annotation.method.isEmpty()) {
                // 如果注解中没有指定方法，则使用 ASM 方法名和描述符
                buildMethodSignature(method)
            } else {
                annotation.method
            }

        return removeTargetMethod(methodSignature)
    }

    private fun hasConflictingAsmDeleteAnnotation(method: Method): Boolean =
        method.annotations.any { annotation ->
            annotation.annotationClass.java != AsmDelete::class.java &&
                annotation.annotationClass.java in setOf(
                    Group::class.java,
                    RemoveMethod::class.java,
                    RemoveField::class.java,
                    RemoveSynchronized::class.java,
                    AsmInject::class.java,
                    ModifyArg::class.java,
                    ModifyArgs::class.java,
                    ModifyReceiver::class.java,
                    WrapOperation::class.java,
                    WrapMethod::class.java,
                    WrapWithCondition::class.java,
                    ModifyExpressionValue::class.java,
                    ModifyVariable::class.java,
                    Redirect::class.java,
                    Overwrite::class.java,
                    Copy::class.java,
                    Unique::class.java,
                    Mutable::class.java,
                    ModifyReturnValue::class.java,
                    ModifyConstant::class.java,
                    Accessor::class.java,
                    Invoker::class.java,
                    Shadow::class.java,
                )
        }

    private fun hasConflictingAsmDeleteAnnotation(field: java.lang.reflect.Field): Boolean =
        field.getAnnotation(AddField::class.java) != null ||
            field.getAnnotation(RemoveField::class.java) != null ||
            field.getAnnotation(Shadow::class.java) != null ||
            field.getAnnotation(Unique::class.java) != null ||
            field.getAnnotation(Mutable::class.java) != null ||
            field.getAnnotation(Final::class.java) != null

    private fun removeTargetMethod(methodSignature: String): Boolean {
        val targetMethod = findTargetMethod(methodSignature)
            ?: throw IllegalStateException(buildMissingTargetMethodMessage(methodSignature))
        classNode.methods.remove(targetMethod)
        return true
    }

    private fun removeTargetField(fieldName: String): Boolean {
        val targetField = requireTargetField(fieldName)
        classNode.fields.remove(targetField)
        return true
    }

    /**
     * 应用 @RemoveSynchronized 移除方法同步
     */
    private fun applyRemoveSynchronized(
        method: Method,
        annotation: RemoveSynchronized,
    ): Boolean {
        val methodSignature =
            if (annotation.method.isEmpty()) {
                // 如果注解中没有指定方法，则使用 ASM 方法名和描述符
                buildMethodSignature(method)
            } else {
                annotation.method
            }

        val targetMethod = findTargetMethod(methodSignature)
            ?: throw IllegalStateException(buildMissingTargetMethodMessage(methodSignature))

        removeSynchronizedSemantics(targetMethod)

        return true
    }

    /**
     * 移除方法级 synchronized 标志和块级 monitor 指令。
     *
     * monitor 指令会消费栈顶对象引用；替换为 POP 可以保留原有加载指令的栈平衡。
     */
    private fun removeSynchronizedSemantics(methodNode: MethodNode) {
        val instructions = methodNode.instructions
        for (insnNode in instructions.toArray()) {
            if (insnNode.opcode == Opcodes.MONITORENTER || insnNode.opcode == Opcodes.MONITOREXIT) {
                instructions[insnNode] = InsnNode(Opcodes.POP)
            }
        }

        methodNode.access = methodNode.access and Opcodes.ACC_SYNCHRONIZED.inv()
    }

    private fun buildMissingTargetMethodMessage(methodSignature: String): String {
        val availableMethods = classNode.methods.joinToString(", ") { "${it.name}${it.desc}" }
        val parentMethods = collectParentMethods()
        return buildString {
            append("Cannot find target method $methodSignature in class $className for asm ${asmInfo.asmClass.name}.\n")
            append("  Available methods in $className: [$availableMethods]\n")
            if (parentMethods.isNotEmpty()) {
                append("  Parent class methods:\n")
                parentMethods.forEach { (parentName, methods) ->
                    append("    $parentName: [${methods.joinToString(", ")}]\n")
                }
            } else if (classNode.superName != null && classNode.superName != "java/lang/Object") {
                append("  Note: Parent class is ${classNode.superName}, but methods could not be loaded.\n")
            }
        }
    }

    private fun buildMissingTargetFieldMessage(fieldName: String): String {
        val availableFields = classNode.fields.joinToString(", ") { "${it.name}:${it.desc}" }
        return "Cannot find target field $fieldName in class $className for asm ${asmInfo.asmClass.name}.\n" +
            "  Available fields in $className: [$availableFields]\n"
    }

    private fun inferFieldNameFromRemoveFieldMethod(methodName: String): String =
        when {
            methodName.startsWith("remove") && methodName.length > 6 -> {
                methodName.substring(6).replaceFirstChar { it.lowercaseChar() }
            }
            methodName.startsWith("get") && methodName.length > 3 -> {
                methodName.substring(3).replaceFirstChar { it.lowercaseChar() }
            }
            methodName.startsWith("set") && methodName.length > 3 -> {
                methodName.substring(3).replaceFirstChar { it.lowercaseChar() }
            }
            methodName.startsWith("is") && methodName.length > 2 -> {
                methodName.substring(2).replaceFirstChar { it.lowercaseChar() }
            }
            else -> methodName
        }

    /**
     * 构建方法签名
     * 从 Java Method 对象构建 ASM 方法签名
     */
    private fun buildMethodSignature(method: Method): String {
        val methodName = method.name
        val methodDesc = Type.getMethodDescriptor(method)
        return "$methodName$methodDesc"
    }

    /**
     * 应用 @ReplaceAllMethods 全方法替换
     */
    private fun applyReplaceAllMethods(annotation: ReplaceAllMethods): Boolean {
        val isInterface = (classNode.access and Opcodes.ACC_INTERFACE) != 0
        var transformed = false

        // 如果不是接口，移除 abstract 修饰符
        if (!isInterface && classNode.access and Opcodes.ACC_ABSTRACT != 0) {
            classNode.access = classNode.access and Opcodes.ACC_ABSTRACT.inv()
            // 反射的嵌套类修饰符读取自身 InnerClasses 条目；只改类头仍会拒绝反射构造。
            for (innerClass in classNode.innerClasses) {
                if (innerClass.name == className) {
                    innerClass.access = innerClass.access and Opcodes.ACC_ABSTRACT.inv()
                }
            }
            transformed = true
        }

        // 将所有非静态字段设为非 final
        for (field in classNode.fields) {
            if ((field.access and Opcodes.ACC_STATIC) == 0 && field.access and Opcodes.ACC_FINAL != 0) {
                field.access = field.access and Opcodes.ACC_FINAL.inv()
                transformed = true
            }
        }

        // 仅类/字段标志变化也需要写回，不能依赖下面是否存在可替换的普通方法。
        val iterator = classNode.methods.listIterator()

        for (methodNode in iterator) {
            // @ReplaceAllMethods 只治理普通方法；构造器与类初始化器必须保留原始对象/静态初始化语义。
            if (methodNode.name == "<init>" || methodNode.name == "<clinit>") {
                continue
            }

            // 对于接口，只处理静态方法和非抽象方法
            if (isInterface && (methodNode.access and Opcodes.ACC_STATIC) == 0 && (methodNode.access and Opcodes.ACC_ABSTRACT) != 0) {
                continue
            }

            // 处理每个方法
            if (replaceMethod(methodNode, annotation.removeSync)) {
                transformed = true
            }
        }

        return transformed
    }

    /**
     * 替换单个普通方法。
     */
    private fun replaceMethod(
        methodNode: MethodNode,
        removeSync: Boolean,
    ): Boolean {
        // 移除同步
        if (removeSync) {
            removeSynchronizedSemantics(methodNode)
        }

        // 移除 abstract 和 native 修饰符
        methodNode.access = methodNode.access and Opcodes.ACC_NATIVE.inv() and Opcodes.ACC_ABSTRACT.inv()

        // 清空异常处理块、局部变量表、参数信息
        methodNode.tryCatchBlocks = ArrayList()
        methodNode.localVariables = ArrayList()
        methodNode.parameters = ArrayList()

        val returnType = Type.getReturnType(methodNode.desc)
        val useDefaultReturn = shouldUseDefaultReturn(returnType)

        val il = InsnList()
        if (useDefaultReturn) {
            loadDefaultReturnValue(returnType, il)
        } else if (returnType != Type.VOID_TYPE) {
            injectDefaultReturnValue(methodNode, il)
        }
        il.add(InstructionUtil.makeReturn(returnType))
        methodNode.instructions = il
        return true
    }

    /**
     * 注入默认返回值提供器调用。
     *
     * @param mn 目标方法
     * @param il 待追加指令列表
     * @return 目标方法返回类型
     *
     * @author Dr (dr@der.kim)
     * @date 2026-06-01
     */
    private fun injectDefaultReturnValue(
        mn: MethodNode,
        il: InsnList,
    ): Type {
        val returnType = Type.getReturnType(mn.desc)
        il.add(InstructionUtil.loadType(returnType))

        il.add(
            MethodInsnNode(
                Opcodes.INVOKESTATIC,
                Type.getInternalName(DefaultReturnValueProvider::class.java),
                "defaultValue",
                "(Ljava/lang/Class;)Ljava/lang/Object;",
            ),
        )

        // 转换返回值类型（参考 ASM 的实现方式）
        // 对于对象类型（Type.OBJECT 或 Type.ARRAY），直接添加 CHECKCAST
        // 对于基本类型，使用 unbox 方法
        if (returnType == Type.VOID_TYPE) {
            // void 返回类型，弹出返回值
            il.add(InsnNode(Opcodes.POP))
        } else if (returnType.sort >= Type.ARRAY) {
            // 对象类型或数组类型，直接添加 CHECKCAST
            il.add(TypeInsnNode(Opcodes.CHECKCAST, returnType.internalName))
        } else {
            // 基本类型，使用 unbox 方法
            val unboxList = InstructionUtil.unbox(returnType)
            for (unboxInsn in unboxList) {
                il.add(unboxInsn)
            }
        }

        return returnType
    }

    private fun shouldUseDefaultReturn(type: Type): Boolean {
        if (type == Type.VOID_TYPE) {
            return true
        }
        return when (type.sort) {
            Type.BOOLEAN,
            Type.BYTE,
            Type.SHORT,
            Type.INT,
            Type.LONG,
            Type.FLOAT,
            Type.DOUBLE,
            Type.CHAR -> true
            Type.OBJECT -> type.internalName == "java/lang/String" || type.internalName == "java/lang/CharSequence"
            else -> false
        }
    }

    private fun loadDefaultReturnValue(
        type: Type,
        il: InsnList,
    ) {
        when (type.sort) {
            Type.BOOLEAN,
            Type.BYTE,
            Type.SHORT,
            Type.INT -> il.add(InsnNode(Opcodes.ICONST_0))
            Type.CHAR -> il.add(InsnNode(Opcodes.ICONST_0))
            Type.FLOAT -> il.add(InsnNode(Opcodes.FCONST_0))
            Type.LONG -> il.add(InsnNode(Opcodes.LCONST_0))
            Type.DOUBLE -> il.add(InsnNode(Opcodes.DCONST_0))
            Type.OBJECT ->
                if (type.internalName == "java/lang/String" || type.internalName == "java/lang/CharSequence") {
                    il.add(LdcInsnNode(""))
                } else {
                    throw IllegalStateException("Unsupported default object type: ${type.internalName}")
                }
            Type.VOID -> return
            else -> throw IllegalStateException("Unsupported type for default return: $type")
        }
    }

    /**
     * 应用 @RedirectAllMethods 全方法重定向
     * 将目标类所有方法中的指定调用重定向到 @Redirect 标注的方法
     */
    private fun applyRedirectAllMethods(annotation: RedirectAllMethods): Boolean {
        var transformed = false

        // 收集所有 @Redirect 注解的方法
        val redirectMethods = asmInfo.asmClass.declaredMethods.filter { method ->
            method.getAnnotation(Redirect::class.java) != null
        }

        if (redirectMethods.isEmpty()) {
            return false
        }

        // 获取目标类的所有方法（排除构造函数和静态初始化块）
        val targetMethods = classNode.methods.filter {
            it.name != "<init>" && it.name != "<clinit>"
        }

        // 为每个 @Redirect 方法应用到所有目标方法
        for (redirectMethod in redirectMethods) {
            val redirectAnnotation = redirectMethod.getAnnotation(Redirect::class.java) ?: continue

            // 构建重定向目标
            val redirectTarget = buildRedirectTarget(redirectAnnotation.target, redirectAnnotation.at.target)
            var redirectCount = 0

            // 为每个目标方法应用此重定向，并按整个目标类累计命中数契约。
            for (methodNode in targetMethods) {
                val injector =
                    AsmInjectorFactory.createRedirectInjector(
                        redirectMethod,
                        asmInfo,
                        redirectTarget,
                        redirectAnnotation.at.value,
                        redirectAnnotation.ordinal,
                        redirectAnnotation.slice,
                        redirectAnnotation.at.args,
                    )
                redirectCount += injector.injectCount(methodNode)
            }

            if (requireRedirectCount(redirectCount, redirectAnnotation, redirectMethod, "<all methods>")) {
                transformed = true
            }
        }

        return transformed
    }

    /**
     * 根据方法签名查找方法
     */
    private fun findMethodBySignature(signature: String): MethodNode? {
        return classNode.methods.find { method ->
            val methodSig = "${method.name}${method.desc}"
            methodSig == signature
        }
    }
}




