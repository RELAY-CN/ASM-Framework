/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
import com.sun.management.ThreadMXBean;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.jar.*;
import kim.der.relaycn.asm.*;
import kim.der.relaycn.asm.api.annotation.*;
import kim.der.relaycn.asm.transformer.AsmProcessor;
import kim.der.relaycn.asm.utils.transformer.ClassFileSource;
import org.objectweb.asm.*;

/**
 * 固定合成输入的端到端基准；比较两个 agent JAR 时使用相同 JDK、堆大小和已编译的本类。
 * javac --release 11 -cp agent.jar -d build/performance scripts/FrameworkPerformanceBenchmark.java
 * java -Xms512m -Xmx512m -cp "build/performance;agent.jar" FrameworkPerformanceBenchmark all build/performance-data
 * 可分别选择 registry、scan、query、transform、parallel、retained。CSV 保留五批原始样本，单位为每操作纳秒和分配字节。
 * 基准不设性能通过阈值；每个场景先断言可观察结果。扫描包含本地 IO，不能代表冷磁盘或所有业务负载。
 */
public final class FrameworkPerformanceBenchmark {
    private static final String TARGET = "benchmark/LocalTarget";
    private static final ThreadMXBean MEMORY = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final ClassFileSource SOURCE = ClassFileSource.fromLoader(FrameworkPerformanceBenchmark.class.getClassLoader());
    private static volatile Object sink;
    private static volatile int captured;

    @AsmMixin(TARGET)
    public static class LocalHandler {
        @AsmInject(method = "run(I)I", target = InjectionPoint.RETURN)
        public static void observe(@Local(name = "captured") int value) { captured = value; }
    }

    @FunctionalInterface
    private interface Work { void run() throws Exception; }

    public static void main(String[] args) throws Exception {
        if (!MEMORY.isThreadAllocatedMemorySupported()) throw new IllegalStateException("Allocation counter unavailable");
        MEMORY.setThreadAllocatedMemoryEnabled(true);
        if (args.length == 0 || !List.of("all", "registry", "scan", "query", "transform", "parallel", "retained").contains(args[0])) {
            throw new IllegalArgumentException("Expected mode: all|registry|scan|query|transform|parallel|retained");
        }
        String mode = args[0];
        if ((mode.equals("all") || mode.equals("scan")) && args.length != 2) {
            throw new IllegalArgumentException("all/scan requires an output directory");
        }
        System.out.println("# java=" + System.getProperty("java.version") + ",cp=" + System.getProperty("java.class.path"));
        System.out.println("case,sample,operations,ns_per_operation,bytes_per_operation");
        if (mode.equals("all") || mode.equals("registry")) registration();
        if (mode.equals("all") || mode.equals("scan")) scan(Path.of(args[1]));
        if (mode.equals("all") || mode.equals("query")) queries();
        if (mode.equals("all") || mode.equals("transform")) transforms();
        if (mode.equals("all") || mode.equals("parallel")) parallel();
        if (mode.equals("retained")) retained();
    }

    private static void measure(String name, int iterations, Work work) throws Exception {
        long warmupUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        for (int i = 0; i < Math.max(2, iterations / 2) || System.nanoTime() < warmupUntil; i++) work.run();
        for (int sample = 0; sample < 5; sample++) {
            long allocated = MEMORY.getThreadAllocatedBytes(Thread.currentThread().getId());
            long started = System.nanoTime();
            for (int i = 0; i < iterations; i++) work.run();
            long elapsed = System.nanoTime() - started;
            long bytes = MEMORY.getThreadAllocatedBytes(Thread.currentThread().getId()) - allocated;
            System.out.printf(Locale.ROOT, "%s,%d,%d,%.3f,%.3f%n", name, sample, iterations,
                (double) elapsed / iterations, (double) bytes / iterations);
        }
    }

