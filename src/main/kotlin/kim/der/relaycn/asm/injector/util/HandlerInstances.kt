/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.injector.util

import kim.der.relaycn.asm.data.MixinClass
import kim.der.relaycn.asm.data.MixinField
import org.objectweb.asm.Opcodes

/**
 * 统一 handler 接收者的字段契约，兼容 Kotlin object 与等价的 Java 单例。
 *
 * 生成的 GETSTATIC 只能访问公开、静态且描述符等于声明类的 INSTANCE；普通同名业务字段不算单例。
 * 只检查 classfile 字段元数据，不读取值或触发类加载、类初始化。
 *
 * @author Codex
 * @date 2026-12-06
 */
internal object HandlerInstances {
    /**
     * 查找可由生成字节码直接读取的单例字段，不执行 Mixin 初始化。
     *
     * @param type handler 声明类
     * @return 满足 GETSTATIC 契约的字段；普通类返回 null
     * @author Codex
     * @date 2026-12-06
     */
    fun singletonField(type: MixinClass): MixinField? = type.fields.firstOrNull { field ->
        field.name == "INSTANCE" && field.type == type.type &&
            field.modifiers and Opcodes.ACC_STATIC != 0 && field.modifiers and Opcodes.ACC_PUBLIC != 0
    }
}
