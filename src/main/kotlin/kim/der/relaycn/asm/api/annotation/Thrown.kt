/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 在 [InjectionPoint.EXCEPTION_EXIT] 读取即将逸出目标方法的同一个 Throwable。
 *
 * handler 参数必须能接收任意 Throwable；不支持用异常子类缩小捕获范围。
 * 回调正常结束后原异常继续传播，回调自身抛出的异常也不会被静默吞掉。
 * 其他注入点、inline 或同一参数上混用其他绑定时，转换失败。
 *
 * @see AsmInject
 * @author Codex
 * @date 2026-12-03
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
annotation class Thrown
