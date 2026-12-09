/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.transformer

/**
 * 观察 [AsmProcessor] 转换结果的回调，用于定位“Mixin 没有生效”或记录改写过的类。
 *
 * 通过 [AsmProcessor.addListener] 注册后对所有处理器生效，包括 Java Agent 入口。
 * 没有任何 Mixin 匹配的类不回调。回调在转换线程上同步执行，应尽快返回；
 * 回调抛出的异常只输出警告，不改变转换结果，也不会替换原始转换异常。
 *
 * @author Codex
 * @date 2026-12-09
 */
interface AsmTransformListener {
    /**
     * 至少一个匹配的 Mixin 实际改写了目标类。
     *
     * @param className 目标类 internal name
     * @param mixins 本次匹配的 Mixin 类名，按应用顺序
     */
    fun onTransformed(className: String, mixins: List<String>) {}

    /**
     * 有 Mixin 匹配目标类，但都没有产生改写，处理器返回原始字节。
     *
     * @param className 目标类 internal name
     * @param mixins 本次匹配的 Mixin 类名，按应用顺序
     */
    fun onUnchanged(className: String, mixins: List<String>) {}

    /**
     * 转换失败；回调结束后原异常照常抛出。
     *
     * @param className 目标类 internal name
     * @param mixins 本次匹配的 Mixin 类名，按应用顺序
     * @param error 即将抛出的原始异常
     */
    fun onError(className: String, mixins: List<String>, error: Throwable) {}
}
