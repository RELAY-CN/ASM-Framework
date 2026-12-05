/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.fixture;

import kim.der.relaycn.asm.api.annotation.AsmInject;
import kim.der.relaycn.asm.api.annotation.AsmMixin;
import kim.der.relaycn.asm.api.annotation.CallbackInfo;
import kim.der.relaycn.asm.api.annotation.InjectionPoint;
import kim.der.relaycn.asm.api.annotation.Local;
import kim.der.relaycn.asm.api.annotation.Origin;

/** 保留 javac 生成的真实作用域，并验证 Java handler 的注解语法。 */
public final class ConvenienceFixtures {
    public static class Target {
        public String unique(int input) {
            long number = input + 40L;
            return Long.toString(number);
        }

        public String pair(String input) {
            String first = input + "-first";
            String second = input + "-second";
            return first + second;
        }

        public void fail(Throwable failure) throws Throwable {
            throw failure;
        }

        public void overload(int value) { }
        public void overload(long value) { }

        public CallbackInfo callback(CallbackInfo input) { return input; }
    }

    @AsmMixin("kim/der/relaycn/asm/fixture/ConvenienceFixtures$Target")
    public static class JavaMixin {
        public static long captured;
        public static String origin;

        @AsmInject(method = "unique(I)Ljava/lang/String;", target = InjectionPoint.RETURN, require = 1)
        public static void observe(@Origin String signature, @Local long number) {
            origin = signature;
            captured = number;
        }
    }
}
