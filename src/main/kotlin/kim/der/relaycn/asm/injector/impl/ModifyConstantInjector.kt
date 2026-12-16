/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector.impl

import kim.der.relaycn.asm.api.annotation.Slice
import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.data.MixinMethod
import kim.der.relaycn.asm.injector.AbstractAsmInjector
import kim.der.relaycn.asm.utils.transformer.ClassHierarchy
import kim.der.relaycn.asm.utils.transformer.InstructionUtil
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.*

/**
 * ModifyConstant 注入器。
 *
 * 遍历目标方法中的常量加载指令，并用 ASM 方法返回值替换匹配常量。
 * 当 [constantValue] 为 `null` 时仅按常量类型匹配；指定值时会同时校验常量文本。
 * 支持 `LDC` 字符串、数字、类字面量、方法类型字面量、方法句柄字面量、动态常量，以及
 * `ACONST_NULL`、`ICONST_*`、`LCONST_*`、`FCONST_*`、`DCONST_*`、
 * `BIPUSH` 与 `SIPUSH` 形式的常量加载。
 * ASM 方法的第一个参数接收原常量，后续参数可按顺序接收目标方法的部分参数；
 * 引用类型参数可声明为原值类型的父类、接口、`Any` 或 `Object`，基础类型仍需精确匹配；
 * 引用类型返回值可返回原常量类型的子类型，也可用 `Any` 或 `Object` 作为泛型引用返回类型。
 * 匹配 `ACONST_NULL` 时，允许任意引用类型参数接收原始 `null`，并会按 handler 首参类型确定替换后的引用栈类型。
 * 常量文本匹配后仍会按 handler 首参与返回类型筛选实际候选。例如 `"1"` 可能同时命中 `int` 与 `long` 文本，
 * 但 `Int` handler 只会修改 `int` 常量。
 * [injectCount] 会返回实际替换的常量数量，供上层执行 `@ModifyConstant` 的命中数契约校验。
 *
 * @param constantValue 常量过滤值；为 `null` 表示不按值过滤
 * @param ordinal 匹配常量序号；负数表示处理全部匹配常量
 * @param slice 切片范围；当前使用 INVOKE、FIELD、FIELD_ASSIGN 或 CONSTANT 边界缩小常量匹配范围；
 * 显式声明边界时目标不能为空，字段边界还必须包含字段名
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
class ModifyConstantInjector(
    method: MixinMethod,
    asmInfo: AsmInfo,
    hierarchy: ClassHierarchy,
    private val constantValue: String? = null,
    private val ordinal: Int = -1,
    private val slice: Slice = Slice(),
) : AbstractAsmInjector(method, asmInfo, hierarchy) {
    /**
     * 替换目标方法中匹配的常量。
     *
     * @param target 目标方法
     * @return 至少替换一个常量时返回 `true`
     * @throws IllegalArgumentException ASM 方法参数或返回类型与常量类型不匹配时抛出
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    override fun inject(target: MethodNode): Boolean = injectCount(target) > 0

    /**
     * 替换目标方法中匹配的常量，并返回实际替换数量。
     *
     * @param target 目标方法
     * @return 实际替换的常量数量
     * @throws IllegalArgumentException ASM 方法参数或返回类型与常量类型不匹配时抛出
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    override fun injectCount(target: MethodNode): Int =
        selectConstants(target) { type, count -> buildConstantModifier(target, type, count) }

    /** 重载推断和正式注入共用筛选规则，探测时保留原方法及其指令。 */
    internal fun matches(target: MethodNode): Boolean = selectConstants(target, null) > 0

    private fun selectConstants(target: MethodNode, build: ((Type, Int) -> InsnList)?): Int =
        target.injectConstants(
            constantValue, ordinal, slice, "@ModifyConstant",
            nullType = asmMethod.parameterTypes.firstOrNull()?.takeIf { it.isReferenceType() },
            // 推断时排除签名不兼容的重载。正式注入时不能让可选的 @Group 成员掩盖参数错误。
            reportMismatch = build != null,
            validate = { type, original ->
                // null 可由任意引用返回值替换，调用后再按首参恢复栈类型。
                if (isHandlerReturnCompatible(original, asmMethod.returnType)) validateHandlerParameters(target, type) else null
            },
            build = build,
        )

    /** 保留原常量加载指令，直接消费栈顶值，避免复制 LDC 或把宽值暂存到局部变量。 */
    private fun buildConstantModifier(
        target: MethodNode,
        constantType: Type,
        targetParamCount: Int,
    ): InsnList {
        val il = InsnList()
        val instanceType = asmInfo.asmClass.type
        val useStaticCall = (asmMethod.modifiers and Opcodes.ACC_STATIC != 0)

        if (!useStaticCall) {
            loadAsmHandlerReceiver(il, instanceType)
            InstructionUtil.moveReceiverBeforeValue(il, constantType)
        }
        loadTargetMethodParameters(il, target, targetParamCount)

        il.add(
            MethodInsnNode(
                if (useStaticCall) Opcodes.INVOKESTATIC else Opcodes.INVOKEVIRTUAL,
                instanceType.internalName,
                asmMethod.name,
                asmMethod.descriptor,
                false,
            ),
        )
        InstructionUtil.addValueCastIfNeeded(il, constantType, asmMethod.returnType)
        return il
    }

    /**
     * 校验 handler 参数是否能接收原常量与目标方法参数前缀。
     *
     * handler 第一个参数接收原常量值；`ACONST_NULL` 没有精确运行时类型，因此允许任意引用类型首参。
     * 后续参数按顺序匹配目标方法参数前缀，数量不能超过目标方法声明参数数。
     *
     * @param target 目标方法
     * @param constantType 原始常量类型
     * @return handler 追加接收的目标参数数量
     * @throws IllegalArgumentException handler 首参、目标参数前缀数量或类型不兼容时抛出
     */
    private fun validateHandlerParameters(
        target: MethodNode,
        constantType: Type,
    ): Int {
        val asmParamTypes = asmMethod.parameterTypes
        if (asmParamTypes.isEmpty() || !isHandlerParameterCompatible(constantType, asmParamTypes[0])) {
            throw IllegalArgumentException(
                "ASM method ${asmMethod.name} first parameter must accept constant type $constantType, actual $asmParamTypes",
            )
        }

        val requestedTargetParamCount = asmParamTypes.size - 1
        if (requestedTargetParamCount == 0) return 0
        val targetParamTypes = Type.getArgumentTypes(target.desc)
        if (requestedTargetParamCount > targetParamTypes.size) {
            throw IllegalArgumentException(
                "ASM method ${asmMethod.name} requests $requestedTargetParamCount target parameter(s), " +
                    "but target method ${target.name}${target.desc} has only ${targetParamTypes.size}",
            )
        }

        for (index in 0 until requestedTargetParamCount) {
            val expected = targetParamTypes[index]
            val actual = asmParamTypes[index + 1]
            if (!isHandlerParameterCompatible(expected, actual)) {
                throw IllegalArgumentException(
                    "ASM method ${asmMethod.name} parameter #${index + 1} ($actual) " +
                        "must match target method ${target.name}${target.desc} parameter #$index ($expected)",
                )
            }
        }
        return requestedTargetParamCount
    }

    /**
     * 判断 handler 返回类型是否可替换原常量类型。
     *
     * 基础类型必须精确匹配且不能为 `void`。引用类型允许 handler 返回常量类型的子类型，
     * 也允许声明为 `Any` / `Object`，后续会通过 `CHECKCAST` 恢复替换值的栈类型。
     *
     * @param constantType 原始常量类型
     * @param handlerReturnType handler 返回类型
     * @return handler 返回值可作为该常量替换值时返回 `true`
     */
    private fun isHandlerReturnCompatible(
        constantType: Type,
        handlerReturnType: Type,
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
        return hierarchy.isAssignableFrom(constantType, handlerReturnType)
    }

    /**
     * 判断 ASM 类型是否属于对象或数组引用类型。
     *
     * @return 当前类型为对象或数组时返回 `true`
     */
    private fun Type.isReferenceType(): Boolean = sort == Type.OBJECT || sort == Type.ARRAY

    /**
     * 按 handler 签名需要加载目标方法参数前缀。
     *
     * 参数从目标方法声明顺序的第一个参数开始加载，实例方法会跳过 `this` 槽位，
     * 并按参数类型宽度推进局部变量槽位。
     *
     * @param il 正在构建的指令列表
     * @param target 目标方法
     * @param requestedTargetParamCount 需要追加加载的目标方法参数数量
     */
    private fun loadTargetMethodParameters(
        il: InsnList,
        target: MethodNode,
        requestedTargetParamCount: Int,
    ) {
        if (requestedTargetParamCount <= 0) {
            return
        }

        var paramVarIndex = if ((target.access and Opcodes.ACC_STATIC) != 0) 0 else 1
        val targetParamTypes = Type.getArgumentTypes(target.desc)
        for (index in 0 until requestedTargetParamCount) {
            val paramType = targetParamTypes[index]
            InstructionUtil.loadParam(paramType, paramVarIndex).let { il.add(it) }
            paramVarIndex += paramType.size
        }
    }

    /**
     * 为非静态 handler 加载调用接收者。
     *
     * Kotlin `object` 使用 `INSTANCE` 字段。普通 Mixin 类会在目标类上复用框架注入的单例字段，
     * 字段为空时创建新实例并写回，避免每次常量替换调用都重复构造 handler。
     *
     * @param il 正在构建的指令列表
     * @param instanceType handler 所属 Mixin 类类型
     */
    private fun loadAsmHandlerReceiver(
        il: InsnList,
        instanceType: Type,
    ) {
        if (isKotlinObject()) {
            il.add(
                FieldInsnNode(
                    Opcodes.GETSTATIC,
                    instanceType.internalName,
                    "INSTANCE",
                    "L${instanceType.internalName};",
                ),
            )
            return
        }

        val targetClassInternalName =
            (asmInfo.targetClassName ?: asmInfo.targets.firstOrNull())?.replace('.', '/')
                ?: instanceType.internalName
        val singletonFieldName = "\$asmInstance\$${asmInfo.asmClass.simpleName}"
        val singletonFieldDesc = "L${instanceType.internalName};"
        val notNullLabel = LabelNode()
        val endLabel = LabelNode()

        il.add(FieldInsnNode(Opcodes.GETSTATIC, targetClassInternalName, singletonFieldName, singletonFieldDesc))
        il.add(InsnNode(Opcodes.DUP))
        il.add(JumpInsnNode(Opcodes.IFNONNULL, notNullLabel))
        il.add(InsnNode(Opcodes.POP))
        il.add(TypeInsnNode(Opcodes.NEW, instanceType.internalName))
        il.add(InsnNode(Opcodes.DUP))
        il.add(MethodInsnNode(Opcodes.INVOKESPECIAL, instanceType.internalName, "<init>", "()V", false))
        il.add(InsnNode(Opcodes.DUP))
        il.add(FieldInsnNode(Opcodes.PUTSTATIC, targetClassInternalName, singletonFieldName, singletonFieldDesc))
        il.add(JumpInsnNode(Opcodes.GOTO, endLabel))
        il.add(notNullLabel)
        il.add(endLabel)
    }

    /**
     * 判断 handler 参数声明是否能接收期望类型的运行时值。
     *
     * 基础类型必须精确匹配；引用类型允许 handler 参数声明为期望类型的父类、接口、
     * `java.lang.Object` 或 `kotlin.Any`。
     *
     * @param expected 注入点需要提供的值类型
     * @param actual handler 参数声明类型
     * @return handler 参数可以安全接收该值时返回 `true`
     */
    private fun isHandlerParameterCompatible(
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
        return hierarchy.isAssignableFrom(actual, expected)
    }
}