    private static void registration() throws Exception {
        byte[] annotation = Objects.requireNonNull(SOURCE.read("kim/der/relaycn/asm/api/annotation/AsmMixin"));
        ClassFileSource memorySource = name -> name.equals("kim/der/relaycn/asm/api/annotation/AsmMixin") ? annotation : SOURCE.read(name);
        for (int count : new int[] {100, 2000, 10000}) {
            byte[][] inputs = new byte[count][];
            for (int i = 0; i < count; i++) inputs[i] = mixin(i, true);
            measure("register_" + count + "_mixins_4_targets", 1, () -> {
                MixinRegistry registry = new MixinRegistry();
                for (byte[] bytes : inputs) registry.register(bytes, memorySource);
                if (registry.getForTarget("target/" + (count - 1) + "/3").size() != 1) throw new AssertionError();
                sink = registry;
            });
        }
    }

    private static void scan(Path directory) throws Exception {
        Files.createDirectories(directory);
        Path jarPath = directory.resolve("candidates.jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(jarPath))) {
            for (int i = 0; i < 2000; i++) {
                jar.putNextEntry(new JarEntry("candidates/Mixin" + i + ".class"));
                jar.write(mixin(i, i % 10 == 0));
                jar.closeEntry();
            }
        }
        measure("scan_jar_2000_candidates_200_mixins", 2, () -> {
            AsmScanResult result = AsmScanner.scanJarWithResult(jarPath.toFile(), "candidates", new MixinRegistry());
            if (!result.getFailures().isEmpty() || result.getRegisteredClasses().size() != 200 ||
                result.getSkippedClasses().size() != 1800) throw new AssertionError(result);
            sink = result;
        });
    }

    private static void queries() throws Exception {
        MixinRegistry registry = new MixinRegistry();
        registry.register(LocalHandler.class);
        if (registry.getForTarget(TARGET).size() != 1 || !registry.getForTarget("benchmark/Unmatched").isEmpty()) {
            throw new AssertionError("Invalid query result");
        }
        measure("query_cache_hit", 100000, () -> sink = registry.getForTarget(TARGET));
        measure("query_unmatched", 100000, () -> sink = registry.getForTarget("benchmark/Unmatched"));
    }

