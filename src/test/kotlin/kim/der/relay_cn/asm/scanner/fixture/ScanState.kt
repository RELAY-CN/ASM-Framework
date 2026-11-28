/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relay_cn.asm.scanner.fixture

/**
 * 扫描测试状态
 * 用于验证扫描阶段不会触发 Mixin 类初始化
 */
object ScanState {
    @JvmField
    var initializedCount: Int = 0

    fun reset() {
        initializedCount = 0
    }
}
