/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.utils.transformer

import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.*

/**
 * 字节码指令构造工具。
 *
 * 该对象封装 ASM Tree API 中常见的类型常量加载、装箱、拆箱、局部变量读取与返回指令构造逻辑。
 * 所有方法只创建指令节点或指令列表，不会直接修改目标方法。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Suppress("UNUSED")
internal object InstructionUtil {
    /** 将栈顶接收者移到原值之前，避免生成会干扰后续 Mixin 按序号匹配的临时 LOAD / STORE。 */
    fun moveReceiverBeforeValue(il: InsnList, valueType: Type) {
        if (valueType.size == 2) {
            // SWAP 只支持两个单槽值。对 long / double 先复制接收者到值下方，再弹掉栈顶副本。
            il.add(InsnNode(Opcodes.DUP_X2))
            il.add(InsnNode(Opcodes.POP))
        } else {
            il.add(InsnNode(Opcodes.SWAP))
        }
    }

    /** 恢复原引用类型。对 null 等仅知为 Object 的值，CHECKCAST Object 会丢失 handler 返回的具体类型。 */
    fun addValueCastIfNeeded(il: InsnList, expected: Type, returned: Type) {
        if (expected == returned || (expected.sort != Type.OBJECT && expected.sort != Type.ARRAY)) return
        if (expected.internalName != "java/lang/Object") {
            il.add(TypeInsnNode(Opcodes.CHECKCAST, expected.internalName))
        }
    }

    /** 框架内部参数不能成为同次转换中后续 Mixin 的常量候选或切片边界。 */
    class MetadataLdc(value: Any) : LdcInsnNode(value) {
        override fun clone(labels: MutableMap<LabelNode, LabelNode>): AbstractInsnNode =
            MetadataLdc(cst).cloneAnnotations(this)

        override fun accept(methodVisitor: MethodVisitor) {
            if (!copyMetadataTo(methodVisitor)) super.accept(methodVisitor)
        }
    }

    /** 保留 ACONST_NULL、ICONST 等短指令原有编码。 */
    class MetadataInsn(opcode: Int) : InsnNode(opcode) {
        override fun clone(labels: MutableMap<LabelNode, LabelNode>): AbstractInsnNode =
            MetadataInsn(opcode).cloneAnnotations(this)

        override fun accept(methodVisitor: MethodVisitor) {
            if (!copyMetadataTo(methodVisitor)) super.accept(methodVisitor)
        }
    }

    // 重载试注入用 MethodNode.accept 复制方法，普通 visitInsn 只保留操作码。自定义 visitor 仍走 ASM 访问协议。
    private fun AbstractInsnNode.copyMetadataTo(visitor: MethodVisitor): Boolean {
        if (visitor !is MethodNode || visitor.javaClass != MethodNode::class.java) return false
        visitor.instructions.add(clone(java.util.Collections.emptyMap()))
        return true
    }

    /** 将条件跳转转换成 handler 的布尔入参，两个内部标志都不参与后续常量匹配。 */
    fun branchValue(opcode: Int): InsnList {
        val taken = LabelNode()
        val end = LabelNode()
        return InsnList().apply {
            add(JumpInsnNode(opcode, taken))
            add(MetadataInsn(Opcodes.ICONST_0))
            add(JumpInsnNode(Opcodes.GOTO, end))
            add(taken)
            add(MetadataInsn(Opcodes.ICONST_1))
            add(end)
        }
    }

    /**
     * 构造加载 [Type] 对应 `Class` 对象的指令。
     *
     * 基础类型与 `void` 返回对应包装类型的 `TYPE` 字段；引用类型与数组类型直接加载 ASM [Type] 常量。
     *
     * @param type 需要加载的 JVM 类型
     * @return 可插入方法体的单条加载指令
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun loadType(type: Type): AbstractInsnNode =
        when (type.sort) {
            Type.BOOLEAN, Type.BYTE, Type.SHORT, Type.INT, Type.FLOAT, Type.LONG, Type.DOUBLE, Type.CHAR, Type.VOID ->
                FieldInsnNode(
                    Opcodes.GETSTATIC,
                    getWrapper(type).internalName,
                    "TYPE",
                    "Ljava/lang/Class;",
                )
            else -> MetadataLdc(type)
        }

    /**
     * 构造基础类型装箱指令。
     *
     * 引用类型、数组类型与 `void` 不需要装箱，会返回 `null`。
     *
     * @param type 栈顶值的 JVM 类型
     * @return 调用包装类型 `valueOf` 的指令；不需要装箱时返回 `null`
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun box(type: Type): MethodInsnNode? =
        when (type.sort) {
            Type.BOOLEAN, Type.CHAR, Type.BYTE, Type.SHORT, Type.INT, Type.FLOAT, Type.LONG, Type.DOUBLE -> {
                val wrap = getWrapper(type)
                MethodInsnNode(Opcodes.INVOKESTATIC, wrap.internalName, "valueOf", "(" + type.descriptor + ")" + wrap.descriptor, false)
            }
            else -> null
        }

    /**
     * 获取基础类型对应的包装类型。
     *
     * 非基础类型会原样返回，用于判断是否需要装箱或拆箱。
     *
     * @param type JVM 类型
     * @return 基础类型的包装类型，或原始引用类型
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun getWrapper(type: Type): Type =
        when (type.sort) {
            Type.BOOLEAN -> Type.getType("Ljava/lang/Boolean;")
            Type.CHAR -> Type.getType("Ljava/lang/Character;")
            Type.BYTE -> Type.getType("Ljava/lang/Byte;")
            Type.SHORT -> Type.getType("Ljava/lang/Short;")
            Type.INT -> Type.getType("Ljava/lang/Integer;")
            Type.FLOAT -> Type.getType("Ljava/lang/Float;")
            Type.LONG -> Type.getType("Ljava/lang/Long;")
            Type.DOUBLE -> Type.getType("Ljava/lang/Double;")
            Type.VOID -> Type.getType("Ljava/lang/Void;")
            else -> type
        }

    /**
     * 判断类型是否为 JVM 基础类型或 `void`。
     *
     * @param type JVM 类型
     * @return 需要包装类型承载时返回 `true`
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    fun isPrimitive(type: Type): Boolean = getWrapper(type) !== type

    /**
     * 构造拆箱或强制类型转换指令列表。
     *
     * 基础类型会先转换为对应包装类型再调用 `xxxValue()`；引用类型会生成 `CHECKCAST`；
     * `void` 会生成 `POP` 丢弃占位返回值。
     *
     * @param type 目标 JVM 类型
     * @return 可插入方法体的拆箱或转换指令列表
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun unbox(type: Type): InsnList {
        val name: String
        val il = InsnList()
        name =
            when (type.sort) {
                Type.BOOLEAN -> "booleanValue"
                Type.CHAR -> "charValue"
                Type.BYTE -> "byteValue"
                Type.SHORT -> "shortValue"
                Type.INT -> "intValue"
                Type.FLOAT -> "floatValue"
                Type.LONG -> "longValue"
                Type.DOUBLE -> "doubleValue"
                Type.VOID -> {
                    il.add(InsnNode(Opcodes.POP))
                    return il
                }
                else -> {
                    il.add(TypeInsnNode(Opcodes.CHECKCAST, type.internalName))
                    return il
                }
            }
        val o = getWrapper(type).internalName
        val s = "()" + type.descriptor
        il.add(TypeInsnNode(Opcodes.CHECKCAST, o))
        il.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, o, name, s))
        return il
    }

    /**
     * 构造从局部变量表加载指定类型值的指令。
     *
     * [type] 为 `void` 时没有可加载值，会抛出异常。
     *
     * @param type 局部变量的 JVM 类型
     * @param var 局部变量槽位索引
     * @return 对应的 `xLOAD` 指令
     * @throws IllegalArgumentException 当 [type] 为 `void` 时抛出
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun loadParam(
        type: Type,
        `var`: Int,
    ): VarInsnNode =
        when (type.sort) {
            Type.BOOLEAN, Type.CHAR, Type.BYTE, Type.SHORT, Type.INT -> VarInsnNode(Opcodes.ILOAD, `var`)
            Type.FLOAT -> VarInsnNode(Opcodes.FLOAD, `var`)
            Type.LONG -> VarInsnNode(Opcodes.LLOAD, `var`)
            Type.DOUBLE -> VarInsnNode(Opcodes.DLOAD, `var`)
            Type.VOID -> throw IllegalArgumentException("Can't load VOID type!")
            else -> VarInsnNode(Opcodes.ALOAD, `var`)
        }

    /**
     * 构造指定返回类型对应的 return 指令。
     *
     * @param type 方法返回 JVM 类型
     * @return 对应的 `xRETURN` 指令
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    @JvmStatic
    fun makeReturn(type: Type): InsnNode =
        when (type.sort) {
            Type.BOOLEAN, Type.CHAR, Type.BYTE, Type.SHORT, Type.INT ->
                InsnNode(
                    Opcodes.IRETURN,
                )
            Type.FLOAT -> InsnNode(Opcodes.FRETURN)
            Type.LONG -> InsnNode(Opcodes.LRETURN)
            Type.DOUBLE -> InsnNode(Opcodes.DRETURN)
            Type.VOID -> InsnNode(Opcodes.RETURN)
            else -> InsnNode(Opcodes.ARETURN)
        }

    /**
     * 判断复制方法体后是否需要改写返回指令。引用共享 ARETURN，是否收窄取决于描述符与类层级。
     * 向上转型保留原指令，避免 CHECKCAST 对包私有父类型引入额外的运行期访问检查。
     *
     * @param source 被复制方法的返回类型
     * @param target 目标方法的返回类型
     * @param hierarchy 目标转换使用的 classfile 继承关系
     * @return 需要适配或检查能否适配时返回 `true`
     */
    fun needsReturnAdaptation(source: Type, target: Type, hierarchy: ClassHierarchy): Boolean {
        if (source == target) return false
        if (source.sort < Type.ARRAY || target.sort < Type.ARRAY) return true
        if (target.internalName == "java/lang/Object") return false
        return source.internalName == "java/lang/Object" || !hierarchy.isAssignableFrom(target, source)
    }

    /**
     * 查找指定指令之后最近的真实字节码指令。
     *
     * 会跳过 label、line number、frame 等 `opcode < 0` 的伪节点。
     *
     * @param insn 起始指令（不包含自身）
     * @return 下一条真实指令；不存在时返回 `null`
     */
    @JvmStatic
    fun nextRealInstruction(insn: AbstractInsnNode): AbstractInsnNode? {
        var cursor = insn.next
        while (cursor != null && cursor.opcode < 0) {
            cursor = cursor.next
        }
        return cursor
    }

    /**
     * 查找指定指令之前最近的真实字节码指令。
     *
     * 会跳过 label、line number、frame 等 `opcode < 0` 的伪节点。
     *
     * @param insn 起始指令（不包含自身）
     * @return 上一条真实指令；不存在时返回 `null`
     */
    @JvmStatic
    fun previousRealInstruction(insn: AbstractInsnNode): AbstractInsnNode? {
        var cursor = insn.previous
        while (cursor != null && cursor.opcode < 0) {
            cursor = cursor.previous
        }
        return cursor
    }

    /**
     * 返回 [insn] 在本列表中的下标；节点不属于本列表时返回 -1。
     *
     * 复用 [InsnList] 的下标缓存，列表未被修改时为 O(1)。ASM 的 indexOf 不校验节点归属，
     * 因此用同一缓存中的节点身份拒绝外来或已移除的节点。
     *
     * @param insn 待查找的指令
     * @return 指令下标；不属于本列表时返回 -1
     */
    @JvmStatic
    fun InsnList.ownedIndexOf(insn: AbstractInsnNode): Int {
        val index = indexOf(insn)
        return if (index >= 0 && index < size() && get(index) === insn) index else -1
    }

    /**
     * 查找锚点处覆盖指定槽位的局部变量表记录。
     *
     * 作用域按 JVM 半开区间 `[start, end)` 判断；锚点、start 或 end 不属于 [method] 时不命中。
     *
     * @param method 目标方法
     * @param anchor 判断作用域使用的锚点指令
     * @param index JVM 局部变量槽位
     * @return 覆盖锚点的第一条局部变量记录；不存在时返回 `null`
     */
    @JvmStatic
    fun localVariableAt(
        method: MethodNode,
        anchor: AbstractInsnNode,
        index: Int,
    ): LocalVariableNode? {
        if (method.localVariables.isNullOrEmpty()) return null
        val insns = method.instructions
        val anchorIndex = insns.ownedIndexOf(anchor)
        if (anchorIndex < 0) {
            return null
        }
        return method.localVariables.firstOrNull { local ->
            if (local.index != index) return@firstOrNull false
            val startIndex = insns.ownedIndexOf(local.start)
            val endIndex = insns.ownedIndexOf(local.end)
            startIndex >= 0 && endIndex >= 0 && anchorIndex >= startIndex && anchorIndex < endIndex
        }
    }
}
