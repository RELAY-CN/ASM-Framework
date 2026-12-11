/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector.impl

import java.lang.reflect.Array as ReflectArray
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

/**
 * 默认返回值提供器。
 *
 * 该对象为 `@ReplaceAllMethods` 替换的方法和 `@WrapWithCondition` 跳过的操作提供运行期默认值。
 *
 * ## 默认值策略
 *
 * - `void` 返回 `null`
 * - 基础类型返回 JVM 默认零值
 * - `String` 和 `CharSequence` 返回空字符串
 * - 枚举及带类体的枚举常量子类返回 `null`，避免构造出不存在的枚举常量
 * - 接口返回动态代理，代理方法继续按返回类型生成默认值。JVM 禁止创建代理时返回 `null`
 * - 数组返回对应维度的空数组
 * - 抽象类返回 `null`
 * - 普通类优先调用无参构造器，缺少时使用首个构造器并填充参数默认值。构造器不可访问时返回 `null`
 *
 * @author Dr (dr@der.kim)
 * @date 2026-06-01
 */
object DefaultReturnValueProvider {
    /**
     * 根据返回类型生成默认值。
     *
     * @param type 目标方法返回类型
     * @return 可作为该类型返回值使用的默认对象；无法构造时返回 `null`
     *
     * @author Dr (dr@der.kim)
     * @date 2026-06-01
     */
    @JvmStatic
    @Suppress("UNUSED")
    fun defaultValue(type: Class<*>): Any? =
        when {
            type == Void.TYPE -> null
            type.isPrimitive -> primitiveValue(type)
            Enum::class.java.isAssignableFrom(type) -> null
            type == String::class.java -> ""
            type == CharSequence::class.java -> ""
            type.isInterface -> proxyFor(type)
            type.isArray -> emptyArrayValue(type)
            Modifier.isAbstract(type.modifiers) -> null
            else -> instantiate(type)
        }

    private fun primitiveValue(type: Class<*>): Any =
        when (type) {
            Boolean::class.javaPrimitiveType -> false
            Byte::class.javaPrimitiveType -> 0.toByte()
            Short::class.javaPrimitiveType -> 0.toShort()
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            Float::class.javaPrimitiveType -> 0.0f
            Double::class.javaPrimitiveType -> 0.0
            Char::class.javaPrimitiveType -> 0.toChar()
            else -> error("Unsupported primitive return type: ${type.name}")
        }

    private fun proxyFor(type: Class<*>): Any? =
        try {
            Proxy.newProxyInstance(type.classLoader, arrayOf(type), DefaultReturnInvocationHandler)
        } catch (_: IllegalArgumentException) {
            // 由运行中的 JDK 判定接口能否代理，包括新版 JDK 的密封接口和隐藏接口。
            null
        } catch (_: SecurityException) {
            null
        }

    private fun emptyArrayValue(type: Class<*>): Any {
        var componentType = type
        var dimension = 0
        while (componentType.isArray) {
            dimension++
            componentType = componentType.componentType
        }
        return ReflectArray.newInstance(componentType, *IntArray(dimension))
    }

    private fun instantiate(type: Class<*>): Any? =
        try {
            val constructor = try {
                type.getDeclaredConstructor()
            } catch (_: NoSuchMethodException) {
                type.declaredConstructors.firstOrNull() ?: return null
            }
            if (!constructor.trySetAccessible()) {
                return null
            }
            if (constructor.parameterCount == 0) {
                constructor.newInstance()
            } else {
                val arguments = constructor.parameterTypes.map(::constructorArgumentValue).toTypedArray()
                constructor.newInstance(*arguments)
            }
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: SecurityException) {
            null
        }

    private fun constructorArgumentValue(type: Class<*>): Any? =
        if (type.isPrimitive) {
            primitiveValue(type)
        } else {
            null
        }

    private object DefaultReturnInvocationHandler : InvocationHandler {
        override fun invoke(
            proxy: Any,
            method: Method,
            args: Array<out Any?>?,
        ): Any? =
            when {
                method.name == "equals" && method.parameterTypes.contentEquals(arrayOf(Any::class.java)) ->
                    proxy === args?.firstOrNull()
                method.name == "hashCode" && method.parameterTypes.isEmpty() ->
                    System.identityHashCode(proxy)
                method.name == "toString" && method.parameterTypes.isEmpty() ->
                    "${proxy.javaClass.interfaces.firstOrNull()?.name ?: "Proxy"}@${System.identityHashCode(proxy)}"
                else -> defaultValue(method.returnType)
            }
    }
}
