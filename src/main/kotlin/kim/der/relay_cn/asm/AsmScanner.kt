/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relay_cn.asm

import kim.der.relay_cn.asm.api.annotation.AsmMixin
import java.io.File
import java.net.JarURLConnection
import java.net.URLClassLoader
import java.util.jar.JarFile

/**
 * ASM 扫描结果。
 *
 * 该结果用于替代静默扫描：调用方可以据此区分已注册、已扫描但不是 ASM、以及加载失败的类。
 * 结果对象是不可变快照，多个扫描来源的结果可通过 [merge] 合并。
 *
 * @param registeredClasses 成功注册到 [AsmRegistry] 的类名，使用 Java binary name
 * @param skippedClasses 成功加载但未标注 [AsmMixin] 的类名
 * @param failures 扫描或类加载失败的条目
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
data class AsmScanResult(
    /**
     * 成功注册到 [AsmRegistry] 的类名。
     *
     * 类名使用 Java binary name，例如 `com.example.MyMixin`。
     */
    val registeredClasses: List<String> = emptyList(),

    /**
     * 成功加载但未标注 [AsmMixin] 的类名。
     *
     * 调用方可用该列表诊断扫描范围是否过宽。
     */
    val skippedClasses: List<String> = emptyList(),

    /**
     * 扫描或类加载失败的条目。
     *
     * 失败不会中断整批扫描，而是收集到该列表中交给调用方处理。
     */
    val failures: List<AsmScanFailure> = emptyList(),
) {
    /**
     * 合并另一个扫描结果。
     *
     * 合并操作只拼接三个结果列表，不去重，也不改变原有顺序，便于调用方保留扫描来源的先后关系。
     *
     * @param other 另一个扫描结果
     * @return 合并后的新结果
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun merge(other: AsmScanResult): AsmScanResult =
        AsmScanResult(
            registeredClasses = registeredClasses + other.registeredClasses,
            skippedClasses = skippedClasses + other.skippedClasses,
            failures = failures + other.failures,
        )
}

/**
 * ASM 扫描失败条目。
 *
 * @param className 失败的类名、包名或 JAR 路径，取决于失败发生的位置
 * @param reason 失败原因摘要，优先使用异常消息，缺失时使用异常类名
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
data class AsmScanFailure(
    /**
     * 失败的类名、包名或 JAR 路径。
     *
     * 具体取值取决于失败发生在单类加载、包资源枚举还是 JAR 扫描阶段。
     */
    val className: String,

    /**
     * 失败原因摘要。
     *
     * 优先使用异常消息；异常没有消息时使用异常类名。
     */
    val reason: String,
)

