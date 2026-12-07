/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.ResolvedArtifact
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.attributes.Attribute
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestResult
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.language.jvm.tasks.ProcessResources
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

plugins {
    id("org.jetbrains.kotlin.jvm") version "2.4.21"
    id("java-library")
    jacoco
    id("maven-publish")
    id("com.vanniktech.maven.publish.base") version "0.37.0"
    id("org.jetbrains.dokka") version "2.3.0"
}

group = "kim.der.relay-cn"
val gitExecutable = providers.gradleProperty("gitExecutable").getOrElse("git")
val buildGitCommit =
    providers
        .exec {
            commandLine(gitExecutable, "rev-parse", "--short", "HEAD")
        }.standardOutput.asText
        .map(String::trim)
        .get()
version = providers.gradleProperty("releaseVersion").getOrElse("0.0.2")

repositories {
    mavenCentral()
    google { content { includeGroup("com.android.tools.smali") } }
}

dependencies {
    // 公共 API 暴露 ClassNode 等 ASM 类型，下游编译时必须可见。
    api("org.ow2.asm:asm-tree:9.11.1")
    implementation("org.ow2.asm:asm-commons:9.11.1")
    implementation("org.ow2.asm:asm-util:9.11.1")
    val dexlib = "com.android.tools.smali:smali-dexlib2:3.0.9"
    compileOnly(dexlib)
    testImplementation(dexlib)

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.14.5")
    testImplementation("org.assertj:assertj-core:3.27.7")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
        freeCompilerArgs.add("-Xjdk-release=11")
    }
}

java {
    withSourcesJar()
}

// Kotlin API 文档由 Dokka 生成，避免发布只有 Java 类型的空文档包。
val dokkaJavadocJar = tasks.register<Jar>("dokkaJavadocJar") {
    archiveClassifier.set("javadoc")
    from(tasks.named("dokkaGeneratePublicationHtml"))
}

// 夹具先在 build 中编译，避免编译器清理输出时删除同目录源码；再仅复制 class 到源码目录。
val mixinFixtures = sourceSets.create("mixinFixtures") {
    java.setSrcDirs(listOf("src/test/resources/test/java"))
    resources.setSrcDirs(emptyList<String>())
}
kotlin.sourceSets.getByName("mixinFixtures").kotlin.setSrcDirs(listOf("src/test/resources/test/kotlin"))
tasks.named<KotlinJvmCompile>("compileMixinFixturesKotlin") {
    source(mixinFixtures.java.srcDirs)
}
dependencies {
    testImplementation(mixinFixtures.output)
}
val prepareMixinFixtures = tasks.register("prepareMixinFixtures") {
    dependsOn(mixinFixtures.classesTaskName)
    inputs.files(mixinFixtures.output.classesDirs)
    outputs.files(provider {
        listOf("java", "kotlin").flatMap { language ->
            fileTree("build/classes/$language/mixinFixtures") { include("**/*.class") }.files.map { compiled ->
                file("src/test/resources/test/$language").resolve(
                    compiled.relativeTo(file("build/classes/$language/mixinFixtures")),
                )
            }
        }
    })
    doLast {
        for (language in listOf("java", "kotlin")) {
            copy {
                from(layout.buildDirectory.dir("classes/$language/mixinFixtures"))
                include("**/*.class")
                into(layout.projectDirectory.dir("src/test/resources/test/$language"))
            }
        }
    }
}
tasks.named("processTestResources") { dependsOn(prepareMixinFixtures) }
tasks.named<JavaCompile>(mixinFixtures.compileJavaTaskName) { options.isDebug = true }

configureGradleRes()

tasks.withType<JavaCompile> {
    // --release 同时限制可用 JDK API，避免在新 JDK 上误引入 Java 11 不存在的方法。
    options.release.set(11)
    options.encoding = "UTF-8"
}

tasks.jar {
    manifest {
        attributes(
            mapOf(
                "Premain-Class" to "kim.der.relaycn.asm.agent.AsmBootstrap",
                "Agent-Class" to "kim.der.relaycn.asm.agent.AsmBootstrap",
                "Can-Redefine-Classes" to "true",
                "Can-Retransform-Classes" to "true",
            ),
        )
    }
}

val mainJar = tasks.named<Jar>("jar")

