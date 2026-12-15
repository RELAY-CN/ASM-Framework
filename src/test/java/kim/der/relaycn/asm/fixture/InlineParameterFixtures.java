/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.fixture;

import kim.der.relaycn.asm.api.annotation.AsmInject;
import kim.der.relaycn.asm.api.annotation.AsmMixin;
import kim.der.relaycn.asm.api.annotation.InjectionPoint;

/** 让 javac 生成真实参数写回指令，包含只用 IINC 读写的参数。 */
public final class InlineParameterFixtures {
    public static final String OWNER = "kim/der/relaycn/asm/fixture/InlineParameterFixtures$Target";

    public static class Target {
        public long pick(int value) { return value; }
        public long pick(long value) { return value; }
        public static int increment(int value) { return value; }
        public static boolean increment(boolean value) { return value; }
        public static String text(String value) { return value; }
        public static Object text(Object value) { return value; }
        public static String[] array(String[] values, long extra) { return values; }
    }

    @AsmMixin(value = OWNER, priority = 100)
    public static class Increment {
        @AsmInject(inline = true)
        public void increment(int value) { value++; }
    }

    @AsmMixin(OWNER)
    public static class IncrementAtReturn {
        @AsmInject(method = "leave(IZ)V", target = InjectionPoint.RETURN, inline = true)
        public static void after(int input) { input++; }
    }

    @AsmMixin(OWNER)
    public static class Write {
        @AsmInject(inline = true)
        public static void text(Object value) { value = new Object(); }
    }

    @AsmMixin(OWNER)
    public static class UnsafeWrite {
        @AsmInject(method = "text(Ljava/lang/String;)Ljava/lang/String;", inline = true)
        public static void replace(Object value) {
            if (value != null) value = new Object();
        }
    }
}
