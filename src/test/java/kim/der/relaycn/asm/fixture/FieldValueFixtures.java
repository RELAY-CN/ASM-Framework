/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.fixture;

import kim.der.relaycn.asm.api.annotation.AsmInject;
import kim.der.relaycn.asm.api.annotation.AsmMixin;
import kim.der.relaycn.asm.api.annotation.CallbackInfo;
import kim.der.relaycn.asm.api.annotation.FieldValue;

/** Java 目标的 private 字段与静态 handler，验证不依赖 Kotlin 属性语法。 */
public final class FieldValueFixtures {
    public static class Target {
        private String state = "initial";
        private final long count = 41L;
        private static final double ratio = 2.5;
        private final String[] tags = {"tag"};
        private final CallbackInfo data = new CallbackInfo("business");

        public String run(int input) {
            state = "updated";
            return Long.toString(count + input);
        }

        public void fail(Throwable failure) throws Throwable {
            state = "failed";
            throw failure;
        }

        public void clear() { state = null; }
        public String otherReceiver() { return " called ".trim(); }
        public static double staticRun() { return ratio; }
        public void overloaded(int ignored) {}
        public static void overloaded(long ignored) {}
    }

    @AsmMixin("kim/der/relaycn/asm/fixture/FieldValueFixtures$Target")
    public static class Handler {
        public static String observed;
        public static long observedCount;

        @AsmInject(method = "run(I)Ljava/lang/String;", require = 1)
        public static void observe(@FieldValue("state") String state, @FieldValue("count") long count) {
            observed = state;
            observedCount = count;
        }
    }
}
