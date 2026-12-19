/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 注入点枚举。
 *
 * 用于描述代码注入的位置。普通注入支持 [HEAD]、[TAIL]、[RETURN]、[EXCEPTION_EXIT]、[INVOKE]、[INVOKE_ASSIGN]、[FIELD]、
 * [INVOKE_STRING]、[FIELD_ASSIGN]、[LOAD]、[STORE]、[NEW]、[CAST]、[INSTANCEOF]、[JUMP]、[SWITCH]、[CONSTANT]、[THROW] 与 [ARRAY_LENGTH]。
 * [kim.der.relaycn.asm.api.annotation.ModifyExpressionValue] 可通过 [FIELD_ASSIGN] 改写字段待写入值，也可配合数组字段目标改写数组读取、数组写入或数组长度表达式，通过 [LOAD] 改写局部变量读取表达式值，通过 [STORE] 改写局部变量待写入表达式值，通过 [INSTANCEOF] 改写类型判断结果，通过 [JUMP] 改写条件跳转分支结果，通过 [SWITCH] 改写 `tableswitch` / `lookupswitch` selector，
 * 通过 [CONSTANT] 改写常量表达式，通过 [ARRAY_LENGTH] 直接改写任意 `ARRAYLENGTH` 产生的 `Int` 长度结果；
 * 普通 [AsmInject] 可通过 [ARRAY_LENGTH] 观察裸 `ARRAYLENGTH` 指令；[Redirect]、[WrapOperation] 与 [WrapWithCondition]
 * 也可通过 [ARRAY_LENGTH] 直接替换、包裹或条件保留裸 `ARRAYLENGTH`，
 * 也可通过 [THROW] 改写即将抛出的异常。
 * [INVOKE_STRING] 只匹配目标方法调用实参中的直接 `LDC String`，不会追踪局部变量、字符串拼接或方法返回值。
 * [ModifyArg]、[ModifyArgs]、[ModifyReceiver]、[Redirect]、[WrapOperation]、[WrapWithCondition] 与 [ModifyExpressionValue] 的调用路径也可复用
 * `ldc=<string>` 或 `string=<string>` 过滤直接字符串实参候选。
 * 其中大部分指令点注入会在匹配指令前后插入 handler，不会自动传递栈顶操作数或局部变量值；
 * [InjectionPoint.TAIL]、[InjectionPoint.RETURN] 与普通指令点注入的 handler
 * 可通过显式 [Local] 参数只读捕获当前作用域内的局部变量。
 * [CONSTANT] 搭配 [Shift.REPLACE] 时可用 handler 返回值替换原常量加载。
 * 普通 [AsmInject] 的 [STORE] 只表示 `xSTORE` 指令位置；
 * [kim.der.relaycn.asm.api.annotation.ModifyExpressionValue]、[Redirect]、[WrapOperation] 与 [WrapWithCondition] 的 [STORE] 表示 `xSTORE` 消费前的待写入值；
 * [ModifyVariable] 的 [STORE] 表示 `xSTORE` 已写入槽位后，再读取同一槽位、调用 handler 并写回。
 * [EXCEPTION_EXIT] 用于观察经原 catch/finally 后仍然逸出方法的异常，包含调用抛错和 JVM 隐式异常；
 * 可用 [Thrown] 读取异常对象。它与匹配单条 ATHROW 的 [THROW] 具有不同的观察范围。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
enum class InjectionPoint {
    /** 方法开头 */
    HEAD,

    /** 正常返回前；普通注入匹配所有 RETURN，inline 匹配首个 RETURN。没有 RETURN 时为零命中。 */
    TAIL,

    /** 返回前（每个 RETURN 之前） */
    RETURN,

    /** 方法调用前 */
    INVOKE,

    /** 方法调用后 */
    INVOKE_ASSIGN,

    /** 带直接字符串常量实参的方法调用前 */
    INVOKE_STRING,

    /** 字段访问前 */
    FIELD,

    /** 字段赋值前 */
    FIELD_ASSIGN,

    /** 局部变量读取前 */
    LOAD,

    /** 局部变量写入相关指令点 */
    STORE,

    /** NEW 操作前 */
    NEW,

    /** 类型转换后 */
    CAST,

    /** instanceof 判断指令 */
    INSTANCEOF,

    /** 跳转指令 */
    JUMP,

    /** switch 选择值 */
    SWITCH,

    /**
     * 常量表达式。同一次转换中，后续 Mixin 的常量匹配和切片边界会跳过框架生成的
     * Operation 元数据、参数容器下标、回调初值与跳转标志。
     * 替换直接返回的 `null` 时，结果必须兼容目标方法的引用或数组返回类型。
     */
    CONSTANT,

    /** 抛出异常前 */
    THROW,

    /** 数组长度结果 */
    ARRAY_LENGTH,

    /** 未被目标方法自身 catch/finally 处理的异常逸出前，仅用于非内联 AsmInject。 */
    EXCEPTION_EXIT,
}
