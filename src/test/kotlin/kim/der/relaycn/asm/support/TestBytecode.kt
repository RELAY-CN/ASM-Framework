/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.support

import org.junit.jupiter.api.Assertions.assertEquals
import org.objectweb.asm.ClassReader
import org.objectweb.asm.util.CheckClassAdapter
import java.io.PrintWriter
import java.io.StringWriter

/** 验证真实转换产物；先定义目标类，让 ASM 的类型解析也看到同一份字节码。 */
object TestBytecode {
    fun verifyAndLoad(bytes: ByteArray, parent: ClassLoader = TestBytecode::class.java.classLoader): Class<*> {
        val reader = ClassReader(bytes)
        val loader = object : ClassLoader(parent) {
            fun define(): Class<*> = defineClass(reader.className.replace('/', '.'), bytes, 0, bytes.size)
        }
        val type = loader.define()
        val diagnostics = StringWriter()
        CheckClassAdapter.verify(reader, loader, false, PrintWriter(diagnostics))
        assertEquals("", diagnostics.toString(), "ASM verifier: ${reader.className}")
        return type
    }
}
