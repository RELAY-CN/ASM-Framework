package kim.der.relaycn.asm.utils.transformer

import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.assertTrue

/** 检查已迁移边界的实际编译产物，防止后续修改重新引入反射成员扫描或类加载。 */
class ClassfileReflectionBoundaryTest {
    @Test
    fun migratedMetadataAndVerifierDoNotInvokeReflectionOrLoadClass() {
        val prefix = "kim/der/relaycn/asm/"
        val classes = listOf(
            "utils/transformer/ClassFileSource", "utils/transformer/ClassFileSource\$Companion",
            "utils/transformer/ClassHierarchy", "utils/transformer/ClassFileAnnotations",
            "utils/transformer/SafeClassWriter", "utils/transformer/SafeClassMethodReader",
            "injector/util/ParameterBindingValidator", "injector/util/ParameterBindingValidator\$BindingVerifier",
            "transformer/StaticCallRedirects", "transformer/StaticCallRedirects\$Companion",
        )
        val forbidden = classes.flatMap { name ->
            val node = ClassNode()
            requireNotNull(javaClass.classLoader.getResourceAsStream("$prefix$name.class")).use {
                ClassReader(it).accept(node, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
            }
            node.methods.flatMap { method ->
                method.instructions.filterIsInstance<MethodInsnNode>().filter { call ->
                    call.owner.startsWith("java/lang/reflect/") ||
                        call.owner == "java/lang/Class" ||
                        call.name in setOf("loadClass", "defineClass", "findClass")
                }.map { "$name.${method.name}${method.desc} -> ${it.owner}.${it.name}${it.desc}" }
            }
        }
        assertTrue(forbidden.isEmpty(), forbidden.joinToString("\n"))
    }
}
