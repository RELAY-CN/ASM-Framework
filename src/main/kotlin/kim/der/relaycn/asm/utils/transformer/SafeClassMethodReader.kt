/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.utils.transformer

import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodNode

/**
 * 安全的类方法读取器。
 *
 * 使用 ASM 直接读取 classfile 中的方法信息，而不是通过反射解析方法签名。
 * 这样可以避免扫描阶段加载方法签名中的依赖类型，从而降低 [NoClassDefFoundError] 风险。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
object SafeClassMethodReader {
    /**
     * 安全读取类的所有方法节点。
     *
     * @param classfile 原始 classfile 字节码
     * @return 方法节点列表；保留构造器、静态初始化器、注解及方法体
     * @throws IllegalArgumentException classfile 格式或版本不被 ASM 支持
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun readMethods(
        classfile: ByteArray,
    ): List<MethodNode> {
        val classNode = ClassNode()
        ClassReader(classfile).accept(classNode, ClassReader.SKIP_FRAMES)
        return classNode.methods
    }

    /**
     * 从与转换共用的资源来源读取方法，不要求调用方先加载 Class。
     *
     * 缺失资源和读取错误向调用方传播，避免把失败当成没有方法。
     *
     * @param internalName 类的 JVM internal name
     * @param source 本次转换的 classfile 来源
     * @return 方法节点列表
     * @throws IllegalStateException 资源不存在或 classfile 的类名不匹配
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun readMethods(internalName: String, source: ClassFileSource): List<MethodNode> {
        val bytes = source.read(internalName) ?: error("Cannot find class file for $internalName")
        check(ClassReader(bytes).className == internalName) { "Classfile name mismatch for $internalName" }
        return readMethods(bytes)
    }

    /**
     * 检查方法节点是否带有指定注解。
     *
     * @param method 方法节点
     * @param annotationDesc 注解描述符，例如 `Lkim/der/relaycn/asm/api/annotation/AsmInject;`
     * @return 方法存在可见或不可见的指定注解时返回 `true`
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun hasAnnotation(
        method: MethodNode,
        annotationDesc: String,
    ): Boolean {
        if (method.visibleAnnotations != null) {
            for (annotation in method.visibleAnnotations) {
                if (annotation.desc == annotationDesc) {
                    return true
                }
            }
        }
        if (method.invisibleAnnotations != null) {
            for (annotation in method.invisibleAnnotations) {
                if (annotation.desc == annotationDesc) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * 读取方法节点中指定注解的属性值。
     *
     * @param method 方法节点
     * @param annotationDesc 注解描述符
     * @param key 注解属性名
     * @return 注解属性值；注解或属性不存在时返回 `null`
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun getAnnotationValue(
        method: MethodNode,
        annotationDesc: String,
        key: String,
    ): Any? {
        if (method.visibleAnnotations != null) {
            for (annotation in method.visibleAnnotations) {
                if (annotation.desc == annotationDesc) {
                    if (annotation.values != null) {
                        for (i in annotation.values.indices step 2) {
                            if (annotation.values[i] == key) {
                                return annotation.values[i + 1]
                            }
                        }
                    }
                }
            }
        }
        if (method.invisibleAnnotations != null) {
            for (annotation in method.invisibleAnnotations) {
                if (annotation.desc == annotationDesc) {
                    if (annotation.values != null) {
                        for (i in annotation.values.indices step 2) {
                            if (annotation.values[i] == key) {
                                return annotation.values[i + 1]
                            }
                        }
                    }
                }
            }
        }
        return null
    }
}
