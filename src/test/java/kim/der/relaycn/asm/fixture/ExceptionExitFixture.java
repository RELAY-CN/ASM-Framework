/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.fixture;

/** 为异常出口提供 javac 生成的真实 catch/finally 与隐式异常路径。 */
public class ExceptionExitFixture {
    public static int finallyCount;

    public static class State {
        public static final java.util.List<String> events = new java.util.ArrayList<>();
    }

    public static int run(int mode, Throwable failure, long number, double ratio) throws Throwable {
        try {
            if (mode == 1) {
                throw failure;
            }
            if (mode == 2) {
                fail(failure);
            }
            if (mode == 3) {
                return 1 / (mode - 3);
            }
            if (mode == 4) {
                try {
                    throw failure;
                } catch (Throwable caught) {
                    return 42;
                }
            }
            return (int) (number + ratio);
        } finally {
            finallyCount++;
            State.events.add("finally");
            if (mode == 5) {
                throw failure;
            }
        }
    }

    public long instance(long number, Throwable failure) throws Throwable {
        number = -1;
        throw failure;
    }

    public static void empty() { }

    public static void stringCall(int value) {
        sink("literal");
    }

    private static void sink(String value) {
        State.events.add(value);
    }

    private static void fail(Throwable failure) throws Throwable {
        throw failure;
    }
}
