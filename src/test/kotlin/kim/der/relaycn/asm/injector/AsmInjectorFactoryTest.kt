/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector

import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.fixture.ConvenienceFixtures
import kim.der.relaycn.asm.support.TestMixins
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

/** 验证 createInjector 对每个 InjectionPoint 分派到正确的注入器实现。 */
class AsmInjectorFactoryTest {
    @ParameterizedTest
    @EnumSource(InjectionPoint::class)
    fun dispatchesEveryInjectionPointToItsInjector(point: InjectionPoint) {
        val mixin = ConvenienceFixtures.JavaMixin::class.java
        val handler = TestMixins.method(mixin, "observe(Ljava/lang/String;J)V")
        val info = TestMixins.info(mixin, listOf(TARGET))
        val injector = AsmInjectorFactory.createInjector(point, handler, info, TestMixins.hierarchy(javaClass))
        assertEquals(expected(point), injector.javaClass.simpleName, "injection point $point")
    }

    private fun expected(point: InjectionPoint): String = when (point) {
        InjectionPoint.HEAD -> "HeadInjector"
        InjectionPoint.TAIL -> "TailInjector"
        InjectionPoint.RETURN -> "ReturnInjector"
        InjectionPoint.EXCEPTION_EXIT -> "ExceptionExitInjector"
        InjectionPoint.INVOKE, InjectionPoint.INVOKE_ASSIGN -> "InvokeInjector"
        else -> "InstructionPointInjector"
    }

    private companion object {
        const val TARGET = "kim/der/relaycn/asm/fixture/ConvenienceFixtures\$Target"
    }
}
