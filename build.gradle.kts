import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    java
    kotlin("jvm") version "2.3.0"
    id("com.gradleup.shadow") version "9.3.1"
    id("com.willfp.libreforge-gradle-plugin") version "2.0.0"
}

group = "com.mystipixel"
version = rootProject.property("version") as String

val ecoVersion = rootProject.property("eco-version") as String
val libreforgeVersion = rootProject.property("libreforge-version") as String

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.auxilor.io/repository/maven-public/")
    exclusiveContent {
        forRepositories(
            maven("https://raw.githubusercontent.com/RoyalMCPlugins/royal-common/maven"),
            // dev builds of royal-common, only on this plugin's dev branch; never merged to main or released
            maven("https://raw.githubusercontent.com/RoyalMCPlugins/royal-common/maven-dev"),
        )
        filter { includeGroup("com.github.joogiebear") }
    }
    maven("https://repo.extendedclip.com/content/repositories/placeholderapi/")
}

dependencies {
    compileOnly("com.willfp:eco:$ecoVersion")

    // Shared storage helpers (transactions, leases, server id). Shaded and relocated below.
    implementation("com.github.joogiebear:royal-common:2026.52.0-dev.2")

    compileOnly("org.jetbrains:annotations:26.0.2")
    compileOnly("org.jetbrains.kotlin:kotlin-stdlib:2.3.0")
    compileOnly("io.papermc.paper:paper-api:26.2.build.123-stable")
    compileOnly("me.clip:placeholderapi:2.11.6")

    // Downloaded at runtime by Paper's library loader. Keep in step with plugin.yml `libraries:`.
    compileOnly("org.xerial:sqlite-jdbc:3.53.4.0")
    compileOnly("com.zaxxer:HikariCP:7.1.0")
    compileOnly("com.mysql:mysql-connector-j:26.7.0")

    // EcoMinions, EconGuard and the economy plugins are reached by reflection only.

    testImplementation("io.papermc.paper:paper-api:26.2.build.123-stable")
    testImplementation("org.xerial:sqlite-jdbc:3.53.4.0")
    testImplementation("com.zaxxer:HikariCP:7.1.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.3")
}

sourceSets {
    main {
        java.setSrcDirs(listOf("src/main/java"))
        kotlin.setSrcDirs(listOf("src/main/kotlin", "src/main/java"))
    }
}

java {
    withSourcesJar()
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(25)
    options.encoding = "UTF-8"
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_25)
    }
}

tasks.processResources {
    val placeholders = mapOf(
        "version" to project.version.toString(),
        "pluginName" to rootProject.name,
        "libreforgeVersion" to libreforgeVersion
    )
    inputs.properties(placeholders)
    // Only plugin.yml and eco.yml carry ${...}; the other ymls use $ and % as data.
    filesMatching(listOf("plugin.yml", "eco.yml")) {
        expand(placeholders)
    }
}

tasks.test {
    useJUnitPlatform()
}

tasks.shadowJar {
    archiveFileName.set("RoyalMayors.jar")
    exclude("META-INF/**")

    // Each libreforge plugin relocates its own copy of the loader.
    relocate("com.willfp.libreforge.loader", "com.mystipixel.royalmayors.libreforge.loader")
    relocate("com.mystipixel.royalcommon", "com.mystipixel.royalmayors.libs.royalcommon")

    // Share eco's Kotlin runtime.
    relocate("kotlin", "com.willfp.eco.libs.kotlin")
    relocate("kotlin.jvm", "com.willfp.eco.libs.kotlin.jvm")
    relocate("kotlin.coroutines", "com.willfp.eco.libs.kotlin.coroutines")
    relocate("kotlin.reflect", "com.willfp.eco.libs.kotlin.reflect")
}
