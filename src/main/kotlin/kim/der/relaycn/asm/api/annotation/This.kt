/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 显式读取目标实例，与 handler 自身的 Mixin 实例无关。
 *
 * 用于非内联 [AsmInject]，可放在任意参数位置且不消耗目标方法形参。
 * 静态目标和构造方法不支持此绑定，转换时会明确失败。
 * 普通注入要求当前槽位仍指向入口 receiver；EXCEPTION_EXIT 使用入口保存的引用。
 * 显式声明此绑定后不再根据其他未标注参数的类型推断 receiver。其他支持边界与 [Argument] 相同。
 *
 * @author Codex
 * @date 2026-12-03
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
annotation class This
