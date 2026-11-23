import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.4.21"
    id("com.gradleup.shadow") version "9.6.1"
    id("xyz.jpenilla.run-paper") version "3.1.0"
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/") { name = "papermc" }
    maven("https://maven.maxhenkel.de/repository/public") { name = "henkelmax" }
    maven("https://maven.lavalink.dev/releases") { name = "lavalink" }
    maven("https://maven.lavalink.dev/snapshots") {
        name = "lavalinkSnapshots"
        content { includeGroup("dev.lavalink.youtube") }
    }
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:${property("paperApi")}")
    compileOnly("de.maxhenkel.voicechat:voicechat-api:${property("voicechatApi")}")

    // Audio decoding for YouTube, SoundCloud, direct links etc. Shaded into the jar.
    implementation("dev.arbjerg:lavaplayer:${property("lavaplayer")}") {
        // Paper already provides SLF4J.
        exclude(group = "org.slf4j")
    }
    implementation("dev.lavalink.youtube:common:${property("youtubeSource")}") {
        exclude(group = "org.slf4j")
        exclude(group = "dev.arbjerg", module = "lavaplayer")
    }
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

kotlin {
    compilerOptions.jvmTarget = JvmTarget.JVM_25
}

tasks.processResources {
    val properties = mapOf(
        "version" to version,
        "youtubeSource" to project.property("youtubeSource").toString(),
    )
    inputs.properties(properties)
    // build.properties lets the plugin log which youtube-source build it contains.
    filesMatching(listOf("plugin.yml", "build.properties")) {
        expand(properties)
    }
}

tasks.jar {
    // The shaded jar is the only one anyone should install.
    enabled = false
}

tasks.shadowJar {
    archiveClassifier = ""
    val libs = "io.github.ysogg.radiotowers.libs"
    // Relocated so they can't clash with another plugin's copies.
    relocate("kotlin", "$libs.kotlin")
    relocate("org.apache.http", "$libs.apache.http")
    relocate("org.apache.commons", "$libs.apache.commons")
    relocate("com.fasterxml.jackson", "$libs.jackson")
    relocate("org.jsoup", "$libs.jsoup")
    relocate("org.json", "$libs.json")
    relocate("net.iharder", "$libs.iharder")
    relocate("com.grack.nanojson", "$libs.nanojson")
    // Not relocated: lavaplayer's own packages (com.sedmelluq.*), whose native decoders are bound by JNI to those
    // class names, and Rhino (org.mozilla), which loads parts of itself by name.
    exclude("org/jetbrains/annotations/**", "org/intellij/lang/annotations/**", "META-INF/*.kotlin_module")
    // Lavaplayer's decoders for 32-bit platforms; current Java doesn't run on them.
    exclude("natives/linux-x86/**", "natives/win-x86/**", "natives/linux-arm/**", "natives/linux-armhf/**", "natives/linux-aarch32/**")
    filesMatching("META-INF/services/**") { duplicatesStrategy = DuplicatesStrategy.INCLUDE }
    mergeServiceFiles()
}

tasks.runServer {
    // Pick the server version to test on with -PmcVersion=<version>.
    minecraftVersion(providers.gradleProperty("mcVersion").getOrElse("26.3"))
    // The radios need Simple Voice Chat to be heard.
    downloadPlugins {
        modrinth("simple-voice-chat", "bukkit-${property("voicechatApi")}")
    }
}
