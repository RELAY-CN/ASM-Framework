/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * 将目标类自身声明的字段当前值传入非内联 [AsmInject] handler，不消耗未标注参数的位置。
 *
 * 在目标字节码中直接读取字段，支持 private 字段且不需要反射、[Shadow] 或 [Accessor]。
 * 实例字段来自外围目标方法的原 receiver；静态字段不需要 receiver。
 * 基本类型必须精确匹配，引用类型允许安全上转型；不自动装箱，不搜索继承字段或推断 getter。
 * 绑定只传值，不写回字段；对象和数组仍是原引用，handler 对其内容的修改仍然可见。
 * 同一次转换中任一 Mixin 用 [AsmDelete] 或 [RemoveField] 删除绑定字段时转换失败，与优先级无关。
 *
 * 支持 INVOKE 的 BEFORE/AFTER、INVOKE_ASSIGN 及 EXCEPTION_EXIT；异常出口读取当时的字段值，
 * 不是入口快照。不支持 inline、INVOKE REPLACE 或独立参数协议的 Modify/Redirect/Wrap handler。
 * 实例字段不能用于静态目标方法或构造器；静态字段可用于这些位置。
 * 使用 [kim.der.relaycn.asm.transformer.AsmProcessor] 提供本次转换的字段元数据；
 * 仅有 MethodNode 的底层注入器工厂无法解析字段。
 *
 * Kotlin 写作 `@FieldValue("state") state: String?`，名称必须是实际 JVM backing field 名，
 * 无需给目标字段加 `@JvmField`。没有 backing field 的计算属性不适用；此绑定不会调用自定义 getter。
 * Kotlin object 的静态 handler 使用 `@JvmStatic`，实例 handler 沿用 [AsmMixin] 规则。
 *
 * @property value 当前目标类声明的 JVM 字段名，必须非空白且唯一
 * @see Shadow
 * @see Accessor
 * @author Codex
 * @date 2026-12-05
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
annotation class FieldValue(val value: String)
