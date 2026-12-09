package kim.der.relaycn.asm.data

import kim.der.relaycn.asm.support.TestMixins
import kim.der.relaycn.asm.utils.transformer.InstructionUtil.ownedIndexOf
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.MethodNode
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 缓存方法节点的复制边界：副本隔离、标签归属、找不到方法与并发复制。 */
class MixinClassCopyEdgeTest {
    private val mixin = TestMixins.metadata(CopyFixture::class.java)

    @Test
    fun mutatingACopyDoesNotLeakIntoLaterCopies() {
        val first = copy()
        val originalSize = first.instructions.size()
        first.instructions.add(InsnNode(Opcodes.NOP))
        first.tryCatchBlocks.clear()
        first.localVariables?.clear()

        val second = copy()
        assertEquals(originalSize, second.instructions.size())
        assertTrue(second.tryCatchBlocks.isNotEmpty(), "夹具必须包含 try/catch")
        assertTrue(labels(first).none { it in labels(second) }, "两个副本不能共用 LabelNode")
    }

    @Test
    fun everyLabelReferenceStaysInsideItsOwnCopy() {
        assertOwnsAllLabels(copy())
    }

    @Test
    fun unknownNameOrDescriptorReturnsNull() {
        assertNull(mixin.copyMethodNode("branchy", "(J)I"))
        assertNull(mixin.copyMethodNode("missing", DESCRIPTOR))
    }

    @Test
    fun concurrentCopiesAreCompleteAndIndependent() {
        val expectedSize = copy().instructions.size()
        val failures = ConcurrentLinkedQueue<Throwable>()
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(8) {
                pool.execute {
                    repeat(200) {
                        try {
                            val node = copy()
                            check(node.instructions.size() == expectedSize) { "size ${node.instructions.size()}" }
                            assertOwnsAllLabels(node)
                        } catch (failure: Throwable) {
                            failures += failure
                        }
                    }
                }
            }
        } finally {
            pool.shutdown()
            assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS))
        }
        assertTrue(failures.isEmpty(), failures.take(3).joinToString())
    }

    private fun copy(): MethodNode = assertNotNull(mixin.copyMethodNode("branchy", DESCRIPTOR))

    private fun labels(node: MethodNode): Set<LabelNode> =
        Collections.newSetFromMap(IdentityHashMap<LabelNode, Boolean>()).apply {
            node.instructions.forEach { if (it is LabelNode) add(it) }
        }

    private fun assertOwnsAllLabels(node: MethodNode) {
        val insns = node.instructions
        node.instructions.filterIsInstance<JumpInsnNode>().forEach {
            check(insns.ownedIndexOf(it.label) >= 0) { "jump label outside copy" }
        }
        node.tryCatchBlocks.forEach {
            check(insns.ownedIndexOf(it.start) >= 0 && insns.ownedIndexOf(it.end) >= 0 && insns.ownedIndexOf(it.handler) >= 0) {
                "try/catch label outside copy"
            }
        }
        node.localVariables.orEmpty().forEach {
            check(insns.ownedIndexOf(it.start) >= 0 && insns.ownedIndexOf(it.end) >= 0) { "local ${it.name} label outside copy" }
        }
    }

    /** 带循环、跳转、try/catch 与局部变量表的复制夹具。 */
    class CopyFixture {
        fun branchy(limit: Int): Int {
            var total = 0
            for (i in 0 until limit) {
                total += try {
                    10 / (i - 3)
                } catch (failure: ArithmeticException) {
                    -1
                }
            }
            return total
        }
    }

    private companion object {
        const val DESCRIPTOR = "(I)I"
    }
}
