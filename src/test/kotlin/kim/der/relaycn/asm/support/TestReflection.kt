/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.support

import org.objectweb.asm.Type
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * 供测试驱动跨 ClassLoader 调用转换后的对象，handler 本身仍直接调用业务代码。
 *
 * 调用处必须写明方法名和完整 JVM 描述符，避免参数装箱、null 或重载使测试调用了错误方法。
 * @author Codex
 * @date 2026-12-05
 */
internal object TestReflection {
    /** 读取明确命名的静态字段；仅用于运行结果或内部缓存契约断言。 */
    fun staticField(type: Class<*>, name: String): Any? {
        val field = type.getDeclaredField(name)
        check(java.lang.reflect.Modifier.isStatic(field.modifiers)) { "Expected static field ${type.name}.$name" }
        check(field.trySetAccessible()) { "Cannot access ${type.name}.$name" }
        return field.get(null)
    }

    /** 读取明确命名的实例字段；仅用于内部缓存契约断言。 */
    fun instanceField(receiver: Any, name: String): Any? {
        val field = receiver.javaClass.getDeclaredField(name)
        check(field.trySetAccessible()) { "Cannot access ${receiver.javaClass.name}.$name" }
        return field.get(receiver)
    }

    /** 调用目标类的无参构造方法 `<init>()V`，保留反射访问检查与初始化异常。 */
    fun newInstance(type: Class<*>): Any = type.getDeclaredConstructor().newInstance()

    /** 按 `方法名(参数描述符)返回描述符` 查找公开方法，包括继承的方法。 */
    fun method(type: Class<*>, signature: String): Method {
        val matches = type.methods.filter { it.name + Type.getMethodDescriptor(it) == signature }
        check(matches.size == 1) { "Expected one public method ${type.name}.$signature, found ${matches.size}" }
        return matches.single()
    }

    /** 调用指定实例方法；失败消息标明目标签名，InvocationTargetException.cause 保留原异常对象。 */
    fun invoke(receiver: Any, signature: String, vararg arguments: Any?): Any? {
        val method = method(receiver.javaClass, signature)
        return try {
            method.invoke(receiver, *arguments)
        } catch (failure: InvocationTargetException) {
            throw InvocationTargetException(failure.targetException, "Invocation failed: ${receiver.javaClass.name}.$signature")
        }
    }
}
