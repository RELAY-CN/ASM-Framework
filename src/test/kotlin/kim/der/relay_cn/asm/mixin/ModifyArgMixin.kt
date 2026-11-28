/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relay_cn.asm.mixin

import kim.der.relay_cn.asm.api.annotation.AsmMixin
import kim.der.relay_cn.asm.api.annotation.ModifyArg

/**
 * ModifyArg ASM: 修改所有方法的参数
 * - testC0(String): 修改参数为 "Modified_原参数"
 * - testC1(String): 修改参数为 "Modified_原参数"
 */
@AsmMixin("Test")
object ModifyArgMixin {
    @ModifyArg(
        method = "testC0(Ljava/lang/String;)Ljava/lang/String;",
        index = 0,
    )
    @JvmStatic
    fun modifyArgC0(string: String): String = "Modified_$string"

    @ModifyArg(
        method = "testC1(Ljava/lang/String;)Ljava/lang/String;",
        index = 0,
    )
    @JvmStatic
    fun modifyArgC1(string: String): String = "Modified_$string"
}
