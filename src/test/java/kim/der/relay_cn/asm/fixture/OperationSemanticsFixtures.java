package kim.der.relay_cn.asm.fixture;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.function.LongUnaryOperator;

/** 使用 javac 的真实调用指令，覆盖 special 分派、lambda 和公开方法元数据。 */
public final class OperationSemanticsFixtures {
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.METHOD, ElementType.PARAMETER})
    public @interface Marker { String value(); }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE_USE)
    public @interface TypeMarker {}

    public static class Base {
        public String value() { return "base"; }
    }

    public interface DefaultValue {
        default String value() { return "default"; }
    }

    public static class Subject extends Base implements DefaultValue {
        @Override public String value() { return "child"; }
        public String callSuper() { return super.value(); }
        public String callDefault() { return DefaultValue.super.value(); }
        public LongUnaryOperator lambda(long offset) { return value -> privateAdd(value, offset); }
        private long privateAdd(long value, long offset) { return value + offset; }

        @Marker("method")
        public @TypeMarker String annotated(@Marker("parameter") @TypeMarker String value) {
            return value;
        }

        public static long wide(long value, double factor) { return value + (long) factor; }
        public long callWide(long value, double factor) { return wide(value, factor); }
        public static String join(String... values) { return String.join(",", values); }
        public String callVarargs(String[] values) { return join(values); }
        public static void fail() { throw new IllegalStateException("original"); }
        public String catchOriginal() {
            try { fail(); return "unreachable"; }
            catch (IllegalStateException expected) { return expected.getMessage(); }
        }
    }
}
