plugins {
    java
    id("com.gradleup.shadow") version "9.6.1"
}

group = "sh.kaden.crash"
version = "3.0.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/") { name = "papermc-repo" }
    maven("https://repo.loohpjames.com/repository") { name = "loohp-repo" }
    maven("https://jitpack.io/") { name = "jitpack" }
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.278-stable")
    // VaultAPI 1.7 drags an ancient Bukkit capability that conflicts with paper-api; exclude it.
    compileOnly("com.github.MilkBowl:VaultAPI:1.7") {
        exclude(group = "org.bukkit", module = "bukkit")
    }
    // ImageFrame is an optional soft-depend at runtime. It is NEVER shaded into
    // this jar (GPL-3.0); compileOnly against the publisher's repository only.
    compileOnly("com.loohp:ImageFrame:2026.1.7.0") {
        // ImageFrame's POM lists every historical server module; we compile
        // only against its classes and the server's own Paper API.
        isTransitive = false
    }
    // Batik rasterizes the wall SVG template. Relocated below to avoid any
    // classpath clash with libraries bundled by Paper.
    implementation("org.apache.xmlgraphics:batik-transcoder:1.19")
    implementation("org.apache.xmlgraphics:batik-codec:1.19")
    implementation("org.spongepowered:configurate-yaml:4.2.0")

    // ImageFrame palette conversion is benchmarked in tests (compileOnly is
    // not inherited by the test classpath).
    testImplementation("com.loohp:ImageFrame:2026.1.7.0") {
        isTransitive = false
    }
    // MapPalette (used by ImageFrame's palette conversion) lives in paper-api,
    // which compileOnly does not put on the test runtime classpath.
    testImplementation("io.papermc.paper:paper-api:26.3.build.278-stable")
    testImplementation(platform("org.junit:junit-bom:5.11.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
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
    relocate("org.apache.xmlgraphics", "sh.kaden.crash.libs.xmlgraphics")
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
