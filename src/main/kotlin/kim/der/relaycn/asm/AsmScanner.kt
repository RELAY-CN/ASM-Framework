/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm

import kim.der.relaycn.asm.data.MixinAnnotations
import kim.der.relaycn.asm.data.MixinClass
import kim.der.relaycn.asm.utils.transformer.ClassFileSource

import kim.der.relaycn.asm.api.annotation.AsmMixin
import java.io.File
import java.net.JarURLConnection
import java.util.jar.JarFile

/**
 * ASM 扫描器。
 *
 * 负责从包、目录、JAR 或指定 [ClassLoader] 中查找带 [AsmMixin] 的类并注册到指定 [MixinRegistry]。
 * 直接解析 classfile；入口加载器只提供资源，不加载或初始化扫描到的类。
 * 默认写入全局 [AsmRegistry]；显式传入 registry 时，扫描来源、去重与清理均属于该实例。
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
     * @param registry 接收扫描结果的注册表；省略时使用默认全局表
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    @JvmOverloads
    fun scanPackage(packageName: String, registry: MixinRegistry = AsmRegistry.defaultRegistry) {
        scanPackageWithResult(packageName, registry)
    }

    /**
     * 扫描指定包中的所有 ASM 类并返回诊断结果。
     *
     * 该入口会委托当前线程上下文类加载器查找包资源，并合并所有 `file` 与 `jar` 资源的扫描结果。
     *
     * @param packageName 包名，例如 `com.example.asms`
     * @param registry 接收扫描结果的注册表；省略时使用默认全局表
     * @return 扫描诊断结果
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    @JvmOverloads
    fun scanPackageWithResult(
        packageName: String,
        registry: MixinRegistry = AsmRegistry.defaultRegistry,
    ): AsmScanResult = scanClassLoaderWithResult(Thread.currentThread().contextClassLoader, packageName, registry)

    /**
     * 扫描目录中的 ASM 类。
     *
     * 该入口直接读取目录字节，以当前线程上下文类加载器提供补充资源，并忽略诊断结果。
     *
     * @param directory 包根目录对应的文件系统目录
     * @param packageName 该目录对应的包名
     * @param registry 接收扫描结果的注册表；省略时使用默认全局表
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    @JvmOverloads
    fun scanDirectory(
        directory: File,
        packageName: String,
        registry: MixinRegistry = AsmRegistry.defaultRegistry,
    ) {
        scanDirectoryWithResult(directory, packageName, registry)
    }

    /**
     * 扫描目录中的 ASM 类并返回诊断结果。
     *
     * 目录不存在或无法列出文件时返回空结果。子目录会按包名追加目录名递归扫描。
     *
     * @param directory 包根目录对应的文件系统目录
     * @param packageName 该目录对应的包名
     * @param registry 接收扫描结果的注册表；省略时使用默认全局表
     * @return 扫描诊断结果
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    @JvmOverloads
    fun scanDirectoryWithResult(
        directory: File,
        packageName: String,
        registry: MixinRegistry = AsmRegistry.defaultRegistry,
    ): AsmScanResult = scanDirectory(directory, packageName, Thread.currentThread().contextClassLoader, registry)

    /**
     * 扫描目录中的 ASM 类。
     *
     * @param directory 当前扫描目录
     * @param packageName 当前目录对应的包名
     * @param classLoader 补充依赖资源的入口加载器
     * @param registry 接收扫描结果的注册表
     * @return 当前目录及其子目录的扫描诊断结果
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    private fun scanDirectory(
        directory: File,
        packageName: String,
        classLoader: ClassLoader,
        registry: MixinRegistry,
    ): AsmScanResult {
        if (!directory.exists()) return AsmScanResult()

        var root = directory.canonicalFile
        repeat(packageName.split('.').count { it.isNotEmpty() }) {
            root = requireNotNull(root.parentFile) { "Package $packageName has no classpath root for $directory" }
        }
        return registry.withScanSource(root, classLoader) { source ->
            scanDirectory(directory, packageName, source, registry)
        }
    }

    private fun scanDirectory(
        directory: File,
        packageName: String,
        source: ClassFileSource,
        registry: MixinRegistry,
    ): AsmScanResult {
        val files = directory.listFiles() ?: return AsmScanResult()
        val accumulator = AsmScanResultAccumulator()

        for (file in files) {
            // 模块描述符和 JAR 元数据不属于可加载的应用类。
            if (file.name == "module-info.class" || file.name == "META-INF") continue
            accumulator.add(
                if (file.isDirectory) {
                    scanDirectory(file, appendPackage(packageName, file.name), source, registry)
                } else if (file.name.endsWith(".class")) {
                    val simpleName = file.name.substring(0, file.name.length - 6)
                    val className = appendPackage(packageName, simpleName)
                    registerAsmClass(className, source, registry, file::readBytes)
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
     * @param registry 接收扫描结果的注册表；省略时使用默认全局表
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    @JvmOverloads
    fun scanJar(
        jarFile: File,
        packageName: String,
        registry: MixinRegistry = AsmRegistry.defaultRegistry,
    ) {
        scanJarWithResult(jarFile, packageName, registry)
    }

    /**
     * 扫描 JAR 文件中的 ASM 类并返回诊断结果。
     *
     * 该入口直接读取运行时版本视图中的 classfile；扫描结束立即关闭 JAR。
     * 后续依赖读取按需打开资源，不创建加载器；已注册来源保留入口 loader 的引用，直到 clear。
     *
     * @param jarFile 待扫描的 JAR 文件
     * @param packageName 限定扫描的包名；为空字符串时扫描整个 JAR
     * @param registry 接收扫描结果的注册表；省略时使用默认全局表
     * @return 扫描诊断结果
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    @JvmOverloads
    fun scanJarWithResult(
        jarFile: File,
        packageName: String,
        registry: MixinRegistry = AsmRegistry.defaultRegistry,
    ): AsmScanResult = scanJar(jarFile, packageName, Thread.currentThread().contextClassLoader, registry)

    /**
     * 扫描 JAR 文件中的 ASM 类。
     *
     * JAR 不存在时返回空结果。打开 JAR、遍历条目或建立资源来源失败时，会返回包含单个失败条目的结果，
     * 不会向外抛出异常。
     *
     * @param jarFile 待扫描的 JAR 文件
     * @param packageName 限定扫描的包名
     * @param parentClassLoader 扫描路径缺少资源时使用的入口加载器
     * @param registry 接收扫描结果的注册表
     * @return 扫描诊断结果
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    private fun scanJar(
        jarFile: File,
        packageName: String,
        parentClassLoader: ClassLoader,
        registry: MixinRegistry,
    ): AsmScanResult {
        if (!jarFile.exists()) return AsmScanResult()

        return try {
            val packagePath = packageName.replace('.', '/')
            val packagePrefix = if (packagePath.isEmpty()) "" else "$packagePath/"
            val accumulator = AsmScanResultAccumulator()

            JarFile(jarFile, true, JarFile.OPEN_READ, JarFile.runtimeVersion()).use { jar ->
                registry.withScanSource(jarFile, parentClassLoader) { source ->
                    // 版本视图使用逻辑类名，避免重复扫描或将版本目录当作包名。
                    jar.versionedStream().use { entries ->
                        entries.forEach { entry ->
                            val name = entry.name
                            if (!entry.isDirectory && !name.startsWith("META-INF/") && name != "module-info.class" &&
                                name.startsWith(packagePrefix) && name.endsWith(".class")
                            ) {
                                val className = name.substring(0, name.length - 6).replace('/', '.')
                                accumulator.add(
                                    registerAsmClass(className, source, registry) {
                                        jar.getInputStream(entry).use { it.readBytes() }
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
     * @param classLoader 仅用于查找和读取资源的入口加载器
     * @param packageName 包名，例如 `com.example.asms`
     * @param registry 接收扫描结果的注册表；省略时使用默认全局表
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    @JvmOverloads
    fun scanClassLoader(
        classLoader: ClassLoader,
        packageName: String,
        registry: MixinRegistry = AsmRegistry.defaultRegistry,
    ) {
        scanClassLoaderWithResult(classLoader, packageName, registry)
    }

    /**
     * 扫描指定类加载器中的所有 ASM 类并返回诊断结果。
     *
     * 当前实现支持 `file` 与 `jar` 资源协议；其他协议会被跳过并计为空结果。
     * 资源枚举或 URI 转换失败时，会返回包含包级失败条目的结果。
     *
     * @param classLoader 仅用于查找和读取资源的入口加载器
     * @param packageName 包名，例如 `com.example.asms`
     * @param registry 接收扫描结果的注册表；省略时使用默认全局表
     * @return 扫描诊断结果
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    @JvmOverloads
    fun scanClassLoaderWithResult(
        classLoader: ClassLoader,
        packageName: String,
        registry: MixinRegistry = AsmRegistry.defaultRegistry,
    ): AsmScanResult {
        val path = packageName.replace('.', '/')
        return try {
            val accumulator = AsmScanResultAccumulator()
            classLoader.getResources(path).iterator().forEach { resource ->
                accumulator.add(
                    when (resource.protocol) {
                        "file" -> scanDirectory(File(resource.toURI()), packageName, classLoader, registry)
                        "jar" -> {
                            val connection = resource.openConnection()
                            if (connection is JarURLConnection) {
                                scanJar(File(connection.jarFileURL.toURI()), packageName, classLoader, registry)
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
     * 解析并注册带有 @AsmMixin 注解的 classfile。
     *
     * 未标记的 classfile 计为跳过；解析或资源读取失败只影响当前候选。
     *
     * @param className 候选的 Java binary name
     * @param source 显式依赖资源来源
     * @param registry 接收解析结果的注册表
     * @param asmClassBytes 当前候选的字节码读取函数
     * @return 单个类的扫描诊断结果
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    private fun registerAsmClass(
        className: String,
        source: ClassFileSource,
        registry: MixinRegistry,
        asmClassBytes: () -> ByteArray,
    ): AsmScanResult =
        try {
            val bytes = asmClassBytes()
            val actualName = org.objectweb.asm.ClassReader(bytes).className.replace('/', '.')
            require(actualName == className) { "Classfile name mismatch: expected $className, got $actualName" }
            val mixin = MixinClass.readAnnotated(bytes, source)
            if (mixin != null) {
                registry.registerParsed(mixin)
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