/**
 * ASM 扫描器。
 *
 * 负责从包、目录、JAR 或指定 [ClassLoader] 中查找带 [AsmMixin] 的类并注册到 [AsmRegistry]。
 * 扫描过程中使用 `Class.forName(name, false, loader)` 加载类，避免仅扫描阶段触发类初始化副作用。
 *
 * 无返回值的扫描方法保留兼容性；需要诊断时应优先使用 `*WithResult` 入口读取成功、跳过与失败统计。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
object AsmScanner {
    /** 扫描过程中原地累积结果，避免每发现一个类都复制已有列表。 */
    private class AsmScanResultAccumulator {
        private val registeredClasses = mutableListOf<String>()
        private val skippedClasses = mutableListOf<String>()
        private val failures = mutableListOf<AsmScanFailure>()

        fun add(result: AsmScanResult) {
            registeredClasses.addAll(result.registeredClasses)
            skippedClasses.addAll(result.skippedClasses)
            failures.addAll(result.failures)
        }

        fun toResult(): AsmScanResult =
            AsmScanResult(
                registeredClasses = registeredClasses.toList(),
                skippedClasses = skippedClasses.toList(),
                failures = failures.toList(),
            )
    }

    /**
     * 扫描指定包中的所有 ASM 类并注册。
     *
     * 该入口使用当前线程上下文类加载器，并忽略返回的诊断结果。若调用方需要知道哪些类被跳过或失败，
     * 应使用 [scanPackageWithResult]。
     *
     * @param packageName 包名，例如 `com.example.asms`
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun scanPackage(packageName: String) {
        scanPackageWithResult(packageName)
    }

    /**
     * 扫描指定包中的所有 ASM 类并返回诊断结果。
     *
     * 该入口会委托当前线程上下文类加载器查找包资源，并合并所有 `file` 与 `jar` 资源的扫描结果。
     *
     * @param packageName 包名，例如 `com.example.asms`
     * @return 扫描诊断结果
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun scanPackageWithResult(packageName: String): AsmScanResult =
        scanClassLoaderWithResult(Thread.currentThread().contextClassLoader, packageName)

    /**
     * 扫描目录中的 ASM 类。
     *
     * 该入口使用当前线程上下文类加载器加载目录中发现的类，并忽略诊断结果。
     *
     * @param directory 包根目录对应的文件系统目录
     * @param packageName 该目录对应的包名
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun scanDirectory(
        directory: File,
        packageName: String,
    ) {
        scanDirectoryWithResult(directory, packageName)
    }

    /**
     * 扫描目录中的 ASM 类并返回诊断结果。
     *
     * 目录不存在或无法列出文件时返回空结果。子目录会按包名追加目录名递归扫描。
     *
     * @param directory 包根目录对应的文件系统目录
     * @param packageName 该目录对应的包名
     * @return 扫描诊断结果
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun scanDirectoryWithResult(
        directory: File,
        packageName: String,
    ): AsmScanResult = scanDirectory(directory, packageName, Thread.currentThread().contextClassLoader)

    /**
     * 扫描目录中的 ASM 类。
     *
     * @param directory 当前扫描目录
     * @param packageName 当前目录对应的包名
     * @param classLoader 用于加载类的类加载器
     * @return 当前目录及其子目录的扫描诊断结果
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    private fun scanDirectory(
        directory: File,
        packageName: String,
        classLoader: ClassLoader,
    ): AsmScanResult {
        if (!directory.exists()) return AsmScanResult()

        val files = directory.listFiles() ?: return AsmScanResult()
        val accumulator = AsmScanResultAccumulator()

        for (file in files) {
            // 模块描述符和 JAR 元数据不属于可加载的应用类。
            if (file.name == "module-info.class" || file.name == "META-INF") continue
            accumulator.add(
                if (file.isDirectory) {
                    scanDirectory(file, appendPackage(packageName, file.name), classLoader)
                } else if (file.name.endsWith(".class")) {
                    val simpleName = file.name.substring(0, file.name.length - 6)
                    val className = appendPackage(packageName, simpleName)
                    registerAsmClass(className, classLoader)
                } else {
                    AsmScanResult()
                },
            )
        }

        return accumulator.toResult()
    }

    /**
     * 扫描 JAR 文件中的 ASM 类。
     *
     * 该入口使用当前线程上下文类加载器作为父加载器，并忽略诊断结果。
     *
     * @param jarFile 待扫描的 JAR 文件
     * @param packageName 限定扫描的包名；为空字符串时扫描整个 JAR
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun scanJar(
        jarFile: File,
        packageName: String,
    ) {
        scanJarWithResult(jarFile, packageName)
    }

    /**
     * 扫描 JAR 文件中的 ASM 类并返回诊断结果。
     *
     * 该入口为目标 JAR 复用由注册表管理的 [URLClassLoader]，并捕获 Mixin classfile。
     * 已注册类的加载器在 [AsmRegistry.clear] 时关闭，以支持扫描结束后的依赖解析。
     *
     * @param jarFile 待扫描的 JAR 文件
     * @param packageName 限定扫描的包名；为空字符串时扫描整个 JAR
     * @return 扫描诊断结果
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun scanJarWithResult(
        jarFile: File,
        packageName: String,
    ): AsmScanResult = scanJar(jarFile, packageName, Thread.currentThread().contextClassLoader)

    /**
     * 扫描 JAR 文件中的 ASM 类。
     *
     * JAR 不存在时返回空结果。打开 JAR、遍历条目或创建类加载器失败时，会返回包含单个失败条目的结果，
     * 不会向外抛出异常。
     *
     * @param jarFile 待扫描的 JAR 文件
     * @param packageName 限定扫描的包名
     * @param parentClassLoader JAR 类加载器的父加载器
     * @return 扫描诊断结果
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    private fun scanJar(
        jarFile: File,
        packageName: String,
        parentClassLoader: ClassLoader,
    ): AsmScanResult {
        if (!jarFile.exists()) return AsmScanResult()

        return try {
            val packagePath = packageName.replace('.', '/')
            val packagePrefix = if (packagePath.isEmpty()) "" else "$packagePath/"
            val accumulator = AsmScanResultAccumulator()

            JarFile(jarFile, true, JarFile.OPEN_READ, JarFile.runtimeVersion()).use { jar ->
                AsmRegistry.withJarClassLoader(jarFile, parentClassLoader) { classLoader ->
                    // 版本视图使用逻辑类名，避免重复扫描或将版本目录当作包名。
                    jar.versionedStream().use { entries ->
                        entries.forEach { entry ->
                            val name = entry.name
                            if (!entry.isDirectory && !name.startsWith("META-INF/") && name != "module-info.class" &&
                                name.startsWith(packagePrefix) && name.endsWith(".class")
                            ) {
                                val className = name.substring(0, name.length - 6).replace('/', '.')
                                accumulator.add(
                                    registerAsmClass(className, classLoader) {
                                        // 让加载器选择多版本 JAR 条目，保持反射类与 classfile 快照一致。
                                        val inputStream = checkNotNull(classLoader.getResourceAsStream(name)) {
                                            "Cannot find class file for $className"
                                        }
                                        inputStream.use { it.readBytes() }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            accumulator.toResult()
        } catch (throwable: Throwable) {
            AsmScanResult(failures = listOf(AsmScanFailure(jarFile.absolutePath, throwable.message ?: throwable.javaClass.name)))
        }
    }

    /**
     * 扫描指定类加载器中的所有 ASM 类。
     *
     * 该入口忽略诊断结果；需要读取扫描统计时使用 [scanClassLoaderWithResult]。
     *
     * @param classLoader 用于查找资源与加载类的类加载器
     * @param packageName 包名，例如 `com.example.asms`
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun scanClassLoader(
        classLoader: ClassLoader,
        packageName: String,
    ) {
        scanClassLoaderWithResult(classLoader, packageName)
    }

    /**
     * 扫描指定类加载器中的所有 ASM 类并返回诊断结果。
     *
     * 当前实现支持 `file` 与 `jar` 资源协议；其他协议会被跳过并计为空结果。
     * 资源枚举或 URI 转换失败时，会返回包含包级失败条目的结果。
     *
     * @param classLoader 用于查找资源与加载类的类加载器
     * @param packageName 包名，例如 `com.example.asms`
     * @return 扫描诊断结果
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun scanClassLoaderWithResult(
        classLoader: ClassLoader,
        packageName: String,
    ): AsmScanResult {
        val path = packageName.replace('.', '/')
        return try {
            val accumulator = AsmScanResultAccumulator()
            classLoader.getResources(path).iterator().forEach { resource ->
                accumulator.add(
                    when (resource.protocol) {
                        "file" -> scanDirectory(File(resource.toURI()), packageName, classLoader)
                        "jar" -> {
                            val connection = resource.openConnection()
                            if (connection is JarURLConnection) {
                                scanJar(File(connection.jarFileURL.toURI()), packageName, classLoader)
                            } else {
                                AsmScanResult()
                            }
                        }
                        else -> AsmScanResult()
                    },
                )
            }
            accumulator.toResult()
        } catch (throwable: Throwable) {
            AsmScanResult(failures = listOf(AsmScanFailure(packageName, throwable.message ?: throwable.javaClass.name)))
        }
    }

    /**
     * 加载并注册带有 @AsmMixin 注解的类。
     *
     * 使用延迟初始化加载，避免扫描阶段执行类初始化逻辑。
     *
     * @param className 待加载的 Java binary name
     * @param classLoader 用于加载类的类加载器
     * @return 单个类的扫描诊断结果
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    private fun registerAsmClass(
        className: String,
        classLoader: ClassLoader,
        asmClassBytes: (() -> ByteArray)? = null,
    ): AsmScanResult =
        try {
            val clazz = Class.forName(className, false, classLoader)
            if (clazz.isAnnotationPresent(AsmMixin::class.java)) {
                // 父加载器可能已经定义同名类，此时不能绑定当前 JAR 中的另一份字节码。
                if (asmClassBytes != null && clazz.classLoader === classLoader) {
                    AsmRegistry.registerScanned(clazz, asmClassBytes())
                } else {
                    AsmRegistry.register(clazz)
                }
                AsmScanResult(registeredClasses = listOf(className))
            } else {
                AsmScanResult(skippedClasses = listOf(className))
            }
        } catch (throwable: Throwable) {
            AsmScanResult(failures = listOf(AsmScanFailure(className, throwable.message ?: throwable.javaClass.name)))
        }

    private fun appendPackage(packageName: String, name: String): String =
        if (packageName.isEmpty()) name else "$packageName.$name"
}
