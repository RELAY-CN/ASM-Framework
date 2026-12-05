/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 读取正在转换的目标方法签名，便于多个目标共用日志或诊断 handler。
 *
 * 用于非内联 [AsmInject] 的 `String` 参数，不消耗未标注参数的顺序位置。
 * 格式固定为 `包名.类名.方法名(JVM参数描述符)JVM返回描述符`，例如
 * `example.Service.run(I)Ljava/lang/String;`；嵌套类保留 `$`，描述符内部保留 `/`。
 * 签名取自转换时的类名、方法名与描述符，不恢复混淆前名称，也不包含泛型或参数名。
 * 框架将字符串常量写入目标字节码，不需要运行时反射或 LocalVariableTable。
 *
 * INVOKE 的 BEFORE/AFTER 和 INVOKE_ASSIGN 绑定外围目标方法，而非被调用的方法。
 * 支持 EXCEPTION_EXIT；不支持 inline、INVOKE REPLACE 或独立参数协议的 Modify/Redirect/Wrap handler。
 * Kotlin 直接写 `@Origin signature: String`；`object` 中采用静态 handler 时标记 `@JvmStatic`，
 * 无需其他 Kotlin 专用标记，普通实例 handler 则沿用 [AsmMixin] 的实例调用规则。
 *
 * @see Argument
 * @author Codex
 * @date 2026-12-05
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
annotation class Origin
