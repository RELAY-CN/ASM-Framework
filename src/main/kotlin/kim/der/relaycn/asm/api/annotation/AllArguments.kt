/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 将目标方法全部形参绑定为新建的 `Array<Any?>`，不包含 this。
 *
 * 用于非内联 [AsmInject]，基础类型自动装箱，无参方法得到空数组。
 * 普通注入读取当前值，EXCEPTION_EXIT 读取方法入口快照；不依赖调试信息。
 * 修改数组元素不会写回目标参数，元素引用指向的对象仍然共享。
 * handler 参数必须声明为 `Array<Any?>`（Java 的 `Object[]`）。
 * 普通注入位置的任一形参槽已失效或复用成不兼容类型时转换失败，不填充默认值。
 * 支持范围与 [Argument] 相同；需要写回调用点实参时使用 [ModifyArgs]。
 *
 * @see Argument
 * @author Codex
 * @date 2026-12-03
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
annotation class AllArguments
