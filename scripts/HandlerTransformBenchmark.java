/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import kim.der.relaycn.asm.AsmRegistry;
import kim.der.relaycn.asm.api.annotation.AsmInject;
import kim.der.relaycn.asm.api.annotation.AsmMixin;
import kim.der.relaycn.asm.api.annotation.InjectionPoint;
import kim.der.relaycn.asm.transformer.AsmProcessor;
import kim.der.relaycn.asm.utils.transformer.ClassFileSource;
import java.util.Objects;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;

/**
 * 对比不同 agent JAR 的真实 RETURN 转换耗时与线程分配量，不作为有时间阈值的单元测试。
 * 先用 javac -cp agent.jar -d build/benchmark scripts/HandlerTransformBenchmark.java 编译，
 * 再把 agent.jar 与 build/benchmark 加入 classpath 执行本类；classfile 注册需要可读取的编译产物。
 * 输入、预热和测量次数固定，五批中位数降低单次 GC 干扰；结果只代表本机合成输入。
 */
public final class HandlerTransformBenchmark {
    private static final String TARGET = "benchmark/ReturnTarget";
    private static volatile int sink;
    private static final ClassFileSource SOURCE = ClassFileSource.fromLoader(HandlerTransformBenchmark.class.getClassLoader());

    @AsmMixin(TARGET)
    public static class StaticHandler {
        @AsmInject(method = "run(I)I", target = InjectionPoint.RETURN)
        public static void observe() { }
    }

    @AsmMixin(TARGET)
    public static class InstanceHandler {
        @AsmInject(method = "run(I)I", target = InjectionPoint.RETURN)
        public void observe() { }
    }

    public static void main(String[] arguments) {
        ThreadMXBean memory = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!memory.isThreadAllocatedMemorySupported()) throw new IllegalStateException("Allocation counter unavailable");
        memory.setThreadAllocatedMemoryEnabled(true);
        System.out.println("java=" + System.getProperty("java.version"));
        System.out.println("handler,returns,iterations,median_us_per_transform,median_bytes_per_transform");
        for (String handler : new String[] {"StaticHandler", "InstanceHandler"}) {
            for (int returns : new int[] {1, 64, 512}) {
                AsmRegistry.clear();
                AsmRegistry.register(Objects.requireNonNull(SOURCE.read("HandlerTransformBenchmark$" + handler)), SOURCE);
                AsmProcessor processor = new AsmProcessor();
                byte[] input = target(returns);
                int iterations = Math.max(100, 2000 / returns);
                long warmupUntil = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(1);
                for (int i = 0; i < Math.max(200, iterations) || System.nanoTime() < warmupUntil; i++) transform(processor, input);
                long[] times = new long[5];
                long[] allocations = new long[5];
                for (int sample = 0; sample < times.length; sample++) {
                    long allocated = memory.getThreadAllocatedBytes(Thread.currentThread().getId());
                    long started = System.nanoTime();
                    for (int i = 0; i < iterations; i++) transform(processor, input);
                    times[sample] = (System.nanoTime() - started) / iterations;
                    allocations[sample] = (memory.getThreadAllocatedBytes(Thread.currentThread().getId()) - allocated) / iterations;
                }
                Arrays.sort(times);
                Arrays.sort(allocations);
                System.out.printf(java.util.Locale.ROOT, "%s,%d,%d,%.3f,%d%n", handler, returns,
                    iterations, times[2] / 1000.0, allocations[2]);
            }
        }
    }

    private static void transform(AsmProcessor processor, byte[] input) {
        sink = processor.transform(TARGET, input, SOURCE).length;
    }

    private static byte[] target(int returns) {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, TARGET, null, "java/lang/Object", null);
        var method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "(I)I", null, null);
        method.visitCode();
        Label[] exits = new Label[returns];
        Arrays.setAll(exits, index -> new Label());
        method.visitVarInsn(Opcodes.ILOAD, 0);
        method.visitTableSwitchInsn(0, returns - 1, exits[0], exits);
        for (int i = 0; i < returns; i++) {
            method.visitLabel(exits[i]);
            method.visitLdcInsn(i);
            method.visitInsn(Opcodes.IRETURN);
        }
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }
}
