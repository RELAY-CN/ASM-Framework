/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 按零起始的形参序号读取目标方法参数，不依赖 LocalVariableTable。
 *
 * 用于非内联 [AsmInject]，不消耗未标注参数的顺序位置；允许重复读取和任意排列。
 * `long` / `double` 各算一个参数。普通注入读取当前值，EXCEPTION_EXIT 读取方法入口快照。
 * 基础类型必须精确匹配，引用类型允许安全的向上转型。
 * INVOKE 的 BEFORE/AFTER 和 INVOKE_ASSIGN 仍选择外围目标方法形参，不选择调用点实参。
 * 普通注入位置的形参槽已复用成不兼容类型时转换失败；同类型重新赋值后读取新值。
 * 不支持 inline、INVOKE REPLACE 或具有独立参数协议的 Modify/Redirect/Wrap handler。
 *
 * @param index 目标方法形参序号，不包含 this，必须大于等于 0 且小于参数个数
 * @see AllArguments
 * @author Codex
 * @date 2026-12-03
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
annotation class Argument(
    /** 目标方法中从 0 开始的形参序号，不是 JVM 局部变量槽位。 */
    val index: Int,
)
