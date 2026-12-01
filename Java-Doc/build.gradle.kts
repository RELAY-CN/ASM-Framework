plugins {
    id("org.jetbrains.dokka")
}

repositories { mavenCentral() }

dependencies {
    dokka(project(":"))
}

dokka {
    moduleName.set(rootProject.name)
    dokkaPublications.named("html") {
        outputDirectory.set(layout.projectDirectory.dir("pages/snapshot"))
    }
}
