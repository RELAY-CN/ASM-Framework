/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector

import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.Slice
import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.utils.transformer.ClassHierarchy
import kim.der.relaycn.asm.injector.impl.*
import kim.der.relaycn.asm.data.MixinMethod
import kim.der.relaycn.asm.data.MixinAnnotations

/**
 * ASM 注入器工厂。
 *
 * 根据注解解析阶段得到的注入点与参数，创建对应的 [AsmInjector] 实现。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
object AsmInjectorFactory {
    /**
     * 创建普通注入器。
     *
     * 直接调用此底层工厂只有方法节点上下文；需要目标字段元数据的
     * [kim.der.relaycn.asm.api.annotation.FieldValue] 应通过 [kim.der.relaycn.asm.transformer.AsmProcessor] 转换。
     *
     * @param injectionPoint 注入点类型
     * @param method ASM 方法
     * @param asmInfo ASM 注册信息
     * @param hierarchy 与参数验证、frame 写入共用的本次转换上下文
     * @return 对应注入点的注入器
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun createInjector(
        injectionPoint: InjectionPoint,
        method: MixinMethod,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
    ): AsmInjector =
        when (injectionPoint) {
            InjectionPoint.HEAD -> HeadInjector(method, asmInfo, hierarchy)
            InjectionPoint.TAIL -> TailInjector(method, asmInfo, hierarchy)
            InjectionPoint.RETURN -> ReturnInjector(method, asmInfo, hierarchy)
            InjectionPoint.EXCEPTION_EXIT -> ExceptionExitInjector(method, asmInfo, hierarchy)
            InjectionPoint.INVOKE -> InvokeInjector(method, asmInfo, hierarchy, injectionPoint)
            InjectionPoint.INVOKE_ASSIGN -> InvokeInjector(method, asmInfo, hierarchy, injectionPoint)
            InjectionPoint.INVOKE_STRING,
            InjectionPoint.FIELD,
            InjectionPoint.FIELD_ASSIGN,
            InjectionPoint.NEW,
            InjectionPoint.CAST,
            InjectionPoint.INSTANCEOF,
            InjectionPoint.JUMP,
            InjectionPoint.SWITCH,
            InjectionPoint.CONSTANT,
            InjectionPoint.LOAD,
            InjectionPoint.STORE,
            InjectionPoint.THROW,
            InjectionPoint.ARRAY_LENGTH,
            -> InstructionPointInjector(method, asmInfo, hierarchy, injectionPoint)
        }

    /**
     * 创建 ModifyArg 注入器。
     *
     * @param method ASM 方法
     * @param asmInfo ASM 注册信息
     * @param hierarchy 与参数验证、frame 写入共用的本次转换上下文
     * @param index 要修改的参数索引
     * @param at 调用点定位；默认 HEAD 时保持入口参数改写语义
     * @param ordinal 匹配调用点序号；负数表示处理全部匹配调用点
     * @param slice 切片范围；当前 INVOKE 调用点参数修改支持 INVOKE、FIELD、FIELD_ASSIGN 与 CONSTANT 边界切片
     * @return ModifyArg 注入器
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun createModifyArgInjector(
        method: MixinMethod,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
        index: Int,
        at: At = At(),
        ordinal: Int = -1,
        slice: Slice = Slice(),
    ): AsmInjector = ModifyArgInjector(method, asmInfo, hierarchy, index, at, ordinal, slice)

    /**
     * 创建 ModifyArgs 注入器。
     *
     * @param method ASM 方法
     * @param asmInfo ASM 注册信息
     * @param hierarchy 与参数验证、frame 写入共用的本次转换上下文
     * @param at 调用点定位；当前仅支持 INVOKE
     * @param ordinal 匹配调用点序号；负数表示处理全部匹配调用点
     * @param slice 切片范围；当前 INVOKE 调用点参数组修改支持 INVOKE、FIELD、FIELD_ASSIGN 与 CONSTANT 边界切片
     * @return ModifyArgs 注入器
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun createModifyArgsInjector(
        method: MixinMethod,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
        at: At,
        ordinal: Int = -1,
        slice: Slice = Slice(),
    ): AsmInjector = ModifyArgsInjector(method, asmInfo, hierarchy, at, ordinal, slice)

    /**
     * 创建 ModifyReceiver 注入器。
     *
     * @param method ASM 方法
     * @param asmInfo ASM 注册信息
     * @param hierarchy 与参数验证、frame 写入共用的本次转换上下文
     * @param at 调用点定位；当前支持 INVOKE、FIELD 与 FIELD_ASSIGN
     * @param ordinal 匹配调用点序号；负数表示处理全部匹配调用点
     * @param slice 切片范围；当前 INVOKE、FIELD 与 FIELD_ASSIGN receiver 改写支持 INVOKE、FIELD、FIELD_ASSIGN 与 CONSTANT 边界切片
     * @return ModifyReceiver 注入器
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun createModifyReceiverInjector(
        method: MixinMethod,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
        at: At,
        ordinal: Int = -1,
        slice: Slice = Slice(),
    ): AsmInjector = ModifyReceiverInjector(method, asmInfo, hierarchy, at, ordinal, slice)

    /**
     * 创建 WrapOperation 注入器。
     *
     * @param method ASM 方法
     * @param asmInfo ASM 注册信息
     * @param hierarchy 与参数验证、frame 写入共用的本次转换上下文
     * @param at 操作点定位；当前支持 INVOKE、FIELD、FIELD_ASSIGN、NEW、CAST、INSTANCEOF、ARRAY_LENGTH、LOAD、STORE、JUMP、SWITCH、CONSTANT 与 THROW
     * @param ordinal 匹配调用点序号；负数表示处理全部匹配调用点
     * @param slice 切片范围；当前调用、字段、数组、裸 ARRAYLENGTH、NEW、CAST、INSTANCEOF、LOAD、STORE、JUMP、SWITCH、CONSTANT 与 THROW
     * 操作包裹支持 INVOKE、FIELD、FIELD_ASSIGN 与 CONSTANT 边界切片
     * @return WrapOperation 注入器
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun createWrapOperationInjector(
        method: MixinMethod,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
        at: At,
        ordinal: Int = -1,
        slice: Slice = Slice(),
    ): AsmInjector = WrapOperationInjector(method, asmInfo, hierarchy, at, ordinal, slice)

    /** 带目标类上下文的入口，支持保留 invokedynamic 的 JVM 链接语义。 */
    fun createWrapOperationInjector(
        method: MixinMethod,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
        at: At,
        ordinal: Int,
        slice: Slice,
        targetClass: org.objectweb.asm.tree.ClassNode,
    ): AsmInjector = WrapOperationInjector(method, asmInfo, hierarchy, at, ordinal, slice, targetClass)

    /**
     * 创建 WrapWithCondition 注入器。
     *
     * @param method ASM 方法
     * @param asmInfo ASM 注册信息
     * @param hierarchy 与参数验证、frame 写入共用的本次转换上下文
     * @param at 调用点定位；当前支持 INVOKE、INVOKE_ASSIGN、FIELD、FIELD_ASSIGN、ARRAY_LENGTH、LOAD、STORE、NEW、CAST、INSTANCEOF、CONSTANT、JUMP、SWITCH 与 THROW
     * @param ordinal 匹配点序号；负数表示处理全部匹配点
     * @param slice 切片范围；当前 INVOKE、INVOKE_ASSIGN、FIELD、FIELD_ASSIGN、ARRAY_LENGTH、LOAD、STORE、NEW、CAST、INSTANCEOF、CONSTANT、JUMP、SWITCH 与 THROW 条件包裹支持 INVOKE、FIELD、FIELD_ASSIGN 与 CONSTANT 边界切片
     * @return WrapWithCondition 注入器
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun createWrapWithConditionInjector(
        method: MixinMethod,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
        at: At,
        ordinal: Int = -1,
        slice: Slice = Slice(),
    ): AsmInjector = WrapWithConditionInjector(method, asmInfo, hierarchy, at, ordinal, slice)

    /**
     * 创建 ModifyExpressionValue 注入器。
     *
     * @param method ASM 方法
     * @param asmInfo ASM 注册信息
     * @param hierarchy 与参数验证、frame 写入共用的本次转换上下文
     * @param at 表达式定位；当前支持 INVOKE、INVOKE_ASSIGN、FIELD、FIELD_ASSIGN、NEW、CAST、INSTANCEOF、ARRAY_LENGTH、LOAD、STORE、JUMP、SWITCH、CONSTANT 与 THROW
     * @param ordinal 匹配调用点序号；负数表示处理全部匹配调用点
     * @param slice 切片范围；当前调用返回、字段读取、字段写入值、数组读取、数组写入值、数组长度、裸 ARRAYLENGTH、NEW、CAST、INSTANCEOF、LOAD、STORE、JUMP、SWITCH、CONSTANT 与 THROW
     * 表达式改写支持 INVOKE、FIELD、FIELD_ASSIGN 与 CONSTANT 边界切片
     * @return ModifyExpressionValue 注入器
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun createModifyExpressionValueInjector(
        method: MixinMethod,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
        at: At,
        ordinal: Int = -1,
        slice: Slice = Slice(),
    ): AsmInjector = ModifyExpressionValueInjector(method, asmInfo, hierarchy, at, ordinal, slice)

    /**
     * 创建 ModifyVariable 注入器。
     *
     * @param method ASM 方法
     * @param asmInfo ASM 注册信息
     * @param hierarchy 与参数验证、frame 写入共用的本次转换上下文
     * @param injectionPoint 修改位置
     * @param index 要修改的局部变量槽位索引
     * @param names 要匹配的局部变量名集合
     * @param ordinal 未指定槽位索引时，同类型入口参数、读取点或写入点的序号
     * @param slice 切片范围；当前 LOAD 与 STORE 局部变量改写支持 INVOKE、FIELD、FIELD_ASSIGN 与 CONSTANT 边界切片
     * @param argsOnly 是否只匹配目标方法参数槽位
     * @return ModifyVariable 注入器
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun createModifyVariableInjector(
        method: MixinMethod,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
        injectionPoint: InjectionPoint,
        index: Int,
        names: Array<String>,
        ordinal: Int,
        slice: Slice = Slice(),
        argsOnly: Boolean = false,
    ): AsmInjector =
        ModifyVariableInjector(
            method = method,
            asmInfo = asmInfo,
            hierarchy = hierarchy,
            injectionPoint = injectionPoint,
            variableIndex = index,
            variableNames = names,
            ordinal = ordinal,
            slice = slice,
            argsOnly = argsOnly,
        )

    /**
     * 创建 Redirect 注入器。
     *
     * @param method ASM 方法
     * @param asmInfo ASM 注册信息
     * @param hierarchy 与参数验证、frame 写入共用的本次转换上下文
     * @param target 目标调用、构造器、字段、构造类型、类型签名、跳转操作码、常量文本或直接构造异常类型；LOAD、STORE、SWITCH 与 ARRAY_LENGTH 不使用该参数
     * @param injectionPoint Redirect 的定位点类型
     * @param ordinal 匹配调用点序号；负数表示处理全部匹配调用点
     * @param slice 切片范围；当前方法调用、构造器调用、NEW 构造表达式、字段读取、字段写入、数组元素访问、数组长度、裸 ARRAYLENGTH、局部变量读取、局部变量写入、类型转换、类型判断、条件跳转、switch selector、常量加载与抛异常点重定向支持
     * INVOKE、FIELD、FIELD_ASSIGN 与 CONSTANT 边界切片
     * @param args 调用点附加参数；INVOKE 支持唯一 `ldc=<string>` 或 `string=<string>` 直接字符串实参过滤；
     * FIELD_ASSIGN 数组写入支持 `array=set`，字段/数组读取支持 `array=get`，数组长度支持 `array=length`；
     * LOAD / STORE 支持 `index=N`、`var=N` 或 `name=localName` 局部变量过滤，ARRAY_LENGTH 不使用该参数
     * @return Redirect 注入器
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun createRedirectInjector(
        method: MixinMethod,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
        target: String,
        injectionPoint: InjectionPoint = InjectionPoint.INVOKE,
        ordinal: Int = -1,
        slice: Slice = Slice(),
        args: Array<String> = emptyArray(),
    ): AsmInjector = RedirectInjector(method, asmInfo, hierarchy, target, injectionPoint, ordinal, slice, args)

    /**
     * 创建 Overwrite 注入器。
     *
     * @param method ASM 方法
     * @param asmInfo ASM 注册信息
     * @param hierarchy 与参数验证、frame 写入共用的本次转换上下文
     * @param copyMethodNames ASM 方法签名到实际复制目标方法名的映射
     * @return Overwrite 注入器
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun createOverwriteInjector(
        method: MixinMethod,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
        copyMethodNames: Map<String, String> = emptyMap(),
    ): AsmInjector = OverwriteInjector(method, asmInfo, hierarchy, copyMethodNames)

    /**
     * 创建 Copy 注入器。
     *
     * @param method ASM 方法
     * @param asmInfo ASM 注册信息
     * @param hierarchy 与参数验证、frame 写入共用的本次转换上下文
     * @param copyMethodNames ASM 方法签名到实际复制目标方法名的映射
     * @return Copy 注入器
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun createCopyInjector(
        method: MixinMethod,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
        copyMethodNames: Map<String, String> = emptyMap(),
    ): CopyInjector = CopyInjector(method, asmInfo, hierarchy, copyMethodNames)

    /**
     * 创建 ModifyReturnValue 注入器。
     *
     * @param method ASM 方法
     * @param asmInfo ASM 注册信息
     * @param hierarchy 与参数验证、frame 写入共用的本次转换上下文
     * @param ordinal 返回点序号；负数表示处理全部非 void 返回点
     * @param slice 切片范围；当前返回值修改支持 INVOKE、FIELD、FIELD_ASSIGN 与 CONSTANT 边界切片
     * @return ModifyReturnValue 注入器
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun createModifyReturnValueInjector(
        method: MixinMethod,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
        ordinal: Int = -1,
        slice: Slice = Slice(),
    ): AsmInjector = ModifyReturnValueInjector(method, asmInfo, hierarchy, ordinal, slice)

    /**
     * 创建 ModifyConstant 注入器。
     *
     * @param method ASM 方法
     * @param asmInfo ASM 注册信息
     * @param hierarchy 与参数验证、frame 写入共用的本次转换上下文
     * @param constant 常量值过滤；为 `null` 表示仅按类型匹配
     * @param ordinal 匹配常量序号；负数表示处理全部匹配常量
     * @param slice 切片范围；当前常量修改支持 INVOKE、FIELD、FIELD_ASSIGN 与 CONSTANT 边界切片；
     * 显式声明边界时目标不能为空，字段边界还必须包含字段名
     * @return ModifyConstant 注入器
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun createModifyConstantInjector(
        method: MixinMethod,
        asmInfo: AsmInfo,
        hierarchy: ClassHierarchy,
        constant: String? = null,
        ordinal: Int = -1,
        slice: Slice = Slice(),
    ): AsmInjector = ModifyConstantInjector(method, asmInfo, hierarchy, constant, ordinal, slice)
}
