package kim.der.relaycn.asm.utils.transformer

import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import kim.der.relaycn.asm.AsmRegistry
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import java.io.File
import kotlin.test.assertTrue

/** 自动检查全部生产编译产物，新注入器和生成的 lambda 也必须守住转换期边界。 */
class ClassfileReflectionBoundaryTest {
    @Test
    fun metadataPipelineAvoidsReflectionExceptExplicitLoadedClassResourceEntry() {
        val prefix = "kim/der/relaycn/asm/"
        val root = File(AsmRegistry::class.java.protectionDomain.codeSource.location.toURI())
        val classes = root.resolve(prefix).walkTopDown().filter { it.extension == "class" }.toList()
        assertTrue(classes.any { it.name == "MixinClass.class" }, "必须扫描到本次构建的生产产物")
        val runtimeOnly = listOf("api/annotation/Operation", "injector/impl/DefaultReturnValueProvider")
        val forbidden = classes.flatMap { file ->
            val name = file.relativeTo(root).invariantSeparatorsPath.removeSuffix(".class")
            // 这两类由转换后的代码在运行期调用；转换器只能生成对它们的调用，不能执行它们。
            if (runtimeOnly.any { name == prefix + it || name.startsWith(prefix + it + "\$") }) {
                return@flatMap emptyList()
            }
            val node = ClassNode()
            ClassReader(file.readBytes()).accept(node, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
            node.methods.flatMap { method ->
                method.instructions.flatMap { instruction ->
                    when (instruction) {
                        is MethodInsnNode -> {
                            // 只允许便捷入口的两个 getter；不豁免整个类，也不放行方法句柄绕过边界。
                            val nameGetter = name == prefix + "data/MixinClass\$Companion" &&
                                method.name == "read" && method.desc == "(Ljava/lang/Class;Z)L${prefix}data/MixinClass;" &&
                                instruction.name == "getName" && instruction.desc == "()Ljava/lang/String;"
                            val loaderGetter = name == prefix + "data/MixinClass\$Companion\$classSources\$1" &&
                                method.name == "computeValue" && method.desc == "(Ljava/lang/Class;)L${prefix}utils/transformer/ClassFileSource;" &&
                                instruction.name == "getClassLoader" && instruction.desc == "()Ljava/lang/ClassLoader;"
                            // retransform 入口由宿主在转换期之外调用，只读取 Instrumentation 给出的已加载类的名称与加载器。
                            val retransformGetter = name == prefix + "agent/AsmBootstrap\$Companion" &&
                                method.name.startsWith("retransformLoaded") &&
                                ((instruction.name == "getName" && instruction.desc == "()Ljava/lang/String;") ||
                                    (instruction.name == "getClassLoader" && instruction.desc == "()Ljava/lang/ClassLoader;"))
                            val allowedEntry = instruction.owner == "java/lang/Class" &&
                                instruction.opcode == Opcodes.INVOKEVIRTUAL && (nameGetter || loaderGetter || retransformGetter)
                            if (allowedEntry) emptyList() else listOf(Triple(instruction.owner, instruction.name, instruction.desc))
                        }
                        is InvokeDynamicInsnNode -> instruction.bsmArgs.filterIsInstance<Handle>()
                            .map { Triple(it.owner, it.name, it.desc) }
                        is LdcInsnNode -> (instruction.cst as? Handle)?.let { listOf(Triple(it.owner, it.name, it.desc)) }.orEmpty()
                        else -> emptyList()
                    }
                }.filter { (owner, called, desc) ->
                    val diagnostic = name == prefix + "AsmScanner" && owner == "java/lang/Class" && called == "getName"
                    !diagnostic && (owner.startsWith("java/lang/reflect/") || owner == "java/lang/Class" ||
                        called in setOf("loadClass", "defineClass", "findClass") ||
                        (owner == "org/objectweb/asm/Type" && "Ljava/lang/Class;" in desc))
                }.map { (owner, called, desc) -> "$name.${method.name}${method.desc} -> $owner.$called$desc" }
            }
        }
        assertTrue(forbidden.isEmpty(), forbidden.joinToString("\n"))
    }
}
