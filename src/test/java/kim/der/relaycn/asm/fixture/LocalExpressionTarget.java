/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.fixture;

/** javac 为两个分支中生命周期互斥的局部变量分配同一槽位。 */
public final class LocalExpressionTarget {
    public static int size(boolean builder) {
        if (builder) {
            StringBuilder buffer = new StringBuilder("left");
            return buffer.length();
        }
        String text = "right";
        return text.length();
    }

    public static String choose(boolean builder) {
        if (builder) {
            StringBuilder buffer = new StringBuilder("left");
            return buffer.toString();
        }
        String text = "right";
        return text;
    }

    public static String assign(String previous, boolean replace) {
        if (replace) {
            previous = "updated";
        }
        return previous;
    }

    public static String append(int number) {
        String text = Integer.toString(number);
        return new StringBuilder("n=").append(text).toString();
    }

    public static String[] array(long id, double price, String[] values) {
        String[] copy = values.clone();
        copy[0] = id + ":" + price;
        return copy;
    }

    public static String firstStore() {
        String text = "first";
        return text;
    }

    public static String merge(boolean left) {
        String text = left ? "a" : Integer.toString(2);
        return text + text;
    }

    public static String numbers(int i, long j, float f, double d, String label) {
        i *= 2;
        j *= 2;
        f *= 2;
        d *= 2;
        label = label.trim();
        return label + "/" + i + "/" + j + "/" + f + "/" + d;
    }

    public static String nullable(String seed) {
        seed = null;
        return seed;
    }

    public static String localNull() {
        String result = null;
        return result;
    }

    public static String mergedNull(boolean empty) {
        String result;
        if (empty) {
            result = null;
        } else {
            result = "value";
        }
        return result;
    }

    public static int nullReceiver() {
        String text = null;
        return text.substring(1).length();
    }

    public static String nullArgument() {
        String text = null;
        return new StringBuilder("arg=").append(text).toString();
    }

    public static String multipleUses() {
        String text = null;
        return String.valueOf((Object) text) + "/" + text.trim();
    }

    public static String nullFields(LocalExpressionTarget instance) {
        LocalExpressionTarget holder = null;
        String label = null;
        holder.label = label;
        shared = label;
        return holder.label + "/" + shared + "/" + (holder == instance);
    }

    private String label;
    private static String shared;

    public static String branch(boolean early) {
        String result = "one";
        if (early) {
            return result;
        }
        result = "two";
        return result;
    }

    public static String overwritten(java.util.List<Object> observed, int number) {
        Object result = Integer.valueOf(number);
        result = "done";
        return result.toString();
    }

    public static String repeat(String oldValue, String newValue) {
        oldValue = newValue;
        return oldValue + oldValue;
    }

    private final long[] scores = {3L, 5L};

    public long read(int index) {
        return scores[index];
    }

    public void write(int index, long value) {
        scores[index] = value;
    }

    public int length(int extra) {
        return scores.length + extra;
    }
}