    private static void transforms() throws Exception {
        for (int returns : new int[] {1, 64, 1024}) {
            byte[] input = target(returns);
            MixinRegistry registry = new MixinRegistry();
            registry.register(LocalHandler.class);
            AsmProcessor processor = new AsmProcessor(registry);
            byte[] verified = processor.transform(TARGET, input, SOURCE);
            verify(verified, returns);
            System.out.println("# output_sha256_" + returns + "=" +
                Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(verified)));
            measure("transform_local_" + returns + "_returns", Math.max(12, 2000 / returns),
                () -> sink = processor.transform(TARGET, input, SOURCE));
        }
        byte[] input = target(1);
        measure("register_and_first_transform", 300, () -> {
            MixinRegistry registry = new MixinRegistry();
            registry.register(LocalHandler.class);
            sink = new AsmProcessor(registry).transform(TARGET, input, SOURCE);
        });
    }

    private static void parallel() throws Exception {
        MixinRegistry registry = new MixinRegistry();
        registry.register(LocalHandler.class);
        AsmProcessor processor = new AsmProcessor(registry);
        byte[] input = target(64);
        byte[] expected = processor.transform(TARGET, input, SOURCE);
        verify(expected, 64);
        int workers = 4;
        int iterations = 100;
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        try {
            // 在计时外逐次比对并发转换，计时内仅保留末次结果，避免校验成本掩盖转换性能。
            List<Future<?>> checks = new ArrayList<>();
            for (int worker = 0; worker < workers; worker++) {
                checks.add(executor.submit(() -> {
                    for (int i = 0; i < iterations; i++) {
                        if (!Arrays.equals(expected, processor.transform(TARGET, input, SOURCE))) {
                            throw new AssertionError("Concurrent output changed");
                        }
                    }
                }));
            }
            for (Future<?> check : checks) check.get(60, TimeUnit.SECONDS);
            for (int sample = -5; sample < 5; sample++) {
                CyclicBarrier start = new CyclicBarrier(workers + 1);
                List<Future<Long>> results = new ArrayList<>();
                for (int worker = 0; worker < workers; worker++) {
                    results.add(executor.submit(() -> {
                        start.await(10, TimeUnit.SECONDS);
                        long allocated = MEMORY.getThreadAllocatedBytes(Thread.currentThread().getId());
                        byte[] output = null;
                        for (int i = 0; i < iterations; i++) output = processor.transform(TARGET, input, SOURCE);
                        long bytes = MEMORY.getThreadAllocatedBytes(Thread.currentThread().getId()) - allocated;
                        if (!Arrays.equals(expected, output)) throw new AssertionError("Concurrent output changed");
                        return bytes;
                    }));
                }
                long started = System.nanoTime();
                start.await(10, TimeUnit.SECONDS);
                long allocated = 0;
                for (Future<Long> result : results) allocated += result.get(60, TimeUnit.SECONDS);
                long elapsed = System.nanoTime() - started;
                if (sample >= 0) System.out.printf(Locale.ROOT, "parallel_4_local_64,%d,%d,%.3f,%.3f%n", sample,
                    workers * iterations, (double) elapsed / (workers * iterations), (double) allocated / (workers * iterations));
            }
        } finally {
            executor.shutdownNow();
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) throw new AssertionError("Workers still running");
        }
    }

    private static void retained() throws Exception {
        byte[] annotation = Objects.requireNonNull(SOURCE.read("kim/der/relaycn/asm/api/annotation/AsmMixin"));
        ClassFileSource source = name -> name.equals("kim/der/relaycn/asm/api/annotation/AsmMixin") ? annotation : SOURCE.read(name);
        byte[][] inputs = new byte[2000][];
        for (int i = 0; i < inputs.length; i++) inputs[i] = mixin(i, true);
        Runtime runtime = Runtime.getRuntime();
        for (int sample = -1; sample < 5; sample++) {
            sink = null;
            System.gc();
            long before = runtime.totalMemory() - runtime.freeMemory();
            MixinRegistry registry = new MixinRegistry();
            for (byte[] bytes : inputs) registry.register(bytes, source);
            sink = registry;
            System.gc();
            long retained = runtime.totalMemory() - runtime.freeMemory() - before;
            if (sample >= 0) System.out.printf(Locale.ROOT, "retained_2000_mixins,%d,1,0,%d%n", sample, retained);
        }
    }

    private static byte[] mixin(int index, boolean annotated) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "candidates/Mixin" + index, null, "java/lang/Object", null);
        if (annotated) {
            AnnotationVisitor annotation = writer.visitAnnotation(Type.getDescriptor(AsmMixin.class), true);
            AnnotationVisitor targets = annotation.visitArray("targets");
            for (int target = 0; target < 4; target++) targets.visit(null, "target/" + index + "/" + target);
            targets.visitEnd();
            annotation.visitEnd();
        }
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] target(int returns) {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, TARGET, null, "java/lang/Object", null);
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "(I)I", null, null);
        method.visitCode();
        method.visitVarInsn(Opcodes.ILOAD, 0);
        method.visitIntInsn(Opcodes.BIPUSH, 7);
        method.visitInsn(Opcodes.IADD);
        method.visitVarInsn(Opcodes.ISTORE, 1);
        Label start = new Label();
        Label end = new Label();
        method.visitLabel(start);
        Label[] exits = new Label[returns];
        Arrays.setAll(exits, i -> new Label());
        method.visitVarInsn(Opcodes.ILOAD, 0);
        method.visitTableSwitchInsn(0, returns - 1, exits[0], exits);
        for (int i = 0; i < returns; i++) {
            method.visitLabel(exits[i]);
            method.visitLdcInsn(i);
            method.visitInsn(Opcodes.IRETURN);
        }
        method.visitLabel(end);
        method.visitLocalVariable("captured", "I", null, start, end, 1);
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static void verify(byte[] output, int returns) throws Exception {
        Class<?> target = new ClassLoader(FrameworkPerformanceBenchmark.class.getClassLoader()) {
            Class<?> define() { return defineClass(TARGET.replace('/', '.'), output, 0, output.length); }
        }.define();
        for (int value = 0; value < returns; value++) {
            Object result = target.getMethod("run", int.class).invoke(null, value);
            if (!Integer.valueOf(value).equals(result) || captured != value + 7) throw new AssertionError();
        }
    }
}
