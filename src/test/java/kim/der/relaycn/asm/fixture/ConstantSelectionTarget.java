/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.fixture;

/** 让 javac 生成同名重载和不同类型的同文常量，避免测试直接构造注入器的候选。 */
public final class ConstantSelectionTarget {
    public static String enabled() { return "true"; }
    public static boolean enabled(int unused) { return true; }
    public static String enabled(String unused) { return String.class.getSimpleName(); }
    public static String disabled() { return "false"; }
    public static boolean disabled(int unused) { return false; }

    public static String mixed() {
        return new StringBuilder().append(true).append('/').append("true").toString();
    }

    public static String retry() { return Integer.toString(7); }

    public static String retry(boolean again) {
        StringBuilder out = new StringBuilder();
        out.append(7).append('/').append(7L);
        if (again) out.append('/').append(7);
        return out.toString();
    }

    public static String window() {
        return new StringBuilder().append(7).append("begin").append(7).append("end").append(7).toString();
    }

    public static String window(String prefix) {
        return new StringBuilder(prefix).append("begin").append(7).append(7).append("end").toString();
    }

    public static String label(int id) { return "label"; }
    public static String label(String id) { return "label"; }
    public static String missing() { return null; }
    public static String missing(String id) { return null; }
    public static String[] missingArray() { return null; }
    public static String formatNull(boolean direct) {
        if (direct) return null;
        return String.valueOf((Object) null);
    }
    public static Object payload() { return null; }
    public static String absent() { return null; }
    public static Integer absent(int unused) { return null; }
    public static String boundary() {
        return new StringBuilder("wrap").append(7).append(String.class.getSimpleName()).append(7).toString();
    }
    public static String castMarker(Object value) {
        return new StringBuilder((String) value).append("<checkcast>").append(String.class.getSimpleName()).toString();
    }
    public static String token = "field";
    public static String fieldMarker() {
        return new StringBuilder(token).append("token").append(true).toString();
    }
    public static String marked(String prefix) {
        return new StringBuilder(prefix).append("x").append(0).append(1).toString();
    }
    public static int branch(boolean left) { return left ? 1 : 0; }
    public static String shortValues() {
        return new StringBuilder().append((Object) null).append("|")
            .append(-1).append(0).append(1).append(2).append(3).append(4).append(5).append("|")
            .append(0L).append(1L).append("|")
            .append(0F).append(1F).append(2F).append("|")
            .append(0D).append(1D).toString();
    }
    public static Class<?> kind() { return String.class; }
    public static Class<?> kind(int id) { return Integer.class; }
    public static String describe() {
        return new StringBuilder(String.class.getSimpleName()).append(':').append("java.lang.String").toString();
    }

    public static long limit(long offset, double factor, String id) { return 5000000000L; }
    public static double limit(double offset) { return 2.5; }
    public static int one() { return 1; }

    public static String format(String prefix, long count) {
        return new StringBuilder(prefix).append("skip").append(count).append("item").toString();
    }

    public static String format(int prefix, long count) {
        return new StringBuilder().append(prefix).append("skip").append(count).append("item").toString();
    }
}
