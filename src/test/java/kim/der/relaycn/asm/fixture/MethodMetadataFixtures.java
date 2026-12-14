/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.fixture;

import kim.der.relaycn.asm.api.annotation.*;
import java.lang.annotation.*;

/** 直接由 javac 生成两种可见性的 Code 属性，覆盖局部变量和异常参数。 */
public final class MethodMetadataFixtures {
    public static final String OWNER = "kim/der/relaycn/asm/fixture/MethodMetadataFixtures$Destination";

    @Target(ElementType.TYPE_USE)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Visible { String value(); }

    @Target(ElementType.TYPE_USE)
    @Retention(RetentionPolicy.CLASS)
    public @interface Hidden { String value(); }

    public static class Destination {
        public int run(int input, long extra) { return -1; }
        public void finish(boolean early) {
            if (early) return;
            System.nanoTime();
        }
        public long number() { return 42L; }
        public String text(String input) { return input; }
        public int choose(boolean early) { if (early) return 17; return 23; }
    }

    @AsmMixin(OWNER)
    public static class Methods {
        @Copy(method = "more(IJ)I")
        public static int more(int input) { return input; }

        @Copy(method = "copy(I)I")
        public static int smaller(int input, long unused) {
            @Visible("local") @Hidden("local") Integer local = input;
            try {
                return 12 / local;
            } catch (@Visible("catch") @Hidden("catch") ArithmeticException ignored) {
                return -2;
            }
        }

        @Overwrite(method = "run(IJ)I")
        public static int larger(int input) {
            @Visible("local") @Hidden("local") Integer local = input;
            try {
                return 12 / local;
            } catch (@Visible("catch") @Hidden("catch") ArithmeticException ignored) {
                return -3;
            }
        }
    }

    @AsmMixin(OWNER)
    public static class Inline {
        @AsmInject(method = "finish(Z)V", target = InjectionPoint.RETURN, inline = true)
        public static void after() {
            try {
                Integer.parseInt("bad");
            } catch (@Visible("catch") @Hidden("catch") NumberFormatException ignored) {
                MethodMetadataFixtures.record();
            }
        }
    }

    @AsmMixin(OWNER)
    public static class WideReturn {
        @AsmInject(method = "number()J", target = InjectionPoint.RETURN, inline = true)
        public static void after() {
            try {
                Integer.parseInt("bad");
            } catch (NumberFormatException ignored) {
                MethodMetadataFixtures.record();
            }
        }

        @AsmInject(method = "text(Ljava/lang/String;)Ljava/lang/String;", target = InjectionPoint.TAIL, inline = true)
        public static void tail(String input) {
            try {
                Integer.parseInt(input);
            } catch (NumberFormatException ignored) {
                MethodMetadataFixtures.record();
            }
        }

        @AsmInject(method = "choose(Z)I", target = InjectionPoint.RETURN, inline = true)
        public static void choose(boolean early) {
            try {
                Integer.parseInt(early ? "1" : "bad");
            } catch (NumberFormatException ignored) {
                MethodMetadataFixtures.record();
            }
        }
    }

    public static int caught;
    public static void record() { caught++; }
}
