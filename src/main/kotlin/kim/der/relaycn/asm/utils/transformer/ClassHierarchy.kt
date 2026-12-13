/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.utils.transformer

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.ClassNode

/**
 * 单次转换的 classfile 继承关系解析器，供参数校验与 frame 计算共用。
 *
 * 成功读取的头信息被缓存，失败不缓存。来源由 [ClassFileSource.fromLoader] 创建时复用该加载器的共享缓存，
 * 否则缓存仅在本实例内有效。当前目标节点优先且从不写入缓存，因而增删接口后无需刷新另一份继承关系。
 * 实例应局限于单次转换，不跨线程共享；共享缓存本身线程安全。
 *
 * @param source 唯一的依赖字节码来源
 * @param current 正在改写的目标类；每次查询读取其最新头信息
 * @author Codex
 * @date 2026-12-07
 */
class ClassHierarchy(internal val source: ClassFileSource, private val current: ClassNode? = null) {
    /** 直接使用注入器工厂时，路径匹配的注册信息可能没有唯一目标。 */
    internal val currentClassName: String? get() = current?.name

    private val headers: MutableMap<String, ClassHeader> =
        (source as? LoaderClassFileSource)?.headers ?: HashMap()

    /** 判断 [actual] 的值是否可以赋给 [expected]；基本类型严格匹配，数组按 JVM 分量规则协变。 */
    fun isAssignableFrom(expected: Type, actual: Type): Boolean {
        if (expected == actual) return true
        if (!isReference(expected) || !isReference(actual)) return false
        if (actual == NULL_TYPE) return true
        if (expected == NULL_TYPE) return false
        if (actual.sort == Type.ARRAY) {
            if (expected.sort == Type.ARRAY) {
                return isAssignableFrom(component(expected), component(actual))
            }
            return expected.internalName in ARRAY_SUPERTYPES
        }
        if (expected.sort == Type.ARRAY) return false
        // 即使目标是 Object，也遍历实际类型，避免把缺失或循环的层级悄悄判为可赋值。
        return expected.internalName in ancestors(actual.internalName)
    }

    /** 判断引用是否为接口；数组和基本类型返回 false。 */
    fun isInterface(type: Type): Boolean =
        type.sort == Type.OBJECT && type != NULL_TYPE && header(type.internalName).access and Opcodes.ACC_INTERFACE != 0

    /** 返回直接父类；数组的父类为 Object，Object 与基本类型没有父类。 */
    fun superClass(type: Type): Type? = when (type.sort) {
        Type.ARRAY -> OBJECT
        Type.OBJECT -> if (type == NULL_TYPE) null else header(type.internalName).parent?.let(Type::getObjectType)
        else -> null
    }

    /**
     * 计算 frame 合流类型，接受对象 internal name 或数组描述符。
     *
     * 无关接口按 JVM frame 规则合流为 Object；缺失资源、错误类名或循环继承直接失败。
     */
    fun commonSuperClass(first: String, second: String): String {
        val result = commonType(Type.getObjectType(first), Type.getObjectType(second))
        return result.internalName
    }

    private fun commonType(first: Type, second: Type): Type {
        if (isAssignableFrom(first, second)) return first
        if (isAssignableFrom(second, first)) return second
        if (first.sort == Type.ARRAY && second.sort == Type.ARRAY) {
            val left = component(first)
            val right = component(second)
            return if (isReference(left) && isReference(right)) {
                Type.getType("[${commonType(left, right).descriptor}")
            } else OBJECT
        }
        if (first.sort == Type.ARRAY || second.sort == Type.ARRAY || isInterface(first) || isInterface(second)) {
            return OBJECT
        }
        val rightAncestors = ancestors(second.internalName)
        var cursor = superClass(first)
        while (cursor != null) {
            if (cursor.internalName in rightAncestors) return cursor
            cursor = superClass(cursor)
        }
        error("No common superclass for $first and $second")
    }

    private fun ancestors(name: String): Set<String> {
        val result = linkedSetOf<String>()
        val active = hashSetOf<String>()
        // 显式栈既能区分菱形继承与循环，也避免深层依赖耗尽 JVM 调用栈。
        val pending = ArrayDeque<Pair<String, Boolean>>()
        pending.addLast(name to false)
        while (pending.isNotEmpty()) {
            val (next, exit) = pending.removeLast()
            if (exit) {
                active.remove(next)
                result.add(next)
                continue
            }
            check(next !in active) { "Cyclic classfile hierarchy at $next" }
            if (next in result) continue
            val info = header(next)
            active.add(next)
            pending.addLast(next to true)
            info.parent?.let { pending.addLast(it to false) }
            info.interfaces.forEach { pending.addLast(it to false) }
        }
        return result
    }

    private fun header(name: String): ClassHeader {
        current?.takeIf { it.name == name }?.let {
            return ClassHeader(it.access, it.superName, it.interfaces.toList())
        }
        headers[name]?.let { return it }
        // 先完成读取与校验再写入；异常直接抛出，失败结果不会进入缓存。
        val bytes = source.read(name) ?: error("Cannot create ClassReader for type $name")
        val reader = ClassReader(bytes)
        check(reader.className == name) { "Classfile name mismatch: expected $name, found ${reader.className}" }
        val header = ClassHeader(reader.access, reader.superName, reader.interfaces.toList())
        return headers.putIfAbsent(name, header) ?: header
    }

    private fun component(type: Type): Type = Type.getType(type.descriptor.substring(1))
    private fun isReference(type: Type): Boolean = type.sort == Type.OBJECT || type.sort == Type.ARRAY

    private companion object {
        val OBJECT: Type = Type.getObjectType("java/lang/Object")
        val NULL_TYPE: Type = Type.getObjectType("null")
        val ARRAY_SUPERTYPES = setOf("java/lang/Object", "java/lang/Cloneable", "java/io/Serializable")
    }
}
