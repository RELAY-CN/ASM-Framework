/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.fixture;

import kim.der.relaycn.asm.api.annotation.*;

/** 同名 INSTANCE 业务字段不能改变普通 Java handler 的接收者生成方式。 */
public final class SingletonHandlerFixtures {
    public static final String TARGET = "kim/der/relaycn/asm/fixture/SingletonHandlerTarget";

    public static class Events {
        public static int calls;
        public static int initialized;
    }

    @AsmMixin(TARGET)
    public static class InstanceField {
        public String INSTANCE = "business";
        @AsmInject(method = "head()V")
        public void head() { Events.calls++; }
        @ModifyReturnValue(method = "modified()I")
        public int modify(int value) { return value + 1; }
        @WrapMethod(method = "wrapped()I")
        public int wrap(Operation<Integer> original) { return original.call() + 2; }
        @AsmInject(method = "invoke()V", target = InjectionPoint.INVOKE, at = @At(target = TARGET + ".sink()V"))
        public void invoke() { Events.calls++; }
    }

    @AsmMixin(TARGET)
    public static class WrongStaticField {
        public static String INSTANCE = "business";
        @AsmInject(method = "head()V")
        public void head() { Events.calls++; }
        @ModifyReturnValue(method = "modified()I")
        public int modify(int value) { return value + 1; }
        @WrapMethod(method = "wrapped()I")
        public int wrap(Operation<Integer> original) { return original.call() + 2; }
        @AsmInject(method = "invoke()V", target = InjectionPoint.INVOKE, at = @At(target = TARGET + ".sink()V"))
        public void invoke() { Events.calls++; }
    }

    @AsmMixin(TARGET)
    public static class PrivateSingleton {
        private static final PrivateSingleton INSTANCE = new PrivateSingleton();
        @AsmInject(method = "head()V")
        public void head() { Events.calls++; }
        @ModifyReturnValue(method = "modified()I")
        public int modify(int value) { return value + 1; }
        @WrapMethod(method = "wrapped()I")
        public int wrap(Operation<Integer> original) { return original.call() + 2; }
        @AsmInject(method = "invoke()V", target = InjectionPoint.INVOKE, at = @At(target = TARGET + ".sink()V"))
        public void invoke() { Events.calls++; }
    }

    /** 手写 Java 单例仍按公开、自身类型的静态字段契约工作，无需 Kotlin Metadata。 */
    @AsmMixin(TARGET)
    public static class PublicSingleton {
        public static final PublicSingleton INSTANCE = new PublicSingleton();
        private PublicSingleton() { Events.initialized++; }
        @AsmInject(method = "head()V")
        public void head() { Events.calls++; }
        @ModifyReturnValue(method = "modified()I")
        public int modify(int value) { return value + 1; }
        @WrapMethod(method = "wrapped()I")
        public int wrap(Operation<Integer> original) { return original.call() + 2; }
        @AsmInject(method = "invoke()V", target = InjectionPoint.INVOKE, at = @At(target = TARGET + ".sink()V"))
        public void invoke() { Events.calls++; }
    }

    /** 静态 handler 的转换不应读取任何同名字段并提前运行类初始化。 */
    @AsmMixin(TARGET)
    public static class StaticHandler {
        public static String INSTANCE = initialize();
        private static String initialize() { Events.initialized++; return "business"; }
        @AsmInject(method = "head()V")
        public static void head() { Events.calls++; }
    }
}
