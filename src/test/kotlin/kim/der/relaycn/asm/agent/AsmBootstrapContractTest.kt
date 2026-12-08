/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.agent

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.lang.instrument.Instrumentation
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.jar.JarFile
import kim.der.relaycn.asm.fixture.StandaloneAgentMain
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertEquals

/**
 * Agent 入口与文档契约测试。
 */
class AsmBootstrapContractTest {
    @Test
    fun failedInstallationCanRetryWithoutDuplicatingSuccessfulInstallation() {
        val failure = IllegalStateException("registration failed")
        var attempts = 0
        // 只模拟 Instrumentation 的失败边界；重复实际安装由下方子 JVM 覆盖。
        val instrumentation = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Instrumentation::class.java)) {
                _, method, arguments ->
            check(method.name == "addTransformer") { "Unexpected instrumentation call: ${method.name}" }
            assertEquals(true, arguments[1])
            attempts++
            if (attempts == 1) throw failure
            null
        } as Instrumentation
        assertSame(failure, assertFailsWith<IllegalStateException> { AsmBootstrap.premain(null, instrumentation) })
        AsmBootstrap.agentmain(null, instrumentation)
        AsmBootstrap.premain(null, instrumentation)
        AsmBootstrap.agentmain(null, instrumentation)
        assertEquals(2, attempts)
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 2])
    fun standaloneAgentTransformsWithoutRuntimeDependenciesOnApplicationClasspath(installations: Int, @TempDir temp: Path) {
        val executable = if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java"
        val java = Path.of(System.getProperty("java.home"), "bin", executable).toString()
        val agent = System.getProperty("asmFramework.agentJar")
        val classes = Path.of(StandaloneAgentMain::class.java.protectionDomain.codeSource.location.toURI()).toString()
        val log = temp.resolve("agent.log")
        val command = listOf(java, "-Xverify:all") + List(installations) { "-javaagent:$agent" } +
            listOf("-cp", classes, StandaloneAgentMain::class.java.name)
        val process = ProcessBuilder(command)
            .redirectErrorStream(true).redirectOutput(log.toFile()).start()
        try {
            assertThat(process.waitFor(30, TimeUnit.SECONDS)).`as`("Agent 子 JVM 应及时结束").isTrue()
            val output = Files.readString(log)
            assertThat(process.exitValue()).`as`(output).isZero()
            assertThat(output).contains("AGENT_TRANSFORM_OK")
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    @Test
    fun libraryAndAgentDoNotPublishNativeImageTestCapture() {
        for (property in listOf("asmFramework.mainJar", "asmFramework.agentJar")) {
            JarFile(System.getProperty(property)).use { jar ->
                assertThat(jar.entries().asSequence().map { it.name }.filter { it.startsWith("META-INF/native-image/") }.toList())
                    .`as`("$property 不应携带测试采集配置").isEmpty()
            }
        }
    }

    @Test
    @DisplayName("应暴露 JVM 标准 premain/agentmain 双参数入口")
    fun exposesStandardJvmAgentEntryPoints() {
        val methods = AsmBootstrap::class.java.methods.map { it.name to it.parameterTypes.toList() }

        assertThat(methods)
            .`as`("Then: 应提供 premain(String?, Instrumentation)")
            .contains("premain" to listOf(String::class.java, Instrumentation::class.java))
        assertThat(methods)
            .`as`("Then: 应提供 agentmain(String?, Instrumentation)")
            .contains("agentmain" to listOf(String::class.java, Instrumentation::class.java))
        assertThat(methods)
            .`as`("Then: 应保留兼容宿主直接调用的单参数 agentmain")
            .contains("agentmain" to listOf(Instrumentation::class.java))
    }

    @Test
    @DisplayName("公开文档与构建应声明 Agent Manifest 与标准入口")
    fun documentationAndBuildKeepAgentUsabilityAligned() {
        val overview = Files.readString(Path.of("docs", "getting-started.md"))
        val guide = Files.readString(Path.of("docs", "GUIDE.md"))
        val api = Files.readString(Path.of("docs", "API.md"))
        val build = Files.readString(Path.of("build.gradle.kts"))
        val bootstrap =
            Files.readString(
                Path.of("src", "main", "kotlin", "kim", "der", "relaycn", "asm", "agent", "AsmBootstrap.kt"),
            )

        assertThat(build)
            .`as`("Then: jar Manifest 应声明 Premain-Class / Agent-Class")
            .contains("\"Premain-Class\" to \"kim.der.relaycn.asm.agent.AsmBootstrap\"")
            .contains("\"Agent-Class\" to \"kim.der.relaycn.asm.agent.AsmBootstrap\"")
            .contains("\"Can-Retransform-Classes\" to \"true\"")
        assertThat(overview)
            .`as`("Then: 入门文档快速开始应提到 -javaagent")
            .contains("-javaagent:ASM-Framework-0.0.2-agent.jar")
            .contains("Premain-Class")
        assertThat(guide)
            .`as`("Then: GUIDE 应说明 Agent 挂载与注册时序")
            .contains("可选：以 Java Agent 挂载")
            .contains("premain(String?, Instrumentation)")
            .contains("目标类加载前")
        assertThat(api)
            .`as`("Then: API 应记录标准双参数入口")
            .contains("premain(agentArgs: String?, instrumentation: Instrumentation)")
            .contains("agentmain(agentArgs: String?, instrumentation: Instrumentation)")
            .contains("Can-Retransform-Classes: true")
        assertThat(bootstrap)
            .`as`("Then: AsmBootstrap KDoc 应说明标准入口与 Manifest")
            .contains("premain")
            .contains("Premain-Class")
            .contains("addTransformer(AsmBootstrap(), true)")
    }
}
