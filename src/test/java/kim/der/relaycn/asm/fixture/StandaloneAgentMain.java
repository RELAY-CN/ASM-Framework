package kim.der.relaycn.asm.fixture;

import kim.der.relaycn.asm.AsmRegistry;
import kim.der.relaycn.asm.AsmScanner;
import kim.der.relaycn.asm.MixinRegistry;
import kim.der.relaycn.asm.agent.AsmCore;
import kim.der.relaycn.asm.api.annotation.AsmMixin;
import kim.der.relaycn.asm.api.annotation.Overwrite;
import kim.der.relaycn.asm.transformer.AsmProcessor;
import kim.der.relaycn.asm.utils.transformer.ClassFileSource;
import java.util.Objects;

/** 子 JVM 的应用类路径只有测试类目录；框架及其运行时全部由 agent JAR 提供。 */
public final class StandaloneAgentMain {
    public static void main(String[] args) throws Exception {
        ClassFileSource source = ClassFileSource.fromLoader(StandaloneAgentMain.class.getClassLoader());
        AsmRegistry.register(Objects.requireNonNull(source.read(
            "kim/der/relaycn/asm/fixture/StandaloneAgentMain$Mixin")), source);
        Class<?> target = Class.forName("kim.der.relaycn.asm.fixture.StandaloneAgentMain$Target");
        Object value = target.getMethod("value").invoke(null);
        if (!"transformed".equals(value)) throw new AssertionError(value);
        if (!new AsmProcessor().shouldTransform(target.getName().replace('.', '/'))) throw new AssertionError();

        ClassLoader loader = StandaloneAgentMain.class.getClassLoader();
        String isolatedTarget = "kim/der/relaycn/asm/fixture/StandaloneAgentMain$IsolatedTarget";
        MixinRegistry registry = new MixinRegistry();
        registry.registerWithPathMatcher(Mixin.class, isolatedTarget::equals);
        if (!new AsmProcessor(registry).shouldTransform(isolatedTarget)) throw new AssertionError();
        if (!AsmScanner.scanClassLoaderWithResult(loader, "missing.mixins", registry).getFailures().isEmpty()) {
            throw new AssertionError("Unexpected scan failure");
        }
        AsmCore.bindRegistry(loader, registry);
        try {
            Object isolatedValue = Class.forName(isolatedTarget.replace('/', '.')).getMethod("value").invoke(null);
            if (!"transformed".equals(isolatedValue)) throw new AssertionError(isolatedValue);
        } finally {
            AsmCore.unbindRegistry(loader);
            registry.clear();
        }
        System.out.println("AGENT_TRANSFORM_OK");
    }

    public static class Target {
        public static String value() { return "original"; }
    }

    public static class IsolatedTarget {
        public static String value() { return "original"; }
    }

    @AsmMixin("kim/der/relaycn/asm/fixture/StandaloneAgentMain$Target")
    public static class Mixin {
        @Overwrite(method = "value()Ljava/lang/String;")
        public static String value() { return "transformed"; }
    }
}
