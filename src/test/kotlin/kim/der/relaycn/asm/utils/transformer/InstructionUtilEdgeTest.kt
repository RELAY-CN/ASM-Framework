package kim.der.relaycn.asm.utils.transformer

import kim.der.relaycn.asm.utils.transformer.InstructionUtil.localVariableAt
import kim.der.relaycn.asm.utils.transformer.InstructionUtil.nextRealInstruction
import kim.der.relaycn.asm.utils.transformer.InstructionUtil.ownedIndexOf
import kim.der.relaycn.asm.utils.transformer.InstructionUtil.previousRealInstruction
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.LineNumberNode
import org.objectweb.asm.tree.LocalVariableNode
import org.objectweb.asm.tree.MethodNode
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/** 下标缓存与作用域判断的边界：外来节点、已移除节点、半开区间与修改后的缓存失效。 */
class InstructionUtilEdgeTest {
    @Test
    fun ownedIndexOfRejectsForeignAndRemovedNodes() {
        val first = InsnNode(Opcodes.NOP)
        val second = InsnNode(Opcodes.NOP)
        val list = InsnList().apply { add(first); add(second) }
        val foreign = InsnNode(Opcodes.NOP)
        val other = InsnList().apply { add(InsnNode(Opcodes.NOP)); add(foreign) }

        // 先让外来节点在另一列表中取得下标 1，确认不会被误认为本列表的第 1 条。
        assertEquals(1, other.ownedIndexOf(foreign))
        assertEquals(-1, list.ownedIndexOf(foreign))
        assertEquals(1, list.ownedIndexOf(second))

        list.remove(first)
        assertEquals(0, list.ownedIndexOf(second))
        assertEquals(-1, list.ownedIndexOf(first))
    }

    @Test
    fun localScopeIsHalfOpenAndFollowsLaterEdits() {
        val start = LabelNode()
        val end = LabelNode()
        val inside = InsnNode(Opcodes.NOP)
        val after = InsnNode(Opcodes.RETURN)
        val method = method(start, inside, end, after)
        val local = LocalVariableNode("x", "I", null, start, end, 1)
        method.localVariables.add(local)

        assertSame(local, localVariableAt(method, start, 1))
        assertSame(local, localVariableAt(method, inside, 1))
        assertNull(localVariableAt(method, end, 1), "作用域结束标签不属于变量范围")
        assertNull(localVariableAt(method, after, 1))
        assertNull(localVariableAt(method, inside, 2), "槽位不同不能命中")

        // 缓存建立后再修改列表，必须按新下标判断。
        val movedOut = InsnNode(Opcodes.NOP)
        method.instructions.insert(end, movedOut)
        method.instructions.insertBefore(inside, InsnNode(Opcodes.NOP))
        assertNull(localVariableAt(method, movedOut, 1))
        assertSame(local, localVariableAt(method, inside, 1))
    }

    @Test
    fun foreignAnchorOrDanglingScopeLabelsNeverMatch() {
        val start = LabelNode()
        val inside = InsnNode(Opcodes.NOP)
        val method = method(start, inside, InsnNode(Opcodes.RETURN))
        // end 标签不在方法中：作用域无效，不能当作“到方法末尾”。
        method.localVariables.add(LocalVariableNode("dangling", "I", null, start, LabelNode(), 1))

        assertNull(localVariableAt(method, inside, 1))
        assertNull(localVariableAt(method, InsnNode(Opcodes.NOP), 1), "外来锚点不能命中")
    }

    @Test
    fun realInstructionNavigationSkipsPseudoNodesAndStopsAtEdges() {
        val head = LabelNode()
        val nop = InsnNode(Opcodes.NOP)
        val tail = LabelNode()
        InsnList().apply {
            add(head)
            add(LineNumberNode(1, head))
            add(nop)
            add(tail)
        }

        assertSame(nop, nextRealInstruction(head))
        assertSame(nop, previousRealInstruction(tail))
        assertNull(nextRealInstruction(nop), "之后只有伪指令")
        assertNull(previousRealInstruction(nop), "之前只有伪指令")
    }

    private fun method(vararg nodes: org.objectweb.asm.tree.AbstractInsnNode): MethodNode =
        MethodNode(Opcodes.ACC_STATIC, "m", "()V", null, null).apply { nodes.forEach(instructions::add) }
}
