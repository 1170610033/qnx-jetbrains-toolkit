plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.4.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        val localIdePath = listOf(
            "/Applications/IntelliJ IDEA.app",
            "${System.getProperty("user.home")}/Applications/IntelliJ IDEA.app"
        ).firstOrNull { file(it).exists() }

        if (localIdePath != null) {
            local(localIdePath)
        } else {
            intellijIdea(providers.gradleProperty("platformVersion"))
        }
    }

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(21)
}

intellijPlatform {
    buildSearchableOptions = false

    pluginConfiguration {
        id = providers.gradleProperty("pluginGroup").get()
        name = providers.gradleProperty("pluginName").get()
        version = providers.gradleProperty("pluginVersion").get()
        description = """
            QNX 8.0 developer toolkit for JetBrains IDEs (CLion, IntelliJ IDEA, and all IntelliJ-based IDEs).
            Provides native language support, real-time QNX 8.0 inspections & quick-fixes for mkifs .build and .secpol files,
            C/C++ QNX 7->8 migration & real-time safety auditing, a license-free binary .ifs image inspector,
            and a remote SSH qcc/QEMU build runner so macOS and Windows developers can target QNX 8.0 without local SDP bloat.
        """.trimIndent()

        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
        }
    }
}

tasks {
    test {
        useJUnitPlatform()
    }
}
