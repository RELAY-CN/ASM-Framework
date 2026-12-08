package kim.der.relaycn.asm.transformer

import kim.der.relaycn.asm.utils.transformer.ClassFileAnnotations
import kim.der.relaycn.asm.utils.transformer.ClassFileSource
import org.objectweb.asm.*
import org.objectweb.asm.tree.ClassNode
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 对 class、普通 JAR 和单个 DEX 应用相同的静态调用规则。没有命中时返回原数组。
 *
 * 规则、注解定义和桥接成员都从 classfile 读取，签名中不可加载的类型不会被解析为 Class。
 * 桥接类仍须在改写后程序运行时可见；本入口不加载或初始化它。
 *
 * @param rule 带有 RedirectStaticOwner 的规则 classfile
 * @param source 包含注解定义和 bridge 的字节码来源
 * @throws IllegalArgumentException 规则注解缺失或重复，或桥接类与方法不满足公开静态调用要求
 * @throws IllegalStateException 无法从 source 读取桥接类
 */
class StaticCallRedirects(rule: ByteArray, source: ClassFileSource) {
    private val sources: Set<String>
    internal val bridge: String
    private val signatures: Set<String>

    init {
        val ruleNode = readMetadata(rule)
        val annotation = (ruleNode.visibleAnnotations.orEmpty() + ruleNode.invisibleAnnotations.orEmpty())
            .singleOrNull { it.desc == REDIRECT_DESCRIPTOR }
        requireNotNull(annotation) { "Missing or duplicate @RedirectStaticOwner on ${ruleNode.name}" }
        val spec = ClassFileAnnotations(source).read(annotation)
        @Suppress("UNCHECKED_CAST")
        sources = (spec["owners"] as List<String>).toSet()
        val bridgeType = spec["bridge"] as Type
        require(bridgeType.sort == Type.OBJECT) { "Bridge must be a class: $bridgeType" }
        bridge = bridgeType.internalName
        val bridgeBytes = source.read(bridge) ?: error("Missing bridge classfile: $bridge")
        val bridgeNode = readMetadata(bridgeBytes)
        require(bridgeNode.name == bridge) { "Classfile name mismatch for bridge $bridge" }
        require(sources.isNotEmpty() && sources.all { it.isNotBlank() && it.none { c -> c in ".;[" } })
        require(bridge !in sources && bridgeNode.access and Opcodes.ACC_PUBLIC != 0 && bridgeNode.access and Opcodes.ACC_INTERFACE == 0) {
            "Bridge must be a distinct public class: $bridge"
        }
        signatures = bridgeNode.methods.filter {
            !it.name.startsWith("<") && it.access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC) ==
                (Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC)
        }.map { it.name + it.desc }.toSet()
        require(signatures.isNotEmpty()) { "No public static bridge methods in $bridge" }
    }

    internal fun matches(owner: String, name: String, descriptor: String): Boolean =
        owner in sources && name + descriptor in signatures

    /**
     * 按文件魔数选择 class、JAR 或单个 DEX 的静态调用重定向。
     *
     * 跳过桥接类自身，避免桥接实现再次重定向。签名 JAR 只有实际命中改写时才被拒绝；
     * 输入数组不会被原地修改，未命中时保留对象身份。解析或 ZIP 读写错误向上传递。
     *
     * @param input 完整文件字节；ZIP 容器只转换其中的 class 条目，DEX 须以独立文件输入
     * @return 改写后的文件字节；没有命中时返回 input 本身
     * @throws IllegalArgumentException 输入不足四字节、格式不支持，或需改写的 JAR 含签名文件
     */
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
        // 仅在内容确实变化时拒绝签名，避免把无改动的透传也判为签名破坏。
        require(!changed || !signed) { "Cannot patch signed JAR with existing signatures" }
        return if (changed) result.toByteArray() else bytes
    }

    private companion object {
        const val REDIRECT_DESCRIPTOR = "Lkim/der/relaycn/asm/api/annotation/RedirectStaticOwner;"
        val signatureFile = Regex("META-INF/(?:[^/]+\\.(?:SF|RSA|DSA|EC)|SIG-[^/]+)", RegexOption.IGNORE_CASE)

        fun readMetadata(bytes: ByteArray): ClassNode = ClassNode().also {
            ClassReader(bytes).accept(it, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        }
    }
}
