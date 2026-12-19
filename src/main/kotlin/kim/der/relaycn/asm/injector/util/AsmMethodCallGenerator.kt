/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector.util

import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.Local
import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.utils.transformer.InstructionUtil
import kim.der.relaycn.asm.utils.transformer.InstructionUtil.MetadataInsn
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.*
import kim.der.relaycn.asm.data.MixinMethod
import kim.der.relaycn.asm.data.MixinAnnotations
import kim.der.relaycn.asm.utils.transformer.ClassHierarchy

/**
 * ASM 方法调用生成器。
 *
 * 负责生成从目标方法跳转到 ASM 方法的调用指令，包括加载 Kotlin `object` 单例、普通类实例缓存、
 * CallbackInfo 局部变量和目标方法参数。该工具只追加指令，不负责把指令插入到目标方法的具体位置。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
object AsmMethodCallGenerator {
    /**
     * 生成调用 ASM 方法的指令。
     *
     * 非静态 ASM 方法会先加载实例；静态或 `@JvmStatic` 方法会直接使用 `INVOKESTATIC`。
     * 当 [callbackVarIndex] 不为 `null` 时，会先加载对应的 [kim.der.relaycn.asm.api.annotation.CallbackInfo] 局部变量。
     *
     * @param il 指令列表
     * @param asmMethod ASM 方法
     * @param asmInfo ASM 信息
     * @param targetMethod 目标方法
     * @param callbackVarIndex CallbackInfo 局部变量索引（如果存在）
     * @param targetClassName 目标类 internal name；为空时从 [AsmInfo.targets] 推断
     * @param localCaptureAnchor 当前注入点指令；非空时允许 handler 参数通过 `@Local` 读取可见局部变量
     * @throws IllegalStateException 参数映射失败时由 [ParameterMapper] 抛出
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun generateMethodCall(
        il: InsnList,
        asmMethod: MixinMethod,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
        targetMethod: MethodNode,
        callbackVarIndex: Int? = null,
        targetClassName: String? = null,
        localCaptureAnchor: AbstractInsnNode? = null,
    ) = generateMethodCall(
        il, asmMethod, asmInfo, hierarchy, targetMethod, callbackVarIndex, targetClassName, localCaptureAnchor,
        ParameterMapper.BindingContext(),
    )

    /**
     * 生成携带显式绑定上下文的 handler 调用，保留既有公开重载的 ABI。
     *
     * @param il 待追加调用指令的列表
     * @param asmMethod handler classfile 方法元数据
     * @param asmInfo Mixin 注册信息
     * @param targetMethod 目标方法
     * @param callbackVarIndex 已保存的框架回调槽位；没有回调时为 null
     * @param targetClassName 目标类名；缺省时从注册信息读取
     * @param localCaptureAnchor LocalVariableTable 捕获锚点；不支持捕获的路径传 null
     * @param bindings 参数快照、异常对象或调用点实参的来源
     * @throws IllegalStateException handler 参数绑定无法映射
     * @author Codex
     * @date 2026-12-03
     */
    internal fun generateMethodCall(
        il: InsnList,
        asmMethod: MixinMethod,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
        targetMethod: MethodNode,
        callbackVarIndex: Int?,
        targetClassName: String?,
        localCaptureAnchor: AbstractInsnNode?,
        bindings: ParameterMapper.BindingContext,
    ) {
        val instanceType = asmInfo.asmClass.type
        val isMethodStatic = (asmMethod.modifiers and Opcodes.ACC_STATIC) != 0

        // 确定调用方式
        // 只有方法本身是静态的（例如 @JvmStatic 生成的方法）才能使用 INVOKESTATIC。
        val useStaticCall = isMethodStatic

        // 如果需要实例调用，加载实例
        if (!useStaticCall) {
            if (HandlerInstances.singletonField(asmInfo.asmClass) != null) {
                // Kotlin object：加载 INSTANCE 字段
                il.add(
                    FieldInsnNode(
                        Opcodes.GETSTATIC,
                        instanceType.internalName,
                        "INSTANCE",
                        "L${instanceType.internalName};",
                    ),
                )
            } else {
                // 普通类：使用单例模式（参考 Mixin-master）
                // 在目标类中创建一个静态字段来缓存 Mixin 实例
                val targetClassInternalName =
                    (targetClassName ?: asmInfo.targetClassName)?.replace('.', '/')
                        ?: asmInfo.targets.firstOrNull()?.replace('.', '/')
                        ?: instanceType.internalName // 回退到 Mixin 类本身

                val singletonFieldName = "\$asmInstance\$${asmInfo.asmClass.simpleName}"
                val singletonFieldDesc = "L${instanceType.internalName};"

                // 加载或创建单例实例
                val notNullLabel = LabelNode()
                val endLabel = LabelNode()

                // 尝试从静态字段加载实例
                il.add(
                    FieldInsnNode(
                        Opcodes.GETSTATIC,
                        targetClassInternalName,
                        singletonFieldName,
                        singletonFieldDesc,
                    ),
                )
                il.add(InsnNode(Opcodes.DUP))
                il.add(JumpInsnNode(Opcodes.IFNONNULL, notNullLabel))

                // 如果为 null，创建新实例并存储
                il.add(InsnNode(Opcodes.POP)) // 弹出 null
                il.add(TypeInsnNode(Opcodes.NEW, instanceType.internalName))
                il.add(InsnNode(Opcodes.DUP))
                il.add(
                    MethodInsnNode(
                        Opcodes.INVOKESPECIAL,
                        instanceType.internalName,
                        "<init>",
                        "()V",
                        false,
                    ),
                )
                // 存储到静态字段
                il.add(InsnNode(Opcodes.DUP))
                il.add(
                    FieldInsnNode(
                        Opcodes.PUTSTATIC,
                        targetClassInternalName,
                        singletonFieldName,
                        singletonFieldDesc,
                    ),
                )

                il.add(JumpInsnNode(Opcodes.GOTO, endLabel))
                il.add(notNullLabel)
                // 现在栈顶是实例（无论是新创建的还是从字段加载的）
                il.add(endLabel)
            }
        }

        // 加载 CallbackInfo（如果需要）
        val needsCallbackInfo = callbackVarIndex != null
        if (needsCallbackInfo) {
            il.add(VarInsnNode(Opcodes.ALOAD, callbackVarIndex))
        }

        // 加载其他参数
        val targetClassInternalName =
            (targetClassName ?: asmInfo.targetClassName)?.replace('.', '/')
                ?: asmInfo.targets.firstOrNull()?.replace('.', '/')
        val localCaptureContext =
            if (localCaptureAnchor != null && targetClassInternalName != null) {
                ParameterMapper.LocalCaptureContext(
                    anchor = localCaptureAnchor,
                    targetClassName = targetClassInternalName.replace('/', '.'),
                )
            } else {
                null
            }
        ParameterMapper.loadParameters(
            il = il,
            targetMethod = targetMethod,
            asmMethod = asmMethod,
            hierarchy = hierarchy,
            skipCallbackInfo = needsCallbackInfo,
            targetClassName = targetClassInternalName,
            localCaptureContext = localCaptureContext,
            bindings = bindings.copy(targetClassNode = asmInfo.targetClassNode),
        )

        // 调用方法
        il.add(
            MethodInsnNode(
                if (useStaticCall) Opcodes.INVOKESTATIC else Opcodes.INVOKEVIRTUAL,
                instanceType.internalName,
                asmMethod.name,
                asmMethod.descriptor,
                false,
            ),
        )
    }

    /**
     * 检查方法是否需要 CallbackInfo 参数。
     *
     * 显式绑定的首参视为业务数据，即使类型也是 [CallbackInfo]，也不创建框架回调。
     *
     * @param asmMethod ASM 方法
     * @return 首参是 [CallbackInfo] 或其子类且没有显式绑定时返回 true
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun needsCallbackInfo(asmMethod: MixinMethod, hierarchy: ClassHierarchy): Boolean =
        asmMethod.parameterTypes.isNotEmpty() &&
            isCallbackInfoType(asmMethod.parameterTypes[0], hierarchy) &&
            asmMethod.parameterAnnotations[0].none { ParameterMapper.isBinding(it) || it is Local }

    /**
     * 生成创建 CallbackInfo 实例的指令。
     *
     * @param il 指令列表
     * @param asmMethod ASM 方法；用于按 handler 首参创建 [CallbackInfo] 或其子类
     * @param cancellable 创建的 CallbackInfo 是否允许取消目标方法
     * @param returnValueType 初始返回值的 JVM 类型；为空时使用 `null` 初始化回调返回值
     * @param returnValueVarIndex 初始返回值所在局部变量槽位；为空时使用 `null` 初始化回调返回值
     *
     * @author Dr (dr@der.kim)
     * @date 2026-05-31
     */
    fun generateCallbackInfoCreation(
        il: InsnList,
        asmMethod: MixinMethod,
        hierarchy: ClassHierarchy,
        cancellable: Boolean = false,
        returnValueType: Type? = null,
        returnValueVarIndex: Int? = null,
    ) {
        val callbackType = callbackInfoType(asmMethod, hierarchy)
        val callbackInternalName = callbackType.internalName

        il.add(TypeInsnNode(Opcodes.NEW, callbackInternalName))
        il.add(InsnNode(Opcodes.DUP))
        if (returnValueType != null && returnValueVarIndex != null) {
            il.add(InstructionUtil.loadParam(returnValueType, returnValueVarIndex))
            InstructionUtil.box(returnValueType)?.let { il.add(it) }
        } else {
            il.add(MetadataInsn(Opcodes.ACONST_NULL))
        }
        il.add(MetadataInsn(if (cancellable) Opcodes.ICONST_1 else Opcodes.ICONST_0))
        il.add(
            MethodInsnNode(
                Opcodes.INVOKESPECIAL,
                callbackInternalName,
                "<init>",
                "(Ljava/lang/Object;Z)V",
                false,
            ),
        )
    }

    /**
     * 生成可取消回调的目标方法提前返回分支。
     *
     * 该方法要求调用方在进入分支前已经清空当前注入点临时栈值；否则直接追加目标方法返回指令可能破坏
     * JVM verifier 对返回点栈形态的要求。适用场景包括 HEAD 注入、已暂存调用点参数的 INVOKE 注入等。
     *
     * @param il 指令列表
     * @param callbackVarIndex [CallbackInfo] 所在局部变量槽位
     * @param returnType 目标方法返回类型
     *
     * @author Dr (dr@der.kim)
     * @date 2026-06-04
     */
    fun generateCancellationReturn(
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

        if (returnType != Type.VOID_TYPE) {
            generateCallbackReturnValue(il, callbackVarIndex, returnType)
        }

        il.add(InstructionUtil.makeReturn(returnType))
        il.add(continueLabel)
    }

    /**
     * 从回调对象读取目标方法返回值。
     *
     * 基础类型回调值为 `null` 时会生成 JVM 默认值；引用和数组返回值允许显式 `null`，并在非空时由
     * `CHECKCAST` 维持目标方法返回类型约束。
     *
     * @param il 指令列表
     * @param callbackVarIndex [CallbackInfo] 所在局部变量槽位
     * @param returnType 目标方法返回类型
     *
     * @author Dr (dr@der.kim)
     * @date 2026-06-04
     */
    private fun generateCallbackReturnValue(
        il: InsnList,
        callbackVarIndex: Int,
        returnType: Type,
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

        if (returnType.sort == Type.OBJECT || returnType.sort == Type.ARRAY) {
            il.add(TypeInsnNode(Opcodes.CHECKCAST, returnType.internalName))
            return
        }

        val defaultReturnLabel = LabelNode()
        val endLabel = LabelNode()
        il.add(InsnNode(Opcodes.DUP))
        il.add(JumpInsnNode(Opcodes.IFNULL, defaultReturnLabel))
        InstructionUtil.unbox(returnType).forEach { il.add(it) }
        il.add(JumpInsnNode(Opcodes.GOTO, endLabel))
        il.add(defaultReturnLabel)
        il.add(InsnNode(Opcodes.POP))
        generateDefaultReturnValue(il, returnType)
        il.add(endLabel)
    }

    /**
     * 生成目标返回类型的 JVM 默认值。
     *
     * @param il 指令列表
     * @param returnType 目标方法返回类型
     *
     * @author Dr (dr@der.kim)
     * @date 2026-06-04
     */
    private fun generateDefaultReturnValue(
        il: InsnList,
        returnType: Type,
    ) {
        when (returnType.sort) {
            Type.BOOLEAN, Type.BYTE, Type.SHORT, Type.INT, Type.CHAR -> il.add(MetadataInsn(Opcodes.ICONST_0))
            Type.LONG -> il.add(MetadataInsn(Opcodes.LCONST_0))
            Type.FLOAT -> il.add(MetadataInsn(Opcodes.FCONST_0))
            Type.DOUBLE -> il.add(MetadataInsn(Opcodes.DCONST_0))
            else -> il.add(MetadataInsn(Opcodes.ACONST_NULL))
        }
    }

    /**
     * 判断类型是否为可作为注入回调首参的类型。
     *
     * @param type 待判断类型
     * @return [CallbackInfo] 或其子类返回 `true`
     *
     * @author Dr (dr@der.kim)
     * @date 2026-05-31
     */
    fun isCallbackInfoType(type: Type, hierarchy: ClassHierarchy): Boolean =
        hierarchy.isAssignableFrom(Type.getObjectType("kim/der/relaycn/asm/api/annotation/CallbackInfo"), type)

    /**
     * 读取 ASM handler 声明的回调首参类型。
     *
     * @param asmMethod ASM 方法
     * @return handler 首参类型；没有回调首参时返回 [CallbackInfo]
     *
     * @author Dr (dr@der.kim)
     * @date 2026-05-31
     */
    private fun callbackInfoType(asmMethod: MixinMethod, hierarchy: ClassHierarchy): Type {
        val firstParameter = asmMethod.parameterTypes.firstOrNull()
        return if (firstParameter != null && isCallbackInfoType(firstParameter, hierarchy)) {
            firstParameter
        } else {
            Type.getObjectType("kim/der/relaycn/asm/api/annotation/CallbackInfo")
        }
    }

    /**
     * 检查是否需要弹出 ASM 方法的返回值。
     *
     * 当 ASM 方法有返回值但目标方法是 void 时，调用后需要用 POP/POP2 丢弃返回值以保持栈平衡。
     *
     * @param asmMethod ASM 方法
     * @param targetMethod 目标方法
     * @return 需要丢弃返回值时返回 `true`
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun needsPopReturnValue(
        asmMethod: MixinMethod,
        targetMethod: MethodNode,
    ): Boolean =
        Type.getReturnType(asmMethod.descriptor) != Type.VOID_TYPE &&
            Type.getReturnType(targetMethod.desc) == Type.VOID_TYPE

    /**
     * 弹出 ASM 方法未使用的返回值。
     *
     * @param il 指令列表
     * @param asmMethod ASM 方法
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun generatePopReturnValue(
        il: InsnList,
        asmMethod: MixinMethod,
    ) {
        val returnType = Type.getReturnType(asmMethod.descriptor)
        if (returnType != Type.VOID_TYPE) {
            il.add(InsnNode(if (returnType.size == 2) Opcodes.POP2 else Opcodes.POP))
        }
    }

}
