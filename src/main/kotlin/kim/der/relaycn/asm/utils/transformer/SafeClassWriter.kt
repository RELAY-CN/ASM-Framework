/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.utils.transformer

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter

/**
 * 使用统一 classfile 继承关系写出 frame，禁止 ClassWriter 的默认类加载路径。
 *
 * @param cr 同次读取的原始字节码；可为 null
 * @param hierarchy 本次转换的类型解析上下文
 * @param flags ASM 写入标志
 * @author Codex
 * @date 2026-12-07
 */
internal class SafeClassWriter(
    cr: ClassReader?,
    private val hierarchy: ClassHierarchy,
    flags: Int,
) : ClassWriter(cr, flags) {
    public override fun getCommonSuperClass(type1: String, type2: String): String =
        hierarchy.commonSuperClass(type1, type2)
}
