plugins {
    java
    id("com.gradleup.shadow") version "9.6.1"
}

// Shared pins (STEMCraft-style root ext): subprojects read these so the
// Paper/Java compatibility surface cannot silently drift per-module.
extra["paperApiVersion"] = "26.3.build.278-stable"
extra["javaToolchainVersion"] = 25
val paperApiVersion: String = extra["paperApiVersion"] as String
val javaToolchainVersion: Int = extra["javaToolchainVersion"] as Int

group = "sh.kaden.crash"
version = "3.0.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/") { name = "papermc-repo" }
    maven("https://jitpack.io/") { name = "jitpack" }
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")
    // VaultAPI 1.7 drags an ancient Bukkit capability that conflicts with paper-api; exclude it.
    compileOnly("com.github.MilkBowl:VaultAPI:1.7") {
        exclude(group = "org.bukkit", module = "bukkit")
    }
    // The wall streaming engine lives in the imageframe-svg-stream add-on
    // plugin (hard ImageFrame dependency there). Crash compileOnly-depends
    // on its API; at runtime it is joined via paper-plugin.yml dependency.
    // Never shade it (or ImageFrame) into this jar.
    compileOnly(project(":imageframe-svg-stream")) {
        isTransitive = false
    }
    implementation("org.spongepowered:configurate-yaml:4.2.0")

    testImplementation(project(":imageframe-svg-stream"))
    testImplementation(platform("org.junit:junit-bom:5.11.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(javaToolchainVersion))
    }
}

tasks.test {
    useJUnitPlatform()
    // Pure-logic tests must never need a display; wall rendering tests measure
    // cost headlessly and write sample frames only when explicitly enabled.
    systemProperty("java.awt.headless", "true")
}

tasks.shadowJar {
    relocate("org.spongepowered.configurate", "sh.kaden.crash.libs.configurate")
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    exclude("META-INF/LICENSE*", "META-INF/NOTICE*", "license/**")
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
    mergeServiceFiles()
}

tasks.build {
    dependsOn("shadowJar")
}

tasks.processResources {
    val props = mapOf("version" to version)
    inputs.properties(props)
    filteringCharset = "UTF-8"
    filesMatching("paper-plugin.yml") {
        expand(props)
    }
}
