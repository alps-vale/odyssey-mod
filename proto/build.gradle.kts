import net.fabricmc.loom.api.LoomGradleExtensionAPI
import net.fabricmc.loom.task.prod.ClientProductionRunTask

plugins {
    id("net.fabricmc.fabric-loom") version "1.20.2" apply false
    java
}

val mc = providers.gradleProperty("mc").get()
val modern = mc == "26.4.1"
require(modern || mc == "1.21.11") { "Unsupported Minecraft version $mc" }
val java = if (modern) 25 else 21

apply(plugin = if (modern) "net.fabricmc.fabric-loom" else "net.fabricmc.fabric-loom-remap")
layout.buildDirectory = file("build/$mc")
version = "0-$mc"

val loom = the<LoomGradleExtensionAPI>()
dependencies {
    val mod = if (modern) "implementation" else "modImplementation"
    "minecraft"("com.mojang:minecraft:$mc")
    if (!modern) "mappings"(loom.officialMojangMappings())
    mod("net.fabricmc:fabric-loader:0.20.1")
    val api = "net.fabricmc.fabric-api:fabric-api:" + if (modern) "0.170.0+26.4.1" else "0.141.6+1.21.11"
    mod(api)
    "productionRuntimeMods"(api)
}

sourceSets.main {
    val own = if (modern) "src/mc26" else "src/mc1_21_11"
    java.srcDirs("src/rig/java", "$own/java")
    resources.srcDir("$own/resources")
}

extensions.configure<JavaPluginExtension> { toolchain.languageVersion = JavaLanguageVersion.of(java) }
tasks.withType<JavaCompile>().configureEach { options.release = java }

tasks.register<ClientProductionRunTask>("rig") {
    runDir = file(providers.gradleProperty("rigDir").getOrElse("build/rig/$mc"))
    providers.gradleProperty("rigMods").orNull?.let { mods.from(fileTree(it) { include("*.jar") }) }
    jvmArgs = providers.gradleProperty("rigJvm").map { it.trim().split(" ") }.orElse(emptyList())
    programArgs = providers.gradleProperty("rigArgs").map { it.trim().split(" ") }.orElse(emptyList())
}
