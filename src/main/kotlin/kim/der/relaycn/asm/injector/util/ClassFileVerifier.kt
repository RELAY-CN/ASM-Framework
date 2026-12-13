/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector.util

import kim.der.relaycn.asm.utils.transformer.ClassHierarchy
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.analysis.BasicValue
import org.objectweb.asm.tree.analysis.SimpleVerifier

/** 当前类和依赖的继承关系都由本次转换的 [ClassHierarchy] 提供，禁止 ASM 回退到反射。 */
internal open class ClassFileVerifier(private val hierarchy: ClassHierarchy) :
    SimpleVerifier(Opcodes.ASM9, null, null, null, false) {
    override fun isInterface(type: Type): Boolean = hierarchy.isInterface(type)

    override fun getSuperClass(type: Type): Type? = hierarchy.superClass(type)

    override fun isAssignableFrom(expected: Type, actual: Type): Boolean =
        hierarchy.isAssignableFrom(expected, actual)

    override fun getClass(type: Type): Class<*> = error("Unexpected reflective verification of $type")

    override fun isSubTypeOf(value: BasicValue, expected: BasicValue): Boolean {
        val expectedType = expected.type ?: return value == expected
        val actual = value.type ?: return false
        return acceptsInstructionType(expectedType, actual)
    }

    private fun acceptsInstructionType(expected: Type, actual: Type): Boolean {
        if (expected == actual) return true
        if (expected.sort != Type.OBJECT && expected.sort != Type.ARRAY) return false
        if (actual == NULL_TYPE) return true
        if (actual.sort != Type.OBJECT && actual.sort != Type.ARRAY) return false
        if (expected.sort == Type.ARRAY) {
            return actual.sort == Type.ARRAY && acceptsInstructionType(
                Type.getType(expected.descriptor.substring(1)), Type.getType(actual.descriptor.substring(1)),
            )
        }
        // 普通 JVM 指令允许接口宽松验证，显式绑定另行检查每个分支的真实类型。
        return isAssignableFrom(expected, actual) || isInterface(expected)
    }
}
