package kim.der.relaycn.asm.api.annotation

import kotlin.reflect.KClass

/**
 * 将指定 owner 的静态调用转发到 bridge 中同名、同描述符的 public static 方法。
 *
 * @property owners 要重定向的静态调用 owner 类名
 * @property bridge 提供同名、同描述符静态方法的桥接类
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class RedirectStaticOwner(vararg val owners: String, val bridge: KClass<*>)
