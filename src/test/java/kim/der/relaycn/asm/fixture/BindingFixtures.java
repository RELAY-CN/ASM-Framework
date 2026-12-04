/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.fixture;

import kim.der.relaycn.asm.api.annotation.AllArguments;
import kim.der.relaycn.asm.api.annotation.Argument;
import kim.der.relaycn.asm.api.annotation.AsmInject;
import kim.der.relaycn.asm.api.annotation.AsmMixin;
import kim.der.relaycn.asm.api.annotation.CallbackInfo;
import kim.der.relaycn.asm.api.annotation.This;

/** 验证 Java 注解调用方式及全部基础类型装箱。 */
public final class BindingFixtures {
    public static class Target {
        public long all(boolean flag, byte small, char letter, short count, int size, float ratio,
                        long number, double precise, Object nullable, int[] array, String[][] matrix) {
            return number;
        }

        public static void empty() { }

        public static CallbackInfo echo(CallbackInfo callback) {
            return callback;
        }
    }

    @AsmMixin("kim/der/relaycn/asm/fixture/BindingFixtures$Target")
    public static class Mixin {
        public static Object[] arguments;
        public static Object receiver;
        public static CallbackInfo callback;
        public static long selected;

        @AsmInject(method = "all(ZBCSIFJDLjava/lang/Object;[I[[Ljava/lang/String;)J")
        public static void capture(@Argument(index = 6) long number, @This Object target,
                                   @AllArguments Object[] values) {
            selected = number;
            receiver = target;
            arguments = values;
        }

        @AsmInject(method = "empty()V")
        public static void captureEmpty(@AllArguments Object[] values) {
            arguments = values;
        }

        @AsmInject(method = "echo(Lkim/der/relaycn/asm/api/annotation/CallbackInfo;)"
                + "Lkim/der/relaycn/asm/api/annotation/CallbackInfo;")
        public static void captureCallback(@Argument(index = 0) CallbackInfo value) {
            callback = value;
        }
    }
}
