package kim.der.relaycn.asm.injector.util

import kim.der.relaycn.asm.api.annotation.Operation
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.ClassNode

/** 让 JVM 按目标类的权限链接操作，并在调用点复用不可变 Operation。 */
internal object OperationLinker {
    /**
     * 追加由目标类访问权限解析的 Operation 调用点。
     *
     * @param il 被原地追加 invokedynamic 指令的指令表
     * @param handle 引导方法应链接的原始操作句柄
     * @param targetClass 所属类；提供时将低于 Java 7 的 classfile 版本提升至 Java 7
     */
    fun append(il: InsnList, handle: Handle, targetClass: ClassNode? = null) {
        // invokedynamic/MethodHandle 常量要求 class 版本至少为 Java 7；运行环境已要求 Java 11。
        if (targetClass != null && (targetClass.version and 0xffff) < Opcodes.V1_7) {
            targetClass.version = Opcodes.V1_7
        }
        val owner = "kim/der/relaycn/asm/api/annotation/Operation"
        il.add(InvokeDynamicInsnNode(
            "original", "()L$owner;",
            Handle(Opcodes.H_INVOKESTATIC, owner, "bootstrap",
                "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;" +
                    "Ljava/lang/invoke/MethodHandle;)Ljava/lang/invoke/CallSite;", false),
            handle,
        ))
    }
}
