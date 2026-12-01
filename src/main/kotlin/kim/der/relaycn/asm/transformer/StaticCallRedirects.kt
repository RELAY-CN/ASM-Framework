package kim.der.relaycn.asm.transformer

import kim.der.relaycn.asm.api.annotation.RedirectStaticOwner
import org.objectweb.asm.*
import java.io.ByteArrayOutputStream
import java.lang.reflect.Modifier
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** 对 class、普通 JAR 和单个 DEX 应用相同的静态调用规则。没有命中时返回原数组。 */
class StaticCallRedirects(rule: Class<*>) {
    private val spec = requireNotNull(rule.getAnnotation(RedirectStaticOwner::class.java)) {
        "Missing @RedirectStaticOwner on ${rule.name}"
    }
    private val sources = spec.owners.toSet()
    internal val bridge = Type.getInternalName(spec.bridge.java)
    private val signatures = spec.bridge.java.declaredMethods.filter {
        Modifier.isPublic(it.modifiers) && Modifier.isStatic(it.modifiers)
    }.map { it.name + Type.getMethodDescriptor(it) }.toSet()

    init {
        require(sources.isNotEmpty() && sources.all { it.isNotBlank() && it.none { c -> c in ".;[" } })
        require(bridge !in sources && Modifier.isPublic(spec.bridge.java.modifiers) && !spec.bridge.java.isInterface) {
            "Bridge must be a distinct public class: $bridge"
        }
        require(signatures.isNotEmpty()) { "No public static bridge methods in $bridge" }
    }

    internal fun matches(owner: String, name: String, descriptor: String): Boolean =
        owner in sources && name + descriptor in signatures

    fun transform(input: ByteArray): ByteArray {
        require(input.size >= 4) { "Truncated bytecode input" }
        return when (input.take(4)) {
            listOf(0xca.toByte(), 0xfe.toByte(), 0xba.toByte(), 0xbe.toByte()) -> transformClass(input)
            listOf<Byte>(100, 101, 120, 10) -> DexStaticCalls.transform(input, this)
            listOf<Byte>(80, 75, 3, 4), listOf<Byte>(80, 75, 5, 6) -> transformJar(input)
            else -> throw IllegalArgumentException("Expected class, JAR or DEX")
        }
    }

    private fun transformClass(bytes: ByteArray): ByteArray {
        val reader = ClassReader(bytes)
        if (reader.className == bridge) return bytes
        val writer = ClassWriter(reader, 0)
        var changed = false
        reader.accept(object : ClassVisitor(Opcodes.ASM9, writer) {
            override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor =
                object : MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature, exceptions)) {
                    override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                        if (opcode == Opcodes.INVOKESTATIC && matches(owner, name, descriptor)) {
                            changed = true
                            super.visitMethodInsn(opcode, bridge, name, descriptor, false)
                        } else super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
                    }
                }
        }, 0)
        return if (changed) writer.toByteArray() else bytes
    }

    private fun transformJar(bytes: ByteArray): ByteArray {
        var changed = false
        var signed = false
        val result = ByteArrayOutputStream()
        ZipInputStream(bytes.inputStream()).use { input ->
            ZipOutputStream(result).use { out ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    val name = entry.name
                    if (signatureFile.matches(name)) signed = true
                    out.putNextEntry(ZipEntry(name).apply { time = entry.time })
                    if (name.endsWith(".class")) {
                        val original = input.readBytes()
                        val patched = transformClass(original)
                        if (patched !== original) changed = true
                        out.write(patched)
                    } else input.copyTo(out)
                    out.closeEntry()
                }
            }
        }
        require(!changed || !signed) { "Cannot patch signed JAR with existing signatures" }
        return if (changed) result.toByteArray() else bytes
    }

    private companion object {
        val signatureFile = Regex("META-INF/(?:[^/]+\\.(?:SF|RSA|DSA|EC)|SIG-[^/]+)", RegexOption.IGNORE_CASE)
    }
}