// 普通库保持依赖声明；独立 agent 额外携带完整运行时，避免宿主提前提供 Kotlin/ASM。
val agentJar = tasks.register<Jar>("agentJar") {
    archiveClassifier.set("agent")
    dependsOn(mainJar)
    manifest.from(mainJar.get().manifest)
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(mainJar.map { zipTree(it.archiveFile.get().asFile) })
    from(configurations.runtimeClasspath.map { files -> files.map { zipTree(it) } })
    exclude("META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA", "META-INF/INDEX.LIST")
    exclude("module-info.class", "META-INF/versions/**/module-info.class")
}
tasks.assemble { dependsOn(agentJar) }

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
    val testTaskPath = path
    // 只汇总真正执行的根测试套件；UP-TO-DATE 不伪装成重新执行测试。
    addTestListener(object : TestListener {
        override fun beforeSuite(suite: TestDescriptor) = Unit
        override fun beforeTest(testDescriptor: TestDescriptor) = Unit
        override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) = Unit
        override fun afterSuite(suite: TestDescriptor, result: TestResult) {
            if (suite.parent == null) {
                println("Test summary [$testTaskPath]: ${result.resultType}; " +
                    "total=${result.testCount}, passed=${result.successfulTestCount}, " +
                    "failed=${result.failedTestCount}, skipped=${result.skippedTestCount}")
            }
        }
    })
    jvmArgs("-Xverify:all")
    dependsOn(mainJar, agentJar)
    inputs.file(mainJar.flatMap { it.archiveFile }).withPropertyName("mainJar")
    inputs.file(agentJar.flatMap { it.archiveFile }).withPropertyName("agentJar")
    providers.gradleProperty("testJavaVersion").orNull?.let { version ->
        javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(version)) })
    }
    doFirst {
        systemProperty("asmFramework.gitExecutable", gitExecutable)
        systemProperty("asmFramework.mainJar", mainJar.get().archiveFile.get().asFile.absolutePath)
        systemProperty("asmFramework.agentJar", agentJar.get().archiveFile.get().asFile.absolutePath)
    }
}

jacoco {
    toolVersion = "0.8.16"
}

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    // 保留 main 的完整类分母，另外提供 Kotlin 源码以支持 HTML 行定位。
    sourceDirectories.from(kotlin.sourceSets.named("main").map { it.kotlin.srcDirs })
    reports {
        html.required.set(true)
        xml.required.set(true)
    }
}

// 采集是显式开发任务，输出只写 build；旧版采集留下的主资源也不能进入发布产物。
tasks.named<ProcessResources>("processResources") { exclude("META-INF/native-image/**") }
tasks.named<Jar>("sourcesJar") { exclude("META-INF/native-image/**") }
tasks.register<Test>("collectNativeImageConfig") {
    // 原生镜像采集单独运行，不把覆盖率探针写入采集配置。
    extensions.configure<JacocoTaskExtension> { isEnabled = false }
    group = "verification"
    description = "使用 GraalVM 运行测试并采集配置到 build/native-image-agent（不自动发布）"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    val agentOutput = layout.buildDirectory.dir("native-image-agent/collected")
    outputs.dir(agentOutput)
    outputs.upToDateWhen { false }
    doFirst {
        val output = agentOutput.get().asFile
        // 每次采集重新生成，避免已删除的测试类残留在配置中。
        delete(output)
        output.mkdirs()
        jvmArgs("-agentlib:native-image-agent=config-output-dir=${output.absolutePath}")
    }
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            groupId = project.group.toString()
            artifactId = project.name
            version = project.version.toString()

            from(project.components.getByName("java"))
            artifact(dokkaJavadocJar)
            artifact(agentJar)

            pom {
                scm {
                    url.set("https://github.com/RELAY-CN/ASM-Framework")
                    connection.set("scm:git:https://github.com/RELAY-CN/ASM-Framework.git")
                    developerConnection.set("scm:git:ssh://git@github.com/RELAY-CN/ASM-Framework.git")
                }

                licenses {
                    license {
                        name.set("Apache License, Version 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                    }
                }

                developers {
                    developer {
                        id.set("ASM-Framework")
                        name.set("Dr (RELAY-CN Technologies)")
                        email.set("dr@der.kim")
                    }
                }
            }

            pom.withXml {
                val root = asNode()
                root.appendNode("description", "ASM-Framework")
                root.appendNode("name", project.name)
                root.appendNode("url", "https://github.com/RELAY-CN/ASM-Framework")
            }
        }
    }

}

// Central Portal 使用专用部署 API，不能把旧 Nexus base URL 拼接成上传地址。
mavenPublishing {
    publishToMavenCentral(automaticRelease = false)
    if (!providers.gradleProperty("unsignedLocal").isPresent) signAllPublications()
}

// 显式指定本机密钥时交由 GPG agent 签名，私钥无需导出到 Gradle 配置。
if (providers.gradleProperty("signing.gnupg.keyName").isPresent) {
    extensions.configure<org.gradle.plugins.signing.SigningExtension> {
        useGpgCmd()
    }
}

/**
 * 生成可供下游运行时读取的构建资源，并只在 JAR 阶段注入兼容路径。
 *
 * FileList 依赖 classes，因此不能把 generated-resources 反向挂到 processResources，
 * 否则会形成 `processResources -> generateGradleRes -> classes -> processResources` 任务环。
 */
