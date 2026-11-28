package kim.der.relay_cn.asm.fixture;

import kim.der.relay_cn.asm.AsmRegistry;
import kim.der.relay_cn.asm.api.annotation.AsmMixin;
import kim.der.relay_cn.asm.api.annotation.Overwrite;

/** 子 JVM 的应用类路径只有测试类目录；框架及其运行时全部由 agent JAR 提供。 */
public final class StandaloneAgentMain {
    public static void main(String[] args) throws Exception {
        AsmRegistry.INSTANCE.register(Mixin.class);
        Class<?> target = Class.forName("kim.der.relay_cn.asm.fixture.StandaloneAgentMain$Target");
        Object value = target.getMethod("value").invoke(null);
        if (!"transformed".equals(value)) throw new AssertionError(value);
        System.out.println("AGENT_TRANSFORM_OK");
    }

    public static class Target {
        public static String value() { return "original"; }
    }

    @AsmMixin("kim/der/relay_cn/asm/fixture/StandaloneAgentMain$Target")
    public static class Mixin {
        @Overwrite(method = "value()Ljava/lang/String;")
        public static String value() { return "transformed"; }
    }
}
