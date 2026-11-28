/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relay_cn.asm.injector.impl

import kim.der.relay_cn.asm.api.annotation.At
import kim.der.relay_cn.asm.api.annotation.InjectionPoint
import kim.der.relay_cn.asm.api.annotation.ModifyExpressionValue
import kim.der.relay_cn.asm.api.annotation.Slice
import kim.der.relay_cn.asm.data.AsmInfo
import kim.der.relay_cn.asm.injector.AbstractAsmInjector
import kim.der.relay_cn.asm.injector.util.DirectStringArgumentMatcher
import kim.der.relay_cn.asm.injector.util.SliceBoundaryResolver
import kim.der.relay_cn.asm.utils.transformer.BytecodeUtil
import kim.der.relay_cn.asm.utils.transformer.InstructionUtil
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.LocalVariableNode
import org.objectweb.asm.tree.LookupSwitchInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TableSwitchInsnNode
import org.objectweb.asm.tree.TypeInsnNode
import org.objectweb.asm.tree.VarInsnNode
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * ModifyExpressionValue 注入器。
 *
 * 该注入器会匹配目标方法内的指定普通方法调用、`invokedynamic` 调用、字段读取、字段写入值、数组元素读取、数组元素写入值、数组长度、裸 `ARRAYLENGTH`、对象构造、类型转换、
 * `INSTANCEOF` 判断、局部变量读取值、局部变量写入值、条件跳转、`tableswitch` / `lookupswitch` selector、常量表达式值或 `ATHROW` 抛异常指令，
 * 并在表达式产生值后把原值传给 handler。
 * handler 返回的新值会替代原表达式值留在操作数栈顶，后续原始字节码继续按未修改的栈形态执行。
 * 对象或数组表达式可用原值类型的父类、接口、`Any` 或 `Object` 接收。
 * handler 返回类型对基础类型必须精确匹配，引用表达式可返回表达式类型的子类型，也可用 `Any` 或 `Object`
 * 作为泛型引用返回类型，框架会在调用后转换回表达式类型。
 * [InjectionPoint.THROW] 会在目标 `ATHROW` 前改写即将抛出的异常，也可继续追加目标方法参数；
 * 指定类型目标时，只匹配 `ATHROW` 前直接构造出的同类型异常。
 *
 * @param at 表达式定位；当前支持 [InjectionPoint.INVOKE]、[InjectionPoint.INVOKE_ASSIGN]、
 * [InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN]、[InjectionPoint.NEW]、[InjectionPoint.CAST]、[InjectionPoint.INSTANCEOF]、[InjectionPoint.ARRAY_LENGTH]、[InjectionPoint.LOAD]、[InjectionPoint.STORE]、[InjectionPoint.JUMP]、[InjectionPoint.SWITCH]、[InjectionPoint.CONSTANT] 与 [InjectionPoint.THROW]；[InjectionPoint.FIELD]
 * 可匹配字段读取值，省略字段目标时会按 handler 首参与返回类型筛选兼容的 `GETFIELD` / `GETSTATIC`；
 * [InjectionPoint.FIELD_ASSIGN] 可匹配 `PUTFIELD` / `PUTSTATIC` 消费前的待写入值，省略字段目标时会按 handler 首参与返回类型筛选兼容字段写入；
 * [InjectionPoint.FIELD] 也可通过 `array=get` 匹配数组元素读取值，通过 `array=length` 匹配数组长度值；
 * [InjectionPoint.FIELD_ASSIGN] 可通过 `array=set` 匹配数组元素写入前的待写入值，
 * [InjectionPoint.ARRAY_LENGTH] 会直接匹配任意 `ARRAYLENGTH` 指令产生的 `Int` 长度结果，不要求数组来自字段读取，
 * 且不使用 [At.target] 或 [At.args]；
 * [InjectionPoint.INVOKE] / [InjectionPoint.INVOKE_ASSIGN] 可显式匹配普通调用或按 bootstrap owner、动态调用名、bootstrap 名
 * 以及动态调用点描述符匹配 `invokedynamic` 返回值；未指定调用目标时，会按 handler 首参与返回类型筛选兼容的非 `void` 调用返回；
 * [InjectionPoint.NEW] 匹配对象构造完成后的实例，未指定类型目标时，会按 handler 首参与返回类型筛选兼容的 `NEW` 候选；
 * [InjectionPoint.CAST] 匹配 `CHECKCAST` 完成后的对象值；未指定类型目标时，会按 handler 首参与返回类型筛选兼容的
 * `CHECKCAST` 候选；不兼容的调用返回、字段读取、字段写入、数组写入、`NEW` / `CHECKCAST` 候选不计入 [ModifyExpressionValue.ordinal] 或命中数。
 * [InjectionPoint.INSTANCEOF] 匹配类型判断后的 boolean 结果，
 * [InjectionPoint.LOAD] 匹配 `xLOAD` 读取出的栈顶表达式值，可用 [At.args] 中的 `index=N`、`var=N`
 * 或 `name=localName` 按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤；
 * handler 返回的新值只替换这一次读取表达式，不写回原局部变量槽位，
 * [InjectionPoint.STORE] 匹配 `xSTORE` 消费前的待写入表达式值，可用 [At.args] 中的 `index=N`、`var=N`
 * 或 `name=localName` 按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤；
 * handler 返回的新值交给原 `xSTORE` 继续写入槽位，
 * [InjectionPoint.JUMP] 匹配条件跳转的原始分支结果，handler 接收 `Boolean` 并返回新的分支结果；`GOTO` 与 `JSR` 不支持表达式改写，
 * [InjectionPoint.SWITCH] 匹配 `tableswitch` 或 `lookupswitch` 消费前的 `Int` selector，handler 返回的新 selector 会继续交给原 switch 指令分派，
 * [InjectionPoint.CONSTANT] 匹配常量加载后的表达式值，省略常量目标时会按 handler 首参与返回类型筛选兼容常量，
 * [InjectionPoint.THROW] 匹配 `ATHROW` 前即将抛出的 `Throwable`，handler 可返回 `Throwable` 或其子类；
 * 指定类型目标时，只会匹配前一条真实指令为同类型 `<init>` 的直接构造异常
 * @param ordinal 表达式匹配点序号；负数表示处理全部匹配表达式
 * @param slice 切片范围；当前 [InjectionPoint.INVOKE] / [InjectionPoint.INVOKE_ASSIGN] 调用返回、
 * [InjectionPoint.FIELD] 字段读取、[InjectionPoint.FIELD_ASSIGN] 字段写入值、数组元素读取、数组元素写入值、数组长度、裸 `ARRAYLENGTH`、[InjectionPoint.NEW]、[InjectionPoint.CAST]、
 * [InjectionPoint.INSTANCEOF]、[InjectionPoint.LOAD]、[InjectionPoint.STORE]、[InjectionPoint.JUMP]、[InjectionPoint.SWITCH]、[InjectionPoint.CONSTANT] 与 [InjectionPoint.THROW] 表达式可使用
 * [InjectionPoint.INVOKE]、[InjectionPoint.FIELD]、[InjectionPoint.FIELD_ASSIGN] 或 [InjectionPoint.CONSTANT] 边界缩小匹配范围
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
class ModifyExpressionValueInjector(
    method: Method,
    asmInfo: AsmInfo,
    private val at: At,
    private val ordinal: Int = -1,
    private val slice: Slice = Slice(),
) : AbstractAsmInjector(method, asmInfo) {
    /**
     * 在匹配表达式产生值后改写该值。
     *
     * @param target 目标方法
     * @return 至少匹配并改写一个表达式值时返回 `true`
     * @throws IllegalArgumentException 定位点、目标表达式或 handler 签名不合法时抛出
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    override fun inject(target: MethodNode): Boolean = injectCount(target) > 0

    /**
     * 在匹配表达式产生值后改写该值并返回实际修改数量。
     *
     * @param target 目标方法
     * @return 实际写入表达式值修改逻辑的数量
     * @throws IllegalArgumentException 定位点、目标表达式或 handler 签名不合法时抛出
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    override fun injectCount(target: MethodNode): Int {
        return when (at.value) {
            InjectionPoint.INVOKE, InjectionPoint.INVOKE_ASSIGN -> injectMethodCallReturn(target)
            InjectionPoint.FIELD ->
                when (arrayAccessMode()) {
                    ArrayAccessMode.NONE -> injectFieldRead(target)
                    ArrayAccessMode.GET -> injectArrayRead(target)
                    ArrayAccessMode.LENGTH -> injectArrayLength(target)
                    ArrayAccessMode.SET -> throw IllegalArgumentException(
                        "@ModifyExpressionValue array=set requires FIELD_ASSIGN injection point",
                    )
                }
            InjectionPoint.FIELD_ASSIGN ->
                when (arrayAccessMode()) {
                    ArrayAccessMode.NONE -> injectFieldAssign(target)
                    ArrayAccessMode.SET -> injectArrayWrite(target)
                    ArrayAccessMode.GET -> throw IllegalArgumentException(
                        "@ModifyExpressionValue array=get requires FIELD injection point",
                    )
                    ArrayAccessMode.LENGTH -> throw IllegalArgumentException(
                        "@ModifyExpressionValue array=length requires FIELD injection point",
                    )
                }
            InjectionPoint.NEW -> injectNewObject(target)
            InjectionPoint.CAST -> injectCast(target)
            InjectionPoint.INSTANCEOF -> injectInstanceof(target)
            InjectionPoint.ARRAY_LENGTH -> injectArrayLengthInstruction(target)
            InjectionPoint.LOAD -> injectLoad(target)
            InjectionPoint.STORE -> injectStore(target)
            InjectionPoint.JUMP -> injectJump(target)
            InjectionPoint.SWITCH -> injectSwitch(target)
            InjectionPoint.CONSTANT -> injectConstant(target)
            InjectionPoint.THROW -> injectThrow(target)
            else -> throw IllegalArgumentException(
                "@ModifyExpressionValue currently supports only INVOKE, INVOKE_ASSIGN, FIELD, FIELD_ASSIGN, NEW, CAST, INSTANCEOF, ARRAY_LENGTH, LOAD, STORE, JUMP, SWITCH, CONSTANT and THROW",
            )
        }
    }

    /**
     * 解析数组表达式访问模式。
     *
     * 未声明 `array=` 参数时按普通字段表达式处理；声明后只接受 `get`、`length` 或 `set`。
     *
     * @return 当前定位点对应的数组访问模式
     * @throws IllegalArgumentException 声明了不支持的数组访问模式时抛出
     */
    private fun arrayAccessMode(): ArrayAccessMode {
        val arrayArg = at.args.firstOrNull { it.trim().startsWith("array=") } ?: return ArrayAccessMode.NONE
        return when (arrayArg.substringAfter('=').trim().lowercase()) {
            "get" -> ArrayAccessMode.GET
            "length" -> ArrayAccessMode.LENGTH
            "set" -> ArrayAccessMode.SET
            else -> throw IllegalArgumentException("Unsupported @ModifyExpressionValue array access mode: $arrayArg")
        }
    }

    /**
     * 改写普通方法调用或 `invokedynamic` 调用产生的返回值。
     *
     * 显式声明目标时按 owner、名称与描述符匹配；未声明目标时按 handler 首参与返回类型筛选所有非 `void` 调用返回。
     * 注入逻辑插入在调用指令之后，使 handler 接收原返回值并将新值留在栈顶。
     *
     * @param target 目标方法
     * @return 实际改写的调用返回值数量
     * @throws IllegalArgumentException 目标签名不完整、匹配到 `void` 调用或 handler 签名不兼容时抛出
     */
    private fun injectMethodCallReturn(target: MethodNode): Int {
        val inferTarget = at.target.isEmpty()
        val (targetOwner, targetName, targetDesc) = parseTargetMethod(at.target)
        if (!inferTarget && (targetName == null || targetDesc == null)) {
            throw IllegalArgumentException("@ModifyExpressionValue requires at.target method signature")
        }
        val annotationName =
            if (at.value == InjectionPoint.INVOKE_ASSIGN) {
                "@ModifyExpressionValue(INVOKE_ASSIGN)"
            } else {
                "@ModifyExpressionValue(INVOKE)"
            }
        val stringLiteral = DirectStringArgumentMatcher.parseOptionalFilter(at.args, annotationName)
        val frames = stringLiteral?.let {
            DirectStringArgumentMatcher.analyzeFrames(asmInfo, target, annotationName)
        }

        var injectionCount = 0
        var matchedOrdinal = 0
        val insns = target.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) = resolveSliceRange(insns)
        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            val callDesc =
                when (insn) {
                    is MethodInsnNode ->
                        if (inferTarget || (targetName != null && matchesTargetMethod(insn, targetOwner, targetName, targetDesc))) {
                            insn.desc
                        } else {
                            null
                        }
                    is InvokeDynamicInsnNode ->
                        if (inferTarget || (targetName != null && matchesTargetInvokeDynamic(insn, targetOwner, targetName, targetDesc))) {
                            insn.desc
                        } else {
                            null
                        }
                    else -> null
                }
            if (callDesc == null) {
                continue
            }

            val callReturnType = Type.getReturnType(callDesc)
            if (callReturnType == Type.VOID_TYPE) {
                if (inferTarget) {
                    continue
                }
                throw IllegalArgumentException(
                    "@ModifyExpressionValue cannot modify void call ${callName(insn)}$callDesc",
                )
            }
            if (inferTarget && !isHandlerCompatible(callReturnType, allowThrowableSubtypeReturn = false)) {
                continue
            }
            if (stringLiteral != null) {
                val analyzedFrames = frames ?: error("$annotationName source frames must be analyzed before filtering")
                if (!DirectStringArgumentMatcher.hasDirectStringArgument(analyzedFrames[index], insn, stringLiteral)) {
                    continue
                }
            }

            val currentOrdinal = matchedOrdinal++
            if (!matchesOrdinal(currentOrdinal)) {
                continue
            }

            val targetParamCount = validateHandlerSignature(target, callReturnType)
            val il = buildExpressionValueModification(target, callReturnType, targetParamCount)
            target.instructions.insert(insn, il)
            injectionCount++
        }

        return injectionCount
    }

    /**
     * 改写字段读取表达式产生的字段值。
     *
     * 显式声明字段目标时按字段 owner、名称与描述符匹配；未声明目标时按 handler 类型筛选兼容字段读取。
     * 注入逻辑插入在 `GETFIELD` 或 `GETSTATIC` 之后，替换已压入栈顶的字段值。
     *
     * @param target 目标方法
     * @return 实际改写的字段读取值数量
     * @throws IllegalArgumentException 字段目标缺少名称或 handler 签名不兼容时抛出
     */
    private fun injectFieldRead(target: MethodNode): Int {
        val inferTarget = at.target.isEmpty()
        val fieldTarget = parseFieldTarget(at.target)
        if (!inferTarget && fieldTarget.name.isNullOrEmpty()) {
            throw IllegalArgumentException("Invalid @ModifyExpressionValue(FIELD) target: field name must not be empty")
        }

        var injectionCount = 0
        var matchedOrdinal = 0
        val insns = target.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) = resolveSliceRange(insns)
        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            if (
                insn !is FieldInsnNode ||
                insn.opcode !in FIELD_READ_OPS ||
                !(inferTarget || matchesTargetField(insn, fieldTarget))
            ) {
                continue
            }

            val fieldType = Type.getType(insn.desc)
            if (inferTarget && !isHandlerCompatible(fieldType, allowThrowableSubtypeReturn = false)) {
                continue
            }

            val currentOrdinal = matchedOrdinal++
            if (!matchesOrdinal(currentOrdinal)) {
                continue
            }

            val targetParamCount = validateHandlerSignature(target, fieldType)
            val il = buildExpressionValueModification(target, fieldType, targetParamCount)
            target.instructions.insert(insn, il)
            injectionCount++
        }

        return injectionCount
    }

    /**
     * 改写字段写入指令即将消费的待写入值。
     *
     * 显式声明字段目标时按字段 owner、名称与描述符匹配；未声明目标时按 handler 类型筛选兼容字段写入。
     * 注入逻辑插入在 `PUTFIELD` 或 `PUTSTATIC` 之前，让原字段写入继续消费 handler 返回的新值。
     *
     * @param target 目标方法
     * @return 实际改写的字段写入值数量
     * @throws IllegalArgumentException 字段目标缺少名称或 handler 签名不兼容时抛出
     */
    private fun injectFieldAssign(target: MethodNode): Int {
        val inferTarget = at.target.isEmpty()
        val fieldTarget = parseFieldTarget(at.target)
        if (!inferTarget && fieldTarget.name.isNullOrEmpty()) {
            throw IllegalArgumentException("Invalid @ModifyExpressionValue(FIELD_ASSIGN) target: field name must not be empty")
        }

        var injectionCount = 0
        var matchedOrdinal = 0
        val insns = target.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) = resolveSliceRange(insns)
        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            if (
                insn !is FieldInsnNode ||
                insn.opcode !in FIELD_WRITE_OPS ||
                !(inferTarget || matchesTargetField(insn, fieldTarget))
            ) {
                continue
            }

            val fieldType = Type.getType(insn.desc)
            if (inferTarget && !isHandlerCompatible(fieldType, allowThrowableSubtypeReturn = false)) {
                continue
            }

            val currentOrdinal = matchedOrdinal++
            if (!matchesOrdinal(currentOrdinal)) {
                continue
            }

            val targetParamCount = validateHandlerSignature(target, fieldType)
            val il = buildExpressionValueModification(target, fieldType, targetParamCount)
            target.instructions.insertBefore(insn, il)
            injectionCount++
        }

        return injectionCount
    }

    /**
     * 改写数组元素读取表达式产生的元素值。
     *
     * 该模式通过 `array=get` 启用，并要求 `at.target` 指向数组字段。
     * 方法会从数组读取指令向前追踪数组字段来源，只改写来源字段匹配的元素读取结果。
     *
     * @param target 目标方法
     * @return 实际改写的数组元素读取值数量
     * @throws IllegalArgumentException 数组字段目标缺失或目标描述符不是数组类型时抛出
     */
    private fun injectArrayRead(target: MethodNode): Int {
        val fieldTarget = parseFieldTarget(at.target)
        if (fieldTarget.name.isNullOrEmpty()) {
            throw IllegalArgumentException("Invalid @ModifyExpressionValue array read target: field name must not be empty")
        }
        if (fieldTarget.desc != null && Type.getType(fieldTarget.desc).sort != Type.ARRAY) {
            throw IllegalArgumentException("@ModifyExpressionValue array target must be an array field: ${at.target}")
        }

        var injectionCount = 0
        var matchedOrdinal = 0
        val insns = target.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) = resolveSliceRange(insns)
        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            if (insn.opcode !in ARRAY_READ_OPS) {
                continue
            }

            val fieldInsn = findArrayFieldProducer(insn, fieldTarget) ?: continue
            val currentOrdinal = matchedOrdinal++
            if (!matchesOrdinal(currentOrdinal)) {
                continue
            }

            val expressionType = Type.getType(fieldInsn.desc).elementType
            val targetParamCount = validateHandlerSignature(target, expressionType)
            val il = buildExpressionValueModification(target, expressionType, targetParamCount)
            target.instructions.insert(insn, il)
            injectionCount++
        }

        return injectionCount
    }

    /**
     * 改写数组长度表达式产生的 `Int` 值。
     *
     * 该模式通过 `array=length` 启用，并要求 `at.target` 指向数组字段。
     * 方法会从 `ARRAYLENGTH` 向前追踪数组字段来源，只改写来源字段匹配的长度结果。
     *
     * @param target 目标方法
     * @return 实际改写的数组长度表达式数量
     * @throws IllegalArgumentException 数组字段目标缺失或目标描述符不是数组类型时抛出
     */
    private fun injectArrayLength(target: MethodNode): Int {
        val fieldTarget = parseFieldTarget(at.target)
        if (fieldTarget.name.isNullOrEmpty()) {
            throw IllegalArgumentException("Invalid @ModifyExpressionValue array length target: field name must not be empty")
        }
        if (fieldTarget.desc != null && Type.getType(fieldTarget.desc).sort != Type.ARRAY) {
            throw IllegalArgumentException("@ModifyExpressionValue array target must be an array field: ${at.target}")
        }

        var injectionCount = 0
        var matchedOrdinal = 0
        val insns = target.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) = resolveSliceRange(insns)
        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            if (insn.opcode != Opcodes.ARRAYLENGTH) {
                continue
            }

            findArrayFieldProducer(insn, fieldTarget) ?: continue
            val currentOrdinal = matchedOrdinal++
            if (!matchesOrdinal(currentOrdinal)) {
                continue
            }

            val targetParamCount = validateHandlerSignature(target, Type.INT_TYPE)
            val il = buildExpressionValueModification(target, Type.INT_TYPE, targetParamCount)
            target.instructions.insert(insn, il)
            injectionCount++
        }

        return injectionCount
    }

    /**
     * 直接改写 `ARRAYLENGTH` 指令产生的 `Int` 长度值。
     *
     * 该注入点不追踪数组来源，适合局部数组、参数数组或方法返回数组等非字段来源。
     * 需要限定数组字段来源时仍应使用 [InjectionPoint.FIELD] 与 `array=length`。
     *
     * @param target 目标方法
     * @return 实际改写的裸数组长度表达式数量
     * @throws IllegalArgumentException 声明了无意义的字段目标，或 handler 签名不兼容时抛出
     */
    private fun injectArrayLengthInstruction(target: MethodNode): Int {
        if (at.target.isNotBlank()) {
            throw IllegalArgumentException(
                "@ModifyExpressionValue ARRAY_LENGTH does not use at.target; use FIELD with array=length for array field matching",
            )
        }
        if (at.args.isNotEmpty()) {
            throw IllegalArgumentException(
                "@ModifyExpressionValue ARRAY_LENGTH does not use at.args; " +
                    "use FIELD with array=length for array field matching",
            )
        }

        var injectionCount = 0
        var matchedOrdinal = 0
        val insns = target.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) = resolveSliceRange(insns)
        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            if (insn.opcode != Opcodes.ARRAYLENGTH) {
                continue
            }

            val currentOrdinal = matchedOrdinal++
            if (!matchesOrdinal(currentOrdinal)) {
                continue
            }

            val targetParamCount = validateHandlerSignature(target, Type.INT_TYPE)
            val il = buildExpressionValueModification(target, Type.INT_TYPE, targetParamCount)
            target.instructions.insert(insn, il)
            injectionCount++
        }

        return injectionCount
    }

    /**
     * 改写数组元素写入指令即将消费的待写入值。
     *
     * 该模式通过 `array=set` 启用，并要求 `at.target` 指向数组字段。
     * 注入逻辑插入在数组写入指令之前，让原写入指令继续消费 handler 返回的新元素值。
     *
     * @param target 目标方法
     * @return 实际改写的数组元素写入值数量
     * @throws IllegalArgumentException 数组字段目标缺失或目标描述符不是数组类型时抛出
     */
    private fun injectArrayWrite(target: MethodNode): Int {
        val fieldTarget = parseFieldTarget(at.target)
        if (fieldTarget.name.isNullOrEmpty()) {
            throw IllegalArgumentException("Invalid @ModifyExpressionValue array write target: field name must not be empty")
        }
        if (fieldTarget.desc != null && Type.getType(fieldTarget.desc).sort != Type.ARRAY) {
            throw IllegalArgumentException("@ModifyExpressionValue array write target must be an array field: ${at.target}")
        }

        var injectionCount = 0
        var matchedOrdinal = 0
        val insns = target.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) = resolveSliceRange(insns)
        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            if (insn.opcode !in ARRAY_WRITE_OPS) {
                continue
            }

            val fieldInsn = findArrayFieldProducer(insn, fieldTarget) ?: continue
            val currentOrdinal = matchedOrdinal++
            if (!matchesOrdinal(currentOrdinal)) {
                continue
            }

            val expressionType = Type.getType(fieldInsn.desc).elementType
            val targetParamCount = validateHandlerSignature(target, expressionType)
            val il = buildExpressionValueModification(target, expressionType, targetParamCount)
            target.instructions.insertBefore(insn, il)
            injectionCount++
        }

        return injectionCount
    }

    /**
     * 改写对象构造表达式完成后的实例值。
     *
     * 显式声明类型目标时只匹配该类型的 `NEW`；未声明目标时按 handler 类型筛选兼容构造结果。
     * 注入逻辑插入在对应构造器调用之后，替换构造完成后留在栈顶的实例。
     *
     * @param target 目标方法
     * @return 实际改写的新对象表达式数量
     * @throws IllegalArgumentException 找不到 `NEW` 对应的构造器调用或 handler 签名不兼容时抛出
     */
    private fun injectNewObject(target: MethodNode): Int {
        val normalizedTarget = at.target.replace('.', '/')
        var injectionCount = 0
        var matchedOrdinal = 0
        val insns = target.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) = resolveSliceRange(insns)
        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            if (insn !is TypeInsnNode || insn.opcode != Opcodes.NEW) {
                continue
            }
            if (normalizedTarget.isNotEmpty() && insn.desc != normalizedTarget) {
                continue
            }

            val expressionType = Type.getObjectType(insn.desc)
            if (normalizedTarget.isEmpty() && !isHandlerCompatible(expressionType, allowThrowableSubtypeReturn = false)) {
                continue
            }

            val currentOrdinal = matchedOrdinal++
            if (!matchesOrdinal(currentOrdinal)) {
                continue
            }

            val constructorInsn = findConstructorInvocation(insn)
            val targetParamCount = validateHandlerSignature(target, expressionType)
            val il = buildExpressionValueModification(target, expressionType, targetParamCount)
            target.instructions.insert(constructorInsn, il)
            injectionCount++
        }

        return injectionCount
    }

    /**
     * 改写 `CHECKCAST` 表达式完成后的引用值。
     *
     * 显式声明类型目标时只匹配该 cast 类型；未声明目标时按 handler 类型筛选兼容 cast 结果。
     * 注入逻辑插入在 `CHECKCAST` 之后，替换转换完成后留在栈顶的引用。
     *
     * @param target 目标方法
     * @return 实际改写的类型转换表达式数量
     * @throws IllegalArgumentException handler 签名不兼容时抛出
     */
    private fun injectCast(target: MethodNode): Int {
        val normalizedTarget = at.target.replace('.', '/')
        var injectionCount = 0
        var matchedOrdinal = 0
        val insns = target.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) = resolveSliceRange(insns)
        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            if (insn !is TypeInsnNode || insn.opcode != Opcodes.CHECKCAST) {
                continue
            }
            if (normalizedTarget.isNotEmpty() && insn.desc != normalizedTarget) {
                continue
            }

            val expressionType = Type.getObjectType(insn.desc)
            if (normalizedTarget.isEmpty() && !isHandlerCompatible(expressionType, allowThrowableSubtypeReturn = false)) {
                continue
            }

            val currentOrdinal = matchedOrdinal++
            if (!matchesOrdinal(currentOrdinal)) {
                continue
            }

            val targetParamCount = validateHandlerSignature(target, expressionType)
            val il = buildExpressionValueModification(target, expressionType, targetParamCount)
            target.instructions.insert(insn, il)
            injectionCount++
        }

        return injectionCount
    }

    /**
     * 改写局部变量读取指令产生的表达式值。
     *
     * `LOAD` 不使用 `at.target`，可通过 `At.args` 的 `index=N`、`var=N` 或 `name=localName`
     * 限定 JVM 局部变量槽位或 LocalVariableTable 变量名。
     * 注入逻辑插入在读取指令之后，只替换本次读取压入栈顶的值，不回写局部变量槽位。
     *
     * @param target 目标方法
     * @return 实际改写的局部变量读取值数量
     * @throws IllegalArgumentException 声明了 `at.target`、槽位过滤参数非法或 handler 签名不兼容时抛出
     */
    private fun injectLoad(target: MethodNode): Int {
        require(at.target.isEmpty()) {
            "@ModifyExpressionValue LOAD uses At.args index=N, var=N or name=localName for local variable filtering, not At.target"
        }
        val localVariableFilter = parseLocalVariableFilter("LOAD")
        val handlerExpressionType = requireHandlerExpressionArgumentType()
        var injectionCount = 0
        var matchedOrdinal = 0
        val insns = target.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) = resolveSliceRange(insns)
        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            if (insn !is VarInsnNode || insn.opcode !in LOAD_OPS) {
                continue
            }
            if (!matchesLocalVariableFilter(target, insn, localVariableFilter)) {
                continue
            }
            if (!isLoadCompatibleWithHandler(insn.opcode, handlerExpressionType)) {
                continue
            }

            val resolvedExpressionType = resolveIndexedLocalExpressionType(target, insn.`var`, handlerExpressionType)
            if (localVariableFilter.index == null && handlerExpressionType.isReferenceType() && resolvedExpressionType == null) {
                continue
            }
            val expressionType = resolvedExpressionType ?: handlerExpressionType
            if (localVariableFilter.index == null && !isHandlerCompatible(expressionType, allowThrowableSubtypeReturn = false)) {
                continue
            }
            val currentOrdinal = matchedOrdinal++
            if (!matchesOrdinal(currentOrdinal)) {
                continue
            }

            val targetParamCount = validateHandlerSignature(target, expressionType)
            val il = buildExpressionValueModification(target, expressionType, targetParamCount)
            target.instructions.insert(insn, il)
            injectionCount++
        }

        return injectionCount
    }

    /**
     * 改写局部变量写入指令即将消费的表达式值。
     *
     * `STORE` 不使用 `at.target`，可通过 `At.args` 的 `index=N`、`var=N` 或 `name=localName`
     * 限定 JVM 局部变量槽位或 LocalVariableTable 变量名。
     * 注入逻辑插入在写入指令之前，让原 `xSTORE` 继续把 handler 返回的新值写入局部变量槽位。
     *
     * @param target 目标方法
     * @return 实际改写的局部变量写入值数量
     * @throws IllegalArgumentException 声明了 `at.target`、槽位过滤参数非法或 handler 签名不兼容时抛出
     */
    private fun injectStore(target: MethodNode): Int {
        require(at.target.isEmpty()) {
            "@ModifyExpressionValue STORE uses At.args index=N, var=N or name=localName for local variable filtering, not At.target"
        }
        val localVariableFilter = parseLocalVariableFilter("STORE")
        val handlerExpressionType = requireHandlerExpressionArgumentType()
        var injectionCount = 0
        var matchedOrdinal = 0
        val insns = target.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) = resolveSliceRange(insns)
        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            if (insn !is VarInsnNode || insn.opcode !in STORE_OPS) {
                continue
            }
            if (!matchesLocalVariableFilter(target, insn, localVariableFilter)) {
                continue
            }
            if (!isStoreCompatibleWithHandler(insn.opcode, handlerExpressionType)) {
                continue
            }

            val resolvedExpressionType = resolveIndexedLocalExpressionType(target, insn.`var`, handlerExpressionType)
            if (localVariableFilter.index == null && handlerExpressionType.isReferenceType() && resolvedExpressionType == null) {
                continue
            }
            val expressionType = resolvedExpressionType ?: handlerExpressionType
            if (localVariableFilter.index == null && !isHandlerCompatible(expressionType, allowThrowableSubtypeReturn = false)) {
                continue
            }
            val currentOrdinal = matchedOrdinal++
            if (!matchesOrdinal(currentOrdinal)) {
                continue
            }

            val targetParamCount = validateHandlerSignature(target, expressionType)
            val il = buildExpressionValueModification(target, expressionType, targetParamCount)
            target.instructions.insertBefore(insn, il)
            injectionCount++
        }

        return injectionCount
    }

    /**
     * 判断 handler 是否能接收并返回指定表达式类型。
     *
     * handler 首参必须能接收原表达式值，返回类型必须能作为替换后的表达式值继续留在栈顶。
     *
     * @param expressionType 原表达式值类型
     * @param allowThrowableSubtypeReturn 是否允许 handler 返回 `Throwable` 子类型
     * @return 参数与返回类型均兼容时返回 `true`
     */
    private fun isHandlerCompatible(
        expressionType: Type,
        allowThrowableSubtypeReturn: Boolean,
    ): Boolean {
        val asmParamTypes = Type.getArgumentTypes(asmMethod)
        if (asmParamTypes.isEmpty() || !isHandlerParameterCompatible(expressionType, asmParamTypes[0])) {
            return false
        }
        return isHandlerReturnCompatible(expressionType, Type.getReturnType(asmMethod), allowThrowableSubtypeReturn)
    }

    /**
     * 从 `At.args` 解析局部变量过滤条件。
     *
     * 支持 `index=N` 与 `var=N` 按槽位过滤，也支持 `name=localName` 按 LocalVariableTable 变量名过滤。
     *
     * @param pointName 当前定位点名称，用于错误提示
     * @return 局部变量过滤条件；未指定时返回空过滤
     * @throws IllegalArgumentException 声明多个同类过滤条件、非整数、负数槽位或空变量名时抛出
     *
     * @author Dr (dr@der.kim)
     * @date 2026-05-31
     */
    private fun parseLocalVariableFilter(pointName: String): LocalVariableFilter {
        val slotValues =
            at.args.mapNotNull { arg ->
                val trimmed = arg.trim()
                when {
                    trimmed.startsWith("index=") -> trimmed.substringAfter("index=")
                    trimmed.startsWith("var=") -> trimmed.substringAfter("var=")
                    else -> null
                }
            }
        val nameValues =
            at.args.mapNotNull { arg ->
                val trimmed = arg.trim()
                if (trimmed.startsWith("name=")) {
                    trimmed.substringAfter("name=")
                } else {
                    null
                }
            }

        require(slotValues.size <= 1) {
            "@ModifyExpressionValue $pointName supports only one local variable slot filter in At.args"
        }
        require(nameValues.size <= 1) {
            "@ModifyExpressionValue $pointName supports only one local variable name filter in At.args"
        }

        val index =
            slotValues.singleOrNull()?.let { value ->
                val parsed =
                    value.toIntOrNull()
                        ?: throw IllegalArgumentException(
                            "@ModifyExpressionValue $pointName local variable slot filter must be an integer: $value",
                        )
                require(parsed >= 0) {
                    "@ModifyExpressionValue $pointName local variable slot filter must be non-negative: $parsed"
                }
                parsed
            }
        val name =
            nameValues.singleOrNull()?.trim()?.also { value ->
                require(value.isNotEmpty()) {
                    "@ModifyExpressionValue $pointName local variable name filter must not be blank"
                }
            }

        return LocalVariableFilter(index, name)
    }

    /**
     * 局部变量读写过滤条件。
     *
     * @property index JVM 局部变量槽位；为 `null` 时不按槽位过滤
     * @property name LocalVariableTable 中的变量名；为 `null` 时不按名称过滤
     *
     * @author Dr (dr@der.kim)
     * @date 2026-05-31
     */
    private data class LocalVariableFilter(
        val index: Int? = null,
        val name: String? = null,
    ) {
        /**
         * 当前过滤条件是否为空。
         *
         * @return 未声明槽位和名称过滤时返回 `true`
         *
         * @author Dr (dr@der.kim)
         * @date 2026-05-31
         */
        fun isEmpty(): Boolean = index == null && name == null
    }

    /**
     * 判断局部变量指令是否满足槽位和名称过滤条件。
     *
     * @param target 目标方法
     * @param insn 候选局部变量读写指令
     * @param filter 注解声明的局部变量过滤条件
     * @return 候选指令满足过滤条件时返回 `true`
     *
     * @author Dr (dr@der.kim)
     * @date 2026-05-31
     */
    private fun matchesLocalVariableFilter(
        target: MethodNode,
        insn: VarInsnNode,
        filter: LocalVariableFilter,
    ): Boolean {
        if (filter.isEmpty()) {
            return true
        }
        if (filter.index != null && insn.`var` != filter.index) {
            return false
        }
        if (filter.name == null) {
            return true
        }
        return localVariableAt(target, localVariableAnchor(insn), insn.`var`)?.name == filter.name
    }

    /**
     * 选择局部变量名称过滤使用的锚点。
     *
     * STORE 指令可能位于变量作用域起点标签之前，因此优先使用写入后的下一条真实指令判断变量名范围。
     *
     * @param insn 候选局部变量读写指令
     * @return 用于 LocalVariableTable 范围判断的锚点
     *
     * @author Dr (dr@der.kim)
     * @date 2026-05-31
     */
    private fun localVariableAnchor(insn: VarInsnNode): AbstractInsnNode =
        if (at.value == InjectionPoint.STORE) {
            nextRealInstruction(insn) ?: insn
        } else {
            insn
        }

    /**
     * 查找锚点处覆盖指定槽位的局部变量表记录。
     *
     * @param target 目标方法
     * @param anchor 待匹配的锚点指令
     * @param index JVM 局部变量槽位
     * @return 覆盖锚点的局部变量记录；不存在时返回 `null`
     *
     * @author Dr (dr@der.kim)
     * @date 2026-05-31
     */
    private fun localVariableAt(
        target: MethodNode,
        anchor: AbstractInsnNode,
        index: Int,
    ): LocalVariableNode? {
        val insns = target.instructions.toArray()
        val anchorIndex = insns.indexOf(anchor)
        if (anchorIndex < 0) {
            return null
        }

        return target.localVariables.firstOrNull { local ->
            local.index == index && local.containsInstruction(insns, anchorIndex)
        }
    }

    /**
     * 判断局部变量表记录是否覆盖给定指令下标。
     *
     * @param insns 目标方法指令数组
     * @param instructionIndex 待判断的指令下标
     * @return 指令下标处于该局部变量生命周期内时返回 `true`
     *
     * @author Dr (dr@der.kim)
     * @date 2026-05-31
     */
    private fun LocalVariableNode.containsInstruction(
        insns: Array<AbstractInsnNode>,
        instructionIndex: Int,
    ): Boolean {
        val startIndex = insns.indexOf(start)
        val endIndex = insns.indexOf(end)
        return startIndex >= 0 &&
            endIndex >= 0 &&
            instructionIndex >= startIndex &&
            instructionIndex < endIndex
    }

    /**
     * 读取 handler 首个参数作为表达式值类型。
     *
     * `@ModifyExpressionValue` 的 handler 至少需要接收一个参数，用于承载原始表达式值。
     *
     * @return handler 首参的 ASM 类型
     * @throws IllegalArgumentException handler 没有参数时抛出
     */
    private fun requireHandlerExpressionArgumentType(): Type {
        val handlerParams = Type.getArgumentTypes(asmMethod)
        if (handlerParams.isEmpty()) {
            throw IllegalArgumentException(
                "@ModifyExpressionValue handler ${asmMethod.name} must take at least one argument for the original expression value",
            )
        }
        return handlerParams[0]
    }

    /**
     * 解析指定局部变量槽位中引用值的更具体表达式类型。
     *
     * 基础类型不需要额外推断，引用类型会依次尝试目标方法参数、LocalVariableTable 与相邻指令上下文。
     * 只有推断类型能被 handler 首参接收时才会返回，避免把不相关槽位误计为候选表达式。
     *
     * @param target 目标方法
     * @param index JVM 局部变量槽位
     * @param fallbackType handler 首参类型
     * @return 推断出的引用表达式类型；无法可靠推断时返回 `null`
     */
    private fun resolveIndexedLocalExpressionType(
        target: MethodNode,
        index: Int,
        fallbackType: Type,
    ): Type? {
        if (!fallbackType.isReferenceType()) {
            return null
        }

        val headVariable = collectHeadParameters(target).firstOrNull { it.index == index }
        if (headVariable != null) {
            return headVariable.type
        }

        val localVariable = target.localVariables
            .filter { it.index == index }
            .mapNotNull { runCatching { Type.getType(it.desc) }.getOrNull() }
            .firstOrNull { it.isReferenceType() && isHandlerParameterCompatible(it, fallbackType) }
        if (localVariable != null) {
            return localVariable
        }

        return referencedTypeFromSlotInstructions(target, index, fallbackType)
    }

    /**
     * 收集目标方法参数在方法入口处占用的局部变量槽位。
     *
     * 实例方法会跳过 `this` 槽位，宽类型参数按两个槽位推进。
     *
     * @param target 目标方法
     * @return 参数起始槽位与参数类型列表
     */
    private fun collectHeadParameters(target: MethodNode): List<LocalSlotType> {
        val isStatic = (target.access and Opcodes.ACC_STATIC) != 0
        var slot = if (isStatic) 0 else 1
        return buildList {
            for (argumentType in Type.getArgumentTypes(target.desc)) {
                add(LocalSlotType(slot, argumentType))
                slot += argumentType.size
            }
        }
    }

    /**
     * 通过同一槽位附近的引用读写指令推断表达式类型。
     *
     * 该推断作为 LocalVariableTable 缺失或不完整时的兜底，只考察 `ALOAD` 与 `ASTORE` 相关上下文。
     *
     * @param target 目标方法
     * @param index JVM 局部变量槽位
     * @param fallbackType handler 首参类型
     * @return 能与 handler 首参兼容的引用类型；无法推断时返回 `null`
     */
    private fun referencedTypeFromSlotInstructions(
        target: MethodNode,
        index: Int,
        fallbackType: Type,
    ): Type? =
        target.instructions.toArray()
            .asSequence()
            .filterIsInstance<VarInsnNode>()
            .filter { it.`var` == index && it.opcode in SLOT_REFERENCE_OPS }
            .mapNotNull { inferReferenceTypeAroundSlotInstruction(target, it) }
            .firstOrNull { isHandlerParameterCompatible(it, fallbackType) }

    /**
     * 根据单条引用槽位读写指令的相邻上下文推断引用类型。
     *
     * `ASTORE` 优先使用前一条真实指令中的 `CHECKCAST` 或字符串常量特征；
     * `ALOAD` 则观察后续方法调用、字段访问、类型转换或返回指令对该引用的消费方式。
     *
     * @param target 目标方法
     * @param insn 待分析的 `ALOAD` 或 `ASTORE` 指令
     * @return 推断出的引用类型；上下文不足时返回 `null`
     */
    private fun inferReferenceTypeAroundSlotInstruction(
        target: MethodNode,
        insn: VarInsnNode,
    ): Type? {
        if (insn.opcode == Opcodes.ASTORE) {
            val previous = previousRealInstruction(insn)
            if (previous is TypeInsnNode && previous.opcode == Opcodes.CHECKCAST) {
                return Type.getObjectType(previous.desc)
            }
            if (previous is LdcInsnNode && previous.cst is String) {
                return Type.getType(String::class.java)
            }
            inferReferenceTypeFromNextLoadConsumer(target, insn)?.let { return it }
            return null
        }

        val next = nextRealInstruction(insn)
        return when (next) {
            is MethodInsnNode -> {
                val ownerType = Type.getObjectType(next.owner)
                if (next.opcode == Opcodes.INVOKEVIRTUAL || next.opcode == Opcodes.INVOKEINTERFACE) {
                    ownerType
                } else {
                    null
                }
            }
            is FieldInsnNode -> {
                val ownerType = Type.getObjectType(next.owner)
                if (next.opcode == Opcodes.GETFIELD || next.opcode == Opcodes.PUTFIELD) {
                    ownerType
                } else {
                    null
                }
            }
            is TypeInsnNode ->
                if (next.opcode == Opcodes.CHECKCAST) {
                    Type.getObjectType(next.desc)
                } else {
                    null
                }
            else ->
                if (next?.opcode == Opcodes.ARETURN) {
                    val returnType = Type.getReturnType(target.desc)
                    if (returnType.isReferenceType()) returnType else null
                } else {
                    null
                }
        }
    }

    /**
     * 从 `ASTORE` 后续第一次读取该槽位的消费场景推断引用类型。
     *
     * 如果在读取前遇到同槽位再次写入，则当前写入值的类型无法继续追踪。
     *
     * @param target 目标方法
     * @param storeInsn 当前引用写入指令
     * @return 后续读取消费场景推断出的引用类型；无法推断时返回 `null`
     */
    private fun inferReferenceTypeFromNextLoadConsumer(
        target: MethodNode,
        storeInsn: VarInsnNode,
    ): Type? {
        var current = storeInsn.next
        while (current != null) {
            if (current is VarInsnNode && current.`var` == storeInsn.`var`) {
                if (current.opcode == Opcodes.ALOAD) {
                    return inferReferenceTypeAroundSlotInstruction(target, current)
                }
                if (current.opcode in STORE_OPS) {
                    return null
                }
            }
            current = current.next
        }
        return null
    }

    /**
     * 判断局部变量读取指令的值类型是否可交给 handler 首参。
     *
     * JVM 的 `ILOAD` 覆盖 boolean、byte、short、int 与 char，引用读取只接受对象或数组 handler 参数。
     *
     * @param opcode 读取指令 opcode
     * @param handlerType handler 首参类型
     * @return 读取值类型与 handler 首参兼容时返回 `true`
     */
    private fun isLoadCompatibleWithHandler(
        opcode: Int,
        handlerType: Type,
    ): Boolean =
        when (opcode) {
            Opcodes.ILOAD -> handlerType.sort in INT_VARIABLE_TYPE_SORTS
            Opcodes.LLOAD -> handlerType == Type.LONG_TYPE
            Opcodes.FLOAD -> handlerType == Type.FLOAT_TYPE
            Opcodes.DLOAD -> handlerType == Type.DOUBLE_TYPE
            Opcodes.ALOAD -> handlerType.sort == Type.OBJECT || handlerType.sort == Type.ARRAY
            else -> false
        }

    /**
     * 判断局部变量写入指令消费的值类型是否可交给 handler 首参。
     *
     * JVM 的 `ISTORE` 覆盖 boolean、byte、short、int 与 char，引用写入只接受对象或数组 handler 参数。
     *
     * @param opcode 写入指令 opcode
     * @param handlerType handler 首参类型
     * @return 写入值类型与 handler 首参兼容时返回 `true`
     */
    private fun isStoreCompatibleWithHandler(
        opcode: Int,
        handlerType: Type,
    ): Boolean =
        when (opcode) {
            Opcodes.ISTORE -> handlerType.sort in INT_VARIABLE_TYPE_SORTS
            Opcodes.LSTORE -> handlerType == Type.LONG_TYPE
            Opcodes.FSTORE -> handlerType == Type.FLOAT_TYPE
            Opcodes.DSTORE -> handlerType == Type.DOUBLE_TYPE
            Opcodes.ASTORE -> handlerType.sort == Type.OBJECT || handlerType.sort == Type.ARRAY
            else -> false
        }

    /**
     * 改写常量加载表达式产生的常量值。
     *
     * 未声明 `at.target` 时按 handler 首参与返回类型筛选兼容常量；声明后按常量文本、`null`、类内部名或方法描述符匹配。
     * 注入逻辑插入在常量指令之后，替换已压入栈顶的常量值。
     *
     * @param target 目标方法
     * @return 实际改写的常量表达式数量
     * @throws IllegalArgumentException handler 签名不兼容时抛出
     */
    private fun injectConstant(target: MethodNode): Int {
        val inferTarget = at.target.isEmpty()
        var injectionCount = 0
        var matchedOrdinal = 0
        val insns = target.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) = resolveSliceRange(insns)
        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            if (!BytecodeUtil.isConstant(insn)) {
                continue
            }
            if (!inferTarget && !matchesConstant(insn, at.target)) {
                continue
            }

            val constantType = BytecodeUtil.getConstantType(insn) ?: continue
            if (inferTarget && !isHandlerCompatible(constantType, allowThrowableSubtypeReturn = false)) {
                continue
            }

            val currentOrdinal = matchedOrdinal++
            if (!matchesOrdinal(currentOrdinal)) {
                continue
            }

            val targetParamCount = validateHandlerSignature(target, constantType)
            val il = buildExpressionValueModification(target, constantType, targetParamCount)
            target.instructions.insert(insn, il)
            injectionCount++
        }

        return injectionCount
    }

    /**
     * 改写 `INSTANCEOF` 表达式产生的 boolean 结果。
     *
     * 显式声明类型目标时只匹配该 `INSTANCEOF` 类型；未声明目标时匹配所有 `INSTANCEOF` 结果。
     * 注入逻辑插入在 `INSTANCEOF` 之后，替换压入栈顶的原始判断结果。
     *
     * @param target 目标方法
     * @return 实际改写的类型判断表达式数量
     * @throws IllegalArgumentException handler 签名不兼容时抛出
     */
    private fun injectInstanceof(target: MethodNode): Int {
        val normalizedTarget = at.target.replace('.', '/')
        var injectionCount = 0
        var matchedOrdinal = 0
        val insns = target.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) = resolveSliceRange(insns)
        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            if (insn !is TypeInsnNode || insn.opcode != Opcodes.INSTANCEOF) {
                continue
            }
            if (normalizedTarget.isNotEmpty() && insn.desc != normalizedTarget) {
                continue
            }

            val currentOrdinal = matchedOrdinal++
            if (!matchesOrdinal(currentOrdinal)) {
                continue
            }

            val targetParamCount = validateHandlerSignature(target, Type.BOOLEAN_TYPE)
            val il = buildExpressionValueModification(target, Type.BOOLEAN_TYPE, targetParamCount)
            target.instructions.insert(insn, il)
            injectionCount++
        }

        return injectionCount
    }

    /**
     * 改写条件跳转指令的原始分支结果。
     *
     * `at.target` 可声明具体条件跳转 opcode 名称；未声明时匹配所有条件跳转。
     * 原跳转会被替换为“计算原始 boolean 结果、交给 handler、按新 boolean 结果跳转”的等价指令序列。
     *
     * @param target 目标方法
     * @return 实际改写的条件跳转数量
     * @throws IllegalArgumentException 目标 opcode 不是条件跳转或 handler 签名不兼容时抛出
     */
    private fun injectJump(target: MethodNode): Int {
        val targetOpcode = parseJumpOpcodeTarget(at.target)
        if (targetOpcode != null && targetOpcode !in CONDITIONAL_JUMP_OPS) {
            throw IllegalArgumentException(
                "@ModifyExpressionValue JUMP target must be a conditional JVM jump opcode: ${at.target}",
            )
        }

        var injectionCount = 0
        var matchedOrdinal = 0
        val insns = target.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) = resolveSliceRange(insns)
        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            if (
                insn !is JumpInsnNode ||
                insn.opcode !in CONDITIONAL_JUMP_OPS ||
                (targetOpcode != null && insn.opcode != targetOpcode)
            ) {
                continue
            }

            val currentOrdinal = matchedOrdinal++
            if (!matchesOrdinal(currentOrdinal)) {
                continue
            }

            val targetParamCount = validateHandlerSignature(target, Type.BOOLEAN_TYPE)
            val il = buildJumpExpressionValueModification(insn, target, targetParamCount)
            target.instructions.insertBefore(insn, il)
            target.instructions.remove(insn)
            injectionCount++
        }

        return injectionCount
    }

    /**
     * 构造条件跳转改写使用的替代指令序列。
     *
     * 序列会先按原跳转条件生成 `0` 或 `1`，再调用 handler 改写该 boolean 表达式，
     * 最后用 `IFNE` 复用原跳转目标标签。
     *
     * @param jumpInsn 原条件跳转指令
     * @param target 目标方法
     * @param targetParamCount handler 追加接收的目标方法参数数量
     * @return 可替换原跳转指令的指令列表
     */
    private fun buildJumpExpressionValueModification(
        jumpInsn: JumpInsnNode,
        target: MethodNode,
        targetParamCount: Int,
    ): InsnList {
        val originalTrue = LabelNode()
        val afterOriginal = LabelNode()
        val il = InsnList()
        il.add(JumpInsnNode(jumpInsn.opcode, originalTrue))
        il.add(InsnNode(Opcodes.ICONST_0))
        il.add(JumpInsnNode(Opcodes.GOTO, afterOriginal))
        il.add(originalTrue)
        il.add(InsnNode(Opcodes.ICONST_1))
        il.add(afterOriginal)
        il.add(buildExpressionValueModification(target, Type.BOOLEAN_TYPE, targetParamCount))
        il.add(JumpInsnNode(Opcodes.IFNE, jumpInsn.label))
        return il
    }

    /**
     * 改写 `tableswitch` 或 `lookupswitch` 消费前的 selector 值。
     *
     * switch selector 固定为 `Int` 表达式；当前不支持通过 `at.target` 进一步筛选。
     * 注入逻辑插入在 switch 指令之前，让原 switch 继续消费 handler 返回的新 selector。
     *
     * @param target 目标方法
     * @return 实际改写的 switch selector 数量
     * @throws IllegalArgumentException 声明了 `at.target` 或 handler 签名不兼容时抛出
     */
    private fun injectSwitch(target: MethodNode): Int {
        if (at.target.isNotEmpty()) {
            throw IllegalArgumentException("@ModifyExpressionValue SWITCH does not support at.target")
        }

        var injectionCount = 0
        var matchedOrdinal = 0
        val insns = target.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) = resolveSliceRange(insns)
        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            if (insn !is TableSwitchInsnNode && insn !is LookupSwitchInsnNode) {
                continue
            }

            val currentOrdinal = matchedOrdinal++
            if (!matchesOrdinal(currentOrdinal)) {
                continue
            }

            val targetParamCount = validateHandlerSignature(target, Type.INT_TYPE)
            val il = buildExpressionValueModification(target, Type.INT_TYPE, targetParamCount)
            target.instructions.insertBefore(insn, il)
            injectionCount++
        }

        return injectionCount
    }

    /**
     * 改写 `ATHROW` 指令即将抛出的异常对象。
     *
     * 未声明 `at.target` 时匹配所有 `ATHROW`；声明类型目标时，仅匹配前一条真实指令为同 owner `<init>` 的直接构造异常。
     * handler 可返回 `Throwable` 或其子类，返回值会继续交给原 `ATHROW` 抛出。
     *
     * @param target 目标方法
     * @return 实际改写的异常抛出表达式数量
     * @throws IllegalArgumentException handler 签名不兼容时抛出
     */
    private fun injectThrow(target: MethodNode): Int {
        val normalizedTarget = at.target.replace('.', '/')
        var injectionCount = 0
        var matchedOrdinal = 0
        val insns = target.instructions.toArray()
        val (sliceStartIndex, sliceEndIndex) = resolveSliceRange(insns)
        for ((index, insn) in insns.withIndex()) {
            if (index < sliceStartIndex || index >= sliceEndIndex) {
                continue
            }
            if (insn.opcode != Opcodes.ATHROW) {
                continue
            }
            if (normalizedTarget.isNotEmpty() && directThrownTypeInternalName(insn) != normalizedTarget) {
                continue
            }

            val currentOrdinal = matchedOrdinal++
            if (!matchesOrdinal(currentOrdinal)) {
                continue
            }

            val throwableType = Type.getType(Throwable::class.java)
            val targetParamCount = validateHandlerSignature(target, throwableType, allowThrowableSubtypeReturn = true)
            val il = buildExpressionValueModification(target, throwableType, targetParamCount)
            target.instructions.insertBefore(insn, il)
            injectionCount++
        }

        return injectionCount
    }

    /**
     * 推断 `ATHROW` 前直接构造异常的内部名。
     *
     * 只有前一条真实指令是构造器 `<init>` 调用时才认为该异常类型可被精确识别。
     *
     * @param throwInsn `ATHROW` 指令
     * @return 直接构造异常的 owner 内部名；无法识别时返回 `null`
     */
    private fun directThrownTypeInternalName(throwInsn: AbstractInsnNode): String? {
        val previous = previousRealInstruction(throwInsn)
        if (previous is MethodInsnNode &&
            previous.opcode == Opcodes.INVOKESPECIAL &&
            previous.name == "<init>"
        ) {
            return previous.owner
        }
        return null
    }

    /**
     * 判断常量指令是否匹配注解中声明的常量目标。
     *
     * `null` 常量使用文本 `null` 匹配；`Type` 常量按方法描述符或类内部名匹配；其他常量按 `toString()` 结果匹配。
     *
     * @param insn 待检查的常量指令
     * @param expected 注解中声明的常量目标文本
     * @return 常量值匹配目标文本时返回 `true`
     */
    private fun matchesConstant(
        insn: AbstractInsnNode,
        expected: String,
    ): Boolean {
        val value = BytecodeUtil.getConstant(insn)
        if (value == null) {
            return expected == "null"
        }
        if (value is Type) {
            return if (value.sort == Type.METHOD) {
                value.descriptor == expected
            } else {
                value.internalName == expected.replace('.', '/')
            }
        }
        return value.toString() == expected
    }

    /**
     * 构造通用表达式值改写指令序列。
     *
     * 序列会先把栈顶原表达式值暂存到新局部变量槽位，再准备 handler owner、原表达式值与目标方法参数，
     * 调用 handler 后按需要把引用返回值转换回原表达式类型。
     *
     * @param target 目标方法
     * @param expressionType 原表达式值类型
     * @param targetParamCount handler 追加接收的目标方法参数数量
     * @return 可插入到目标方法中的表达式值改写指令列表
     */
    private fun buildExpressionValueModification(
        target: MethodNode,
        expressionType: Type,
        targetParamCount: Int,
    ): InsnList {
        val il = InsnList()
        val valueIndex = nextLocalIndex(target)

        storeStackValue(il, expressionType, valueIndex)
        addHandlerOwner(il)
        loadFromVariable(il, expressionType, valueIndex)
        loadTargetMethodParameters(il, target, targetParamCount)
        il.add(
            MethodInsnNode(
                handlerOpcode(),
                Type.getType(asmInfo.asmClass).internalName,
                asmMethod.name,
                Type.getMethodDescriptor(asmMethod),
                false,
            ),
        )
        addExpressionCastIfNeeded(il, expressionType)

        return il
    }

    /**
     * 校验 handler 签名并返回其请求的目标方法参数数量。
     *
     * handler 首参必须接收原表达式值，返回类型必须能作为替换值回到原表达式位置。
     * 首参之后的参数会按目标方法参数顺序追加传入，因此数量不能超过目标方法参数数量且类型必须兼容。
     *
     * @param target 目标方法
     * @param expressionType 原表达式值类型
     * @param allowThrowableSubtypeReturn 是否允许异常改写 handler 返回 `Throwable` 子类型
     * @return handler 追加请求的目标方法参数数量
     * @throws IllegalArgumentException handler 参数、返回类型或追加参数声明不兼容时抛出
     */
    private fun validateHandlerSignature(
        target: MethodNode,
        expressionType: Type,
        allowThrowableSubtypeReturn: Boolean = false,
    ): Int {
        val asmParamTypes = Type.getArgumentTypes(asmMethod)
        if (asmParamTypes.isEmpty() || !isHandlerParameterCompatible(expressionType, asmParamTypes[0])) {
            throw IllegalArgumentException(
                "@ModifyExpressionValue handler ${asmMethod.name} first parameter must be $expressionType " +
                    "or compatible Object/Any, " +
                    "actual ${asmParamTypes.toList()}",
            )
        }

        val asmReturnType = Type.getReturnType(asmMethod)
        if (!isHandlerReturnCompatible(expressionType, asmReturnType, allowThrowableSubtypeReturn)) {
            throw IllegalArgumentException(
                "@ModifyExpressionValue handler ${asmMethod.name} return type $asmReturnType " +
                    "must match expression type $expressionType",
            )
        }

        val targetParamTypes = Type.getArgumentTypes(target.desc)
        val requestedTargetParamCount = asmParamTypes.size - 1
        if (requestedTargetParamCount > targetParamTypes.size) {
            throw IllegalArgumentException(
                "@ModifyExpressionValue handler ${asmMethod.name} " +
                    "requests $requestedTargetParamCount target parameter(s), " +
                    "but target method ${target.name}${target.desc} has only ${targetParamTypes.size}",
            )
        }

        for (index in 0 until requestedTargetParamCount) {
            val expected = targetParamTypes[index]
            val actual = asmParamTypes[index + 1]
            if (!isHandlerParameterCompatible(expected, actual)) {
                throw IllegalArgumentException(
                    "@ModifyExpressionValue handler ${asmMethod.name} target parameter #$index mismatch: " +
                        "expected $expected, actual $actual",
                )
            }
        }

        return requestedTargetParamCount
    }

    /**
     * 判断 handler 参数类型是否能接收期望值类型。
     *
     * 基础类型必须精确一致；引用类型允许 handler 参数是期望类型的父类、接口、`Object` 或 `Any`。
     *
     * @param expected 调用点实际提供的值类型
     * @param actual handler 声明的参数类型
     * @return handler 参数能接收该值时返回 `true`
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
        return runCatching {
            val expectedClass = loadReferenceClass(expected)
            loadReferenceClass(actual).isAssignableFrom(expectedClass)
        }.getOrDefault(false)
    }

    /**
     * 判断 handler 返回类型是否能作为表达式替换值。
     *
     * 基础类型必须精确一致；引用类型允许返回原表达式类型的子类型，也允许用 `Object` 或 `Any` 作为泛型返回。
     * 异常抛出场景可额外允许返回 `Throwable` 子类型。
     *
     * @param expressionType 原表达式值类型
     * @param handlerReturnType handler 声明的返回类型
     * @param allowThrowableSubtypeReturn 是否允许返回 `Throwable` 子类型
     * @return handler 返回值可放回原表达式位置时返回 `true`
     */
    private fun isHandlerReturnCompatible(
        expressionType: Type,
        handlerReturnType: Type,
        allowThrowableSubtypeReturn: Boolean,
    ): Boolean {
        if (expressionType == handlerReturnType) {
            return true
        }
        if (handlerReturnType == Type.VOID_TYPE) {
            return false
        }
        if (allowThrowableSubtypeReturn && Throwable::class.java.isAssignableFrom(asmMethod.returnType)) {
            return true
        }
        if (!expressionType.isReferenceType() || !handlerReturnType.isReferenceType()) {
            return false
        }
        if (handlerReturnType.sort == Type.OBJECT &&
            (handlerReturnType.internalName == "java/lang/Object" || handlerReturnType.internalName == "kotlin/Any")
        ) {
            return true
        }
        return runCatching {
            val expressionClass = loadReferenceClass(expressionType)
            expressionClass.isAssignableFrom(asmMethod.returnType)
        }.getOrDefault(false)
    }

    /**
     * 判断 ASM 类型是否为 JVM 引用类型。
     *
     * @return 对象或数组类型返回 `true`
     */
    private fun Type.isReferenceType(): Boolean = sort == Type.OBJECT || sort == Type.ARRAY

    /**
     * 在 handler 返回引用泛型时补充回原表达式类型的 `CHECKCAST`。
     *
     * 基础类型不需要也不能插入引用转换；引用类型只有在 handler 返回类型不同于表达式类型时才补 cast。
     *
     * @param il 待追加的指令列表
     * @param expressionType 原表达式值类型
     */
    private fun addExpressionCastIfNeeded(
        il: InsnList,
        expressionType: Type,
    ) {
        val handlerReturnType = Type.getReturnType(asmMethod)
        if (expressionType != handlerReturnType && expressionType.isReferenceType()) {
            il.add(TypeInsnNode(Opcodes.CHECKCAST, expressionType.internalName))
        }
    }

    /**
     * 使用 ASM 类所在 ClassLoader 加载引用类型对应的运行时类。
     *
     * 数组类型使用描述符转换出的二进制名称，普通对象类型使用 ASM 的 class name。
     *
     * @param type 待加载的引用类型
     * @return 对应的运行时 [Class]
     * @throws ClassNotFoundException 运行时类无法加载时抛出
     */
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
     * 查找与 `NEW` 指令配对的构造器调用。
     *
     * 当同一 owner 出现嵌套 `NEW` 时，会用计数跳过内层构造器，确保返回当前 `NEW` 对应的 `<init>`。
     *
     * @param newInsn 待匹配的 `NEW` 指令
     * @return 与该 `NEW` 配对的构造器调用指令
     * @throws IllegalArgumentException 找不到配对构造器调用时抛出
     */
    private fun findConstructorInvocation(newInsn: TypeInsnNode): MethodInsnNode {
        var nestedSameOwnerNewCount = 0
        var current = newInsn.next
        while (current != null) {
            if (current is TypeInsnNode && current.opcode == Opcodes.NEW && current.desc == newInsn.desc) {
                nestedSameOwnerNewCount++
            } else if (
                current is MethodInsnNode &&
                current.opcode == Opcodes.INVOKESPECIAL &&
                current.owner == newInsn.desc &&
                current.name == "<init>"
            ) {
                if (nestedSameOwnerNewCount == 0) {
                    return current
                }
                nestedSameOwnerNewCount--
            }
            current = current.next
        }

        throw IllegalArgumentException("@ModifyExpressionValue cannot find constructor call for NEW ${newInsn.desc}")
    }

    /**
     * 查找上一条具有真实 opcode 的指令。
     *
     * Label、Frame、LineNumber 等伪指令会被跳过。
     *
     * @param insn 当前指令
     * @return 上一条真实指令；不存在时返回 `null`
     */
    private fun previousRealInstruction(insn: AbstractInsnNode): AbstractInsnNode? {
        var current = insn.previous
        while (current != null && current.opcode < 0) {
            current = current.previous
        }
        return current
    }

    /**
     * 查找下一条具有真实 opcode 的指令。
     *
     * Label、Frame、LineNumber 等伪指令会被跳过。
     *
     * @param insn 当前指令
     * @return 下一条真实指令；不存在时返回 `null`
     */
    private fun nextRealInstruction(insn: AbstractInsnNode): AbstractInsnNode? {
        var current = insn.next
        while (current != null && current.opcode < 0) {
            current = current.next
        }
        return current
    }

    /**
     * 按 handler 请求数量加载目标方法的前若干参数。
     *
     * 实例方法从槽位 1 开始跳过 `this`，静态方法从槽位 0 开始；宽类型参数会推进两个槽位。
     *
     * @param il 待追加的指令列表
     * @param target 目标方法
     * @param requestedTargetParamCount handler 请求追加的目标方法参数数量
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
            loadFromVariable(il, paramType, paramVarIndex)
            paramVarIndex += paramType.size
        }
    }

    /**
     * 从局部变量槽位加载指定类型的值到操作数栈。
     *
     * @param il 待追加的指令列表
     * @param paramType 待读取的值类型
     * @param varIndex 局部变量槽位
     */
    private fun loadFromVariable(
        il: InsnList,
        paramType: Type,
        varIndex: Int,
    ) {
        InstructionUtil.loadParam(paramType, varIndex).let { il.add(it) }
    }

    /**
     * 将栈顶表达式值按类型存入局部变量槽位。
     *
     * 基础类型使用对应 `xSTORE`，引用和数组类型使用 `ASTORE`。
     *
     * @param il 待追加的指令列表
     * @param paramType 栈顶值类型
     * @param varIndex 局部变量槽位
     */
    private fun storeStackValue(
        il: InsnList,
        paramType: Type,
        varIndex: Int,
    ) {
        when (paramType.sort) {
            Type.BOOLEAN, Type.BYTE, Type.SHORT, Type.INT, Type.CHAR -> il.add(VarInsnNode(Opcodes.ISTORE, varIndex))
            Type.LONG -> il.add(VarInsnNode(Opcodes.LSTORE, varIndex))
            Type.FLOAT -> il.add(VarInsnNode(Opcodes.FSTORE, varIndex))
            Type.DOUBLE -> il.add(VarInsnNode(Opcodes.DSTORE, varIndex))
            else -> il.add(VarInsnNode(Opcodes.ASTORE, varIndex))
        }
    }

    /**
     * 为非静态 handler 准备调用接收者。
     *
     * 静态 handler 不需要 owner；Kotlin object 使用 `INSTANCE` 单例字段，普通类会调用无参构造器创建实例。
     *
     * @param il 待追加的指令列表
     */
    private fun addHandlerOwner(il: InsnList) {
        if (isHandlerStatic()) {
            return
        }

        val ownerType = Type.getType(asmInfo.asmClass)
        if (isKotlinObject()) {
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

    /**
     * 选择调用 handler 时使用的 JVM invoke opcode。
     *
     * @return 静态 handler 返回 [Opcodes.INVOKESTATIC]，实例 handler 返回 [Opcodes.INVOKEVIRTUAL]
     */
    private fun handlerOpcode(): Int =
        if (isHandlerStatic()) {
            Opcodes.INVOKESTATIC
        } else {
            Opcodes.INVOKEVIRTUAL
        }

    /**
     * 判断 handler 方法是否为静态方法。
     *
     * @return handler 带有 [Modifier.STATIC] 标志时返回 `true`
     */
    private fun isHandlerStatic(): Boolean = (asmMethod.modifiers and Modifier.STATIC) != 0

    /**
     * 判断当前表达式匹配序号是否满足用户声明的 ordinal 过滤。
     *
     * @param currentOrdinal 已通过目标、切片与 handler 兼容性过滤的候选序号
     * @return 未声明 ordinal 或序号一致时返回 `true`
     */
    private fun matchesOrdinal(currentOrdinal: Int): Boolean = ordinal < 0 || currentOrdinal == ordinal

    /**
     * 解析表达式匹配使用的切片指令范围。
     *
     * `slice.from` 命中后从边界后一条指令开始匹配，`slice.to` 命中位置本身不参与匹配。
     * 任一边界声明但无法命中时返回空范围，避免目标字节码漂移后误改写切片外表达式。
     *
     * @param insns 目标方法指令数组
     * @return 可遍历的半开区间 `[start, end)`
     */
    private fun resolveSliceRange(insns: Array<AbstractInsnNode>): Pair<Int, Int> =
        SliceBoundaryResolver.resolveRange(
            insns,
            slice,
            "@ModifyExpressionValue",
            SliceBoundaryResolver.GENERAL_BOUNDARIES,
        )

    /**
     * 解析条件跳转定位点声明的 opcode 目标。
     *
     * 支持 JVM 跳转 opcode 名称或 opcode 数字；空字符串表示不按具体跳转类型过滤。
     *
     * @param target 注解中声明的跳转目标
     * @return 对应 JVM opcode；未声明时返回 `null`
     * @throws IllegalArgumentException 目标不是合法跳转 opcode 时抛出
     */
    private fun parseJumpOpcodeTarget(target: String): Int? {
        if (target.isEmpty()) {
            return null
        }

        val normalized = target.trim().uppercase()
        normalized.toIntOrNull()?.let { opcode ->
            require(opcode in JUMP_OPS) {
                "@ModifyExpressionValue JUMP target opcode must be a JVM jump opcode: $target"
            }
            return opcode
        }

        return JUMP_OPCODE_NAMES[normalized]
            ?: throw IllegalArgumentException(
                "@ModifyExpressionValue JUMP target must be a jump opcode name or number: $target",
            )
    }

    /**
     * 解析注解中声明的方法目标签名。
     *
     * 支持 `owner/name(desc)`、`owner.name(desc)` 与 `name(desc)` 形式。
     * 未携带 owner 时只按方法名与描述符匹配；未携带描述符时返回 `null` 描述符供调用方判定非法。
     *
     * @param signature 注解中声明的目标签名
     * @return `owner`、`name`、`desc` 三元组；缺失部分以 `null` 表示
     */
    private fun parseTargetMethod(signature: String): Triple<String?, String?, String?> {
        if (signature.isEmpty()) {
            return Triple(null, null, null)
        }

        val parenIndex = signature.indexOf('(')
        if (parenIndex < 0) {
            return Triple(null, signature, null)
        }

        val ownerAndName = signature.substring(0, parenIndex)
        val desc = signature.substring(parenIndex)
        val slashIndex = ownerAndName.lastIndexOf('/')
        val dotIndex = ownerAndName.lastIndexOf('.')
        val separatorIndex = maxOf(slashIndex, dotIndex)

        return if (separatorIndex >= 0) {
            Triple(
                ownerAndName.substring(0, separatorIndex).replace('.', '/'),
                ownerAndName.substring(separatorIndex + 1),
                desc,
            )
        } else {
            Triple(null, ownerAndName, desc)
        }
    }

    /**
     * 解析注解中声明的字段目标。
     *
     * 支持 `owner/name:desc`、`owner.name:desc`、`name:desc` 与仅字段名形式。
     * 未携带 owner 时不限制字段 owner，未携带描述符时不限制字段描述符。
     *
     * @param signature 注解中声明的字段目标
     * @return 解析后的字段 owner、名称与描述符
     */
    private fun parseFieldTarget(signature: String): FieldTarget {
        if (signature.isEmpty()) {
            return FieldTarget(null, null, null)
        }

        val colonIndex = signature.indexOf(':')
        val ownerAndName = if (colonIndex >= 0) signature.substring(0, colonIndex) else signature
        val desc = if (colonIndex >= 0) signature.substring(colonIndex + 1) else null
        val slashIndex = ownerAndName.lastIndexOf('/')
        val dotIndex = ownerAndName.lastIndexOf('.')
        val separatorIndex = maxOf(slashIndex, dotIndex)

        return if (separatorIndex >= 0) {
            FieldTarget(
                owner = ownerAndName.substring(0, separatorIndex).replace('.', '/'),
                name = ownerAndName.substring(separatorIndex + 1),
                desc = desc,
            )
        } else {
            FieldTarget(owner = null, name = ownerAndName, desc = desc)
        }
    }

    /**
     * 判断字段访问指令是否匹配字段目标。
     *
     * 字段 owner、名称与描述符均允许为空；为空的部分不会参与过滤。
     *
     * @param insn 待检查的字段访问指令
     * @param target 解析后的字段目标
     * @return 字段访问匹配目标时返回 `true`
     */
    private fun matchesTargetField(
        insn: FieldInsnNode,
        target: FieldTarget,
    ): Boolean {
        if (target.owner != null && insn.owner != target.owner) {
            return false
        }
        if (target.name != null && insn.name != target.name) {
            return false
        }
        return target.desc == null || insn.desc == target.desc
    }

    /**
     * 判断普通方法调用是否匹配目标调用点。
     *
     * @param insn 待检查的方法调用指令
     * @param targetOwner 目标 owner；为 `null` 时不限制 owner
     * @param targetName 目标方法名
     * @param targetDesc 目标方法描述符；为 `null` 时不限制描述符
     * @return 调用指令匹配目标时返回 `true`
     */
    private fun matchesTargetMethod(
        insn: MethodInsnNode,
        targetOwner: String?,
        targetName: String,
        targetDesc: String?,
    ): Boolean {
        if (targetOwner != null && insn.owner != targetOwner) {
            return false
        }
        if (insn.name != targetName) {
            return false
        }
        return targetDesc == null || insn.desc == targetDesc
    }

    /**
     * 判断 `invokedynamic` 指令是否匹配目标调用点或切片边界。
     *
     * owner 匹配 bootstrap method owner；名称可匹配动态调用名或 bootstrap method 名。
     *
     * @param insn 待检查的 `invokedynamic` 指令
     * @param targetOwner 目标 bootstrap owner；为 `null` 时不限制 owner
     * @param targetName 目标动态调用名或 bootstrap method 名
     * @param targetDesc 目标动态调用描述符；为 `null` 时不限制描述符
     * @return 指令匹配目标时返回 `true`
     */
    private fun matchesTargetInvokeDynamic(
        insn: InvokeDynamicInsnNode,
        targetOwner: String?,
        targetName: String,
        targetDesc: String?,
    ): Boolean {
        if (targetOwner != null && insn.bsm.owner != targetOwner) {
            return false
        }
        if (insn.name != targetName && insn.bsm.name != targetName) {
            return false
        }
        return targetDesc == null || insn.desc == targetDesc
    }

    /**
     * 提取调用指令的可读名称。
     *
     * 该名称只用于错误提示，非调用指令返回占位文本。
     *
     * @param insn 待描述的指令
     * @return 普通调用或动态调用名称；非调用指令返回 `<unknown>`
     */
    private fun callName(insn: AbstractInsnNode): String =
        when (insn) {
            is MethodInsnNode -> insn.name
            is InvokeDynamicInsnNode -> insn.name
            else -> "<unknown>"
        }

    /**
     * 向前追踪数组操作指令使用的数组字段来源。
     *
     * 追踪遇到字段读取且字段目标匹配时返回该字段；遇到方法调用、数组读写或不匹配字段时停止，
     * 避免跨越可能改变栈形态的复杂表达式。
     *
     * @param arrayInsn 数组读取、写入或长度指令
     * @param target 期望的数组字段目标
     * @return 产生数组引用的字段读取指令；无法确认来源时返回 `null`
     * @throws IllegalArgumentException 匹配字段不是数组类型时抛出
     */
    private fun findArrayFieldProducer(
        arrayInsn: AbstractInsnNode,
        target: FieldTarget,
    ): FieldInsnNode? {
        var cursor = arrayInsn.previous
        while (cursor != null) {
            if (cursor is FieldInsnNode) {
                if (cursor.opcode in FIELD_READ_OPS && matchesTargetField(cursor, target)) {
                    val fieldType = Type.getType(cursor.desc)
                    if (fieldType.sort != Type.ARRAY) {
                        throw IllegalArgumentException(
                            "@ModifyExpressionValue array target must be an array field: ${cursor.owner}.${cursor.name}:${cursor.desc}",
                        )
                    }
                    return cursor
                }
                return null
            }
            if (cursor is MethodInsnNode || cursor.opcode in ARRAY_READ_OPS || cursor.opcode in ARRAY_WRITE_OPS) {
                return null
            }
            cursor = cursor.previous
        }
        return null
    }

    /**
     * 计算可用于暂存表达式值的下一个局部变量槽位。
     *
     * 方法会综合目标方法参数、LocalVariableTable 与现有 Var 指令的最大占用槽位，
     * 避免新建临时槽位覆盖已有局部变量或宽类型的第二个槽位。
     *
     * @param target 目标方法
     * @return 第一个可安全使用的局部变量槽位
     */
    private fun nextLocalIndex(target: MethodNode): Int {
        var maxIndex = if ((target.access and Opcodes.ACC_STATIC) != 0) 0 else 1
        for (paramType in Type.getArgumentTypes(target.desc)) {
            maxIndex += paramType.size
        }
        for (localVar in target.localVariables) {
            maxIndex = maxOf(maxIndex, localVar.index + Type.getType(localVar.desc).size)
        }
        for (insn in target.instructions.toArray()) {
            if (insn is VarInsnNode) {
                val size =
                    when (insn.opcode) {
                        Opcodes.LLOAD, Opcodes.LSTORE, Opcodes.DLOAD, Opcodes.DSTORE -> 2
                        else -> 1
                    }
                maxIndex = maxOf(maxIndex, insn.`var` + size)
            }
        }
        return maxIndex
    }

    /**
     * 字段表达式匹配使用的字段目标描述。
     *
     * @property owner 字段 owner；为 `null` 时不限制 owner
     * @property name 字段名；为 `null` 时不限制字段名
     * @property desc 字段描述符；为 `null` 时不限制描述符
     */
    private data class FieldTarget(
        val owner: String?,
        val name: String?,
        val desc: String?,
    )

    /**
     * 局部变量槽位与其类型的配对信息。
     *
     * @property index JVM 局部变量槽位
     * @property type 该槽位承载的值类型
     */
    private data class LocalSlotType(
        val index: Int,
        val type: Type,
    )

    /**
     * `array=` 参数解析出的数组访问模式。
     */
    private enum class ArrayAccessMode {
        /** 不启用数组访问特殊模式。 */
        NONE,

        /** 改写数组元素读取结果。 */
        GET,

        /** 改写数组元素写入值。 */
        SET,

        /** 改写数组长度结果。 */
        LENGTH,
    }

    private companion object {
        private val FIELD_READ_OPS = setOf(Opcodes.GETFIELD, Opcodes.GETSTATIC)
        private val FIELD_WRITE_OPS = setOf(Opcodes.PUTFIELD, Opcodes.PUTSTATIC)
        private val LOAD_OPS = setOf(Opcodes.ILOAD, Opcodes.LLOAD, Opcodes.FLOAD, Opcodes.DLOAD, Opcodes.ALOAD)
        private val STORE_OPS = setOf(Opcodes.ISTORE, Opcodes.LSTORE, Opcodes.FSTORE, Opcodes.DSTORE, Opcodes.ASTORE)
        private val SLOT_REFERENCE_OPS = setOf(Opcodes.ALOAD, Opcodes.ASTORE)
        private val INT_VARIABLE_TYPE_SORTS = setOf(Type.BOOLEAN, Type.BYTE, Type.SHORT, Type.INT, Type.CHAR)
        private val ARRAY_READ_OPS =
            setOf(
                Opcodes.IALOAD,
                Opcodes.LALOAD,
                Opcodes.FALOAD,
                Opcodes.DALOAD,
                Opcodes.AALOAD,
                Opcodes.BALOAD,
                Opcodes.CALOAD,
                Opcodes.SALOAD,
            )
        private val ARRAY_WRITE_OPS =
            setOf(
                Opcodes.IASTORE,
                Opcodes.LASTORE,
                Opcodes.FASTORE,
                Opcodes.DASTORE,
                Opcodes.AASTORE,
                Opcodes.BASTORE,
                Opcodes.CASTORE,
                Opcodes.SASTORE,
            )
        private val JUMP_OPCODE_NAMES =
            mapOf(
                "IFEQ" to Opcodes.IFEQ,
                "IFNE" to Opcodes.IFNE,
                "IFLT" to Opcodes.IFLT,
                "IFGE" to Opcodes.IFGE,
                "IFGT" to Opcodes.IFGT,
                "IFLE" to Opcodes.IFLE,
                "IF_ICMPEQ" to Opcodes.IF_ICMPEQ,
                "IF_ICMPNE" to Opcodes.IF_ICMPNE,
                "IF_ICMPLT" to Opcodes.IF_ICMPLT,
                "IF_ICMPGE" to Opcodes.IF_ICMPGE,
                "IF_ICMPGT" to Opcodes.IF_ICMPGT,
                "IF_ICMPLE" to Opcodes.IF_ICMPLE,
                "IF_ACMPEQ" to Opcodes.IF_ACMPEQ,
                "IF_ACMPNE" to Opcodes.IF_ACMPNE,
                "GOTO" to Opcodes.GOTO,
                "JSR" to Opcodes.JSR,
                "IFNULL" to Opcodes.IFNULL,
                "IFNONNULL" to Opcodes.IFNONNULL,
            )
        private val JUMP_OPS = JUMP_OPCODE_NAMES.values.toSet()
        private val CONDITIONAL_JUMP_OPS = JUMP_OPS - setOf(Opcodes.GOTO, Opcodes.JSR)
    }
}
