package kim.der.relaycn.asm.transformer

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction35c
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction3rc
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction35c
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction3rc
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import com.android.tools.smali.dexlib2.rewriter.*
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool

/** 单独加载 DEX 实现，普通 class/JAR 调用方无需安装 dexlib2。 */
internal object DexStaticCalls {
    fun transform(bytes: ByteArray, rules: StaticCallRedirects): ByteArray {
        val dex = DexBackedDexFile(null, bytes)
        val bridge = "L${rules.bridge};"
        var changed = false
        val module = object : RewriterModule() {
            override fun getClassDefRewriter(rewriters: Rewriters): Rewriter<ClassDef> {
                val delegate = super.getClassDefRewriter(rewriters)
                return Rewriter { if (it.type == bridge) it else delegate.rewrite(it) }
            }

            override fun getInstructionRewriter(rewriters: Rewriters) = Rewriter<Instruction> { insn ->
                if (insn.opcode != Opcode.INVOKE_STATIC && insn.opcode != Opcode.INVOKE_STATIC_RANGE) return@Rewriter insn
                val method = (insn as ReferenceInstruction).reference as MethodReference
                val descriptor = method.parameterTypes.joinToString("", "(", ")") + method.returnType
                if (!rules.matches(method.definingClass.removePrefix("L").removeSuffix(";"), method.name, descriptor)) return@Rewriter insn
                val target = ImmutableMethodReference(bridge, method.name, method.parameterTypes, method.returnType)
                changed = true
                when (insn) {
                    is Instruction35c -> ImmutableInstruction35c(insn.opcode, insn.registerCount, insn.registerC,
                        insn.registerD, insn.registerE, insn.registerF, insn.registerG, target)
                    is Instruction3rc -> ImmutableInstruction3rc(insn.opcode, insn.startRegister, insn.registerCount, target)
                    else -> error("Unexpected DEX instruction format: ${insn.opcode}")
                }
            }
        }
        val store = MemoryDataStore()
        DexPool.writeTo(store, DexRewriter(module).dexFileRewriter.rewrite(dex))
        return if (changed) store.data else bytes
    }
}