fun Project.configureGradleRes() {
    val generatedDirectory = layout.buildDirectory.dir("generated-resources/gradleRes/$name")
    val compileClasspath = configurations.getByName("compileClasspath")
    val compileOnly = configurations.getByName("compileOnly")
    val runtimeClasspath = configurations.getByName("runtimeClasspath")
    val mainOutput = extensions.getByType(JavaPluginExtension::class.java).sourceSets.getByName("main").output
    val dependencyLines =
        providers.provider {
            resolveGradleResDependencyLines(compileClasspath, compileOnly, runtimeClasspath)
        }
    val implementationLines = dependencyLines.map { it.first }
    val compileOnlyLines = dependencyLines.map { it.second }
    val gitCommitHash = buildGitCommit
    val fileListFile = generatedDirectory.get().file("FileList.txt").asFile
    val compileOnlyFile = generatedDirectory.get().file("compileOnly.txt").asFile
    val implementationFile = generatedDirectory.get().file("implementation.txt").asFile
    val gitCommitHashFile = generatedDirectory.get().file("GitCommitHash.txt").asFile
    val buildDirectory = layout.buildDirectory.get().asFile
    val fileListRoots =
        listOf(
            File(buildDirectory, "classes/kotlin/main") to "kotlin/main",
            File(buildDirectory, "classes/java/main") to "java/main",
            File(buildDirectory, "resources/main") to "main",
        )

    val generateGradleRes =
        tasks.register("generateGradleRes") {
            group = "build"
            description = "生成 gradleRes 四件套到 build/generated-resources"
            dependsOn(tasks.named("classes"))

            inputs.property("formatVersion", 1)
            inputs.property("gitCommitHash", gitCommitHash)
            inputs.property("implementationDependencies", implementationLines)
            inputs.property("compileOnlyDependencies", compileOnlyLines)
            inputs.files(mainOutput).withPathSensitivity(PathSensitivity.RELATIVE)
            inputs.files(compileClasspath).withPathSensitivity(PathSensitivity.NONE)
            inputs.files(runtimeClasspath).withPathSensitivity(PathSensitivity.NONE)
            outputs.files(fileListFile, compileOnlyFile, implementationFile, gitCommitHashFile)

            doLast {
                val fileList =
                    fileListRoots
                        .flatMap { (root, prefix) ->
                            if (!root.isDirectory) {
                                emptyList()
                            } else {
                                root.walkTopDown()
                                    .filter(File::isFile)
                                    .map { file -> "$prefix/${file.relativeTo(root).invariantSeparatorsPath}" }
                                    .toList()
                            }
                        }.sorted()
                        .joinToString("\n")
                val contents =
                    mapOf(
                        fileListFile to fileList,
                        compileOnlyFile to compileOnlyLines.get().joinToString("\n"),
                        implementationFile to implementationLines.get().joinToString("\n"),
                        gitCommitHashFile to gitCommitHash,
                    )

                contents.forEach { (file, content) ->
                    file.parentFile.mkdirs()
                    if (!file.isFile || file.readText(Charsets.UTF_8) != content) {
                        file.writeText(content, Charsets.UTF_8)
                    }
                }
            }
        }

    // 迁移期忽略源树遗留副本，避免旧 Git hash 与 generated 四件套同时进入 JAR。
    tasks.named<ProcessResources>("processResources") {
        exclude("gradleRes/**")
    }

    tasks.named<Jar>("jar") {
        dependsOn(generateGradleRes)
        from(generatedDirectory) {
            include("FileList.txt", "compileOnly.txt", "implementation.txt", "GitCommitHash.txt")
            into("gradleRes/${project.name}")
        }
    }
}

private fun Project.resolveGradleResDependencyLines(
    compileClasspath: Configuration,
    compileOnly: Configuration,
    runtimeClasspath: Configuration,
): Pair<List<String>, List<String>> {
    val compileOnlyArtifacts: Set<List<String?>> =
        compileOnly.allDependencies
            .flatMap { dependency ->
                val detachedConfiguration = configurations.detachedConfiguration(dependency)
                compileClasspath.attributes.keySet().forEach { attribute ->
                    @Suppress("UNCHECKED_CAST")
                    val typedAttribute = attribute as Attribute<Any>
                    compileClasspath.attributes.getAttribute(typedAttribute)?.let { value ->
                        detachedConfiguration.attributes.attribute(typedAttribute, value)
                    }
                }
                detachedConfiguration.resolvedConfiguration
                    .resolvedArtifacts
                    .map(ResolvedArtifact::gradleResKey)
            }.toSet()
    val runtimeArtifacts =
        runtimeClasspath.resolvedConfiguration.resolvedArtifacts
            .map(ResolvedArtifact::gradleResKey)
            .toSet()
    val classified: List<Pair<Boolean, String>> =
        compileClasspath.resolvedConfiguration.resolvedArtifacts.map { artifact: ResolvedArtifact ->
            val dependencyKind =
                if (artifact.id.componentIdentifier is ProjectComponentIdentifier) "project" else artifact.type
            val id = artifact.moduleVersion.id
            val line = "$dependencyKind:${id.group}:${id.name}:${id.version}:${artifact.classifier}"
            val key = artifact.gradleResKey()
            (key in compileOnlyArtifacts && key !in runtimeArtifacts) to line
        }
    val (compileOnlyEntries, implementationEntries) = classified.partition { it.first }

    return implementationEntries.map { it.second }.distinct().sorted() to
        compileOnlyEntries.map { it.second }.distinct().sorted()
}

private fun ResolvedArtifact.gradleResKey(): List<String?> {
    val id = moduleVersion.id
    return listOf(id.group, id.name, id.version, type, classifier)
}
