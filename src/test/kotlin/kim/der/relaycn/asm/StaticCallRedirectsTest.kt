package kim.der.relaycn.asm

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction3rc
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.*
import com.android.tools.smali.dexlib2.immutable.instruction.*
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import kim.der.relaycn.asm.api.annotation.RedirectStaticOwner
import kim.der.relaycn.asm.transformer.StaticCallRedirects
import kim.der.relaycn.asm.utils.transformer.ClassFileSource
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes.*
import org.objectweb.asm.Type
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.io.ByteArrayOutputStream
import java.util.zip.*

class StaticCallRedirectsTest {
    object Bridge {
        @JvmStatic fun clear(value: Int): Int = value
    }
    @RedirectStaticOwner("demo/GL", bridge = Bridge::class)
    class Rules
    private val source = ClassFileSource.fromLoader(javaClass.classLoader)
    private val redirect = StaticCallRedirects(requireNotNull(source.read(Type.getInternalName(Rules::class.java))), source)

    @Test
    fun dexRetainsRegistersAndUnmatchedOverload() {
        val call = ImmutableMethodReference("Ldemo/GL;", "clear", listOf("I"), "I")
        val other = ImmutableMethodReference("Ldemo/GL;", "clear", listOf("I"), "V")
        val body = ImmutableMethodImplementation(8, listOf(
            ImmutableInstruction11n(Opcode.CONST_4, 1, 0),
            ImmutableInstruction11n(Opcode.CONST_4, 7, 0),
            ImmutableInstruction35c(Opcode.INVOKE_STATIC, 1, 1, 0, 0, 0, 0, call),
            ImmutableInstruction3rc(Opcode.INVOKE_STATIC_RANGE, 7, 1, call),
            ImmutableInstruction3rc(Opcode.INVOKE_STATIC_RANGE, 7, 1, other),
            ImmutableInstruction10x(Opcode.RETURN_VOID),
        ), emptyList(), emptyList())
        val method = ImmutableMethod("LCaller;", "run", emptyList(), "V", ACC_PUBLIC or ACC_STATIC, emptySet(), emptySet(), body)
        val caller = ImmutableClassDef("LCaller;", ACC_PUBLIC, "Ljava/lang/Object;", emptyList(), null,
            emptySet(), emptyList(), listOf(method))
        val store = MemoryDataStore()
        DexPool.writeTo(store, ImmutableDexFile(Opcodes.forApi(28), listOf(caller)))
        val patched = redirect.transform(store.data)
        val calls = DexBackedDexFile(null, patched).classes.single().methods.single().implementation!!.instructions
            .filterIsInstance<ReferenceInstruction>()
        val owner = Type.getDescriptor(Bridge::class.java)
        assertEquals(listOf(owner, owner, "Ldemo/GL;"), calls.map { (it.reference as MethodReference).definingClass })
        assertEquals(7, (calls[1] as Instruction3rc).startRegister)
        assertEquals(1, (calls[1] as Instruction3rc).registerCount)
        assertSame(patched, redirect.transform(patched))
    }

    @Test
    fun jarRetainsResourceAndOverload() {
        val original = jar()
        val patched = redirect.transform(original)
        ZipInputStream(patched.inputStream()).use {
            assertEquals("Caller.class", it.nextEntry.name)
            val clazz = ClassNode()
            ClassReader(it.readBytes()).accept(clazz, 0)
            val calls = clazz.methods.single().instructions.filterIsInstance<MethodInsnNode>()
            assertEquals(listOf(Type.getInternalName(Bridge::class.java), "demo/GL"), calls.map { call -> call.owner })
            assertEquals("asset.txt", it.nextEntry.name)
            assertArrayEquals(byteArrayOf(42), it.readBytes())
        }
        assertSame(patched, redirect.transform(patched))
    }

    @Test
    fun signedJarMustRemainByteIdentical() {
        assertThrows(IllegalArgumentException::class.java) { redirect.transform(jar(signed = true)) }
        val untouched = jar(signed = true, owner = "other/GL")
        assertSame(untouched, redirect.transform(untouched))
    }

    private fun jar(signed: Boolean = false, owner: String = "demo/GL"): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(V1_8, ACC_PUBLIC, "Caller", null, "java/lang/Object", null)
        writer.visitMethod(ACC_STATIC, "run", "()V", null, null).apply {
            visitCode()
            visitInsn(ICONST_0)
            visitMethodInsn(INVOKESTATIC, owner, "clear", "(I)I", false)
            visitMethodInsn(INVOKESTATIC, owner, "clear", "(I)V", false)
            visitInsn(RETURN)
            visitMaxs(1, 0)
            visitEnd()
        }
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use {
            it.putNextEntry(ZipEntry("Caller.class"))
            it.write(writer.toByteArray())
            it.putNextEntry(ZipEntry("asset.txt"))
            it.write(42)
            if (signed) it.putNextEntry(ZipEntry("META-INF/TEST.SF"))
        }
        return buffer.toByteArray()
    }
}
