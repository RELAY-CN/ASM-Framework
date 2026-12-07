package kim.der.relaycn.asm.support

import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.data.MixinClass
import kim.der.relaycn.asm.data.MixinMethod
import kim.der.relaycn.asm.func.Find
import kim.der.relaycn.asm.utils.transformer.ClassFileSource
import kim.der.relaycn.asm.utils.transformer.ClassHierarchy
import org.objectweb.asm.Type
import java.util.IdentityHashMap

/** 仅供已编译测试夹具取 classfile；生产入口不接受 Class，也不以反射读取成员。 */
object TestMixins {
    private val sources = IdentityHashMap<ClassLoader?, ClassFileSource>()

    fun source(type: Class<*>): ClassFileSource = synchronized(sources) {
        sources.getOrPut(type.classLoader) { ClassFileSource.fromLoader(type.classLoader) }
    }

    fun bytes(type: Class<*>): ByteArray = requireNotNull(source(type).read(Type.getInternalName(type)))

    fun metadata(type: Class<*>): MixinClass = MixinClass.read(bytes(type), source(type))

    fun method(type: Class<*>, signature: String): MixinMethod =
        metadata(type).methods.single { it.name + it.descriptor == signature }

    fun hierarchy(type: Class<*>): ClassHierarchy = ClassHierarchy(source(type))

    fun register(type: Class<*>) = AsmRegistry.register(bytes(type), source(type))

    fun registerWithPathMatcher(type: Class<*>, pathMatcher: Find<String, Boolean>) =
        AsmRegistry.registerWithPathMatcher(bytes(type), source(type), pathMatcher)

    fun info(
        asmClass: Class<*>,
        targets: List<String>,
        pathMatcher: Find<String, Boolean>? = null,
        priority: Int = 1000,
        registrationOrder: Long = 0,
    ): AsmInfo = AsmInfo(metadata(asmClass), targets, pathMatcher, priority, registrationOrder)
}
