plugins {
    id("net.fabricmc.fabric-loom") version "1.20.2"
}

val minecraft = providers.gradleProperty("minecraft").get()
val java = providers.gradleProperty("java").get()
val fabricApi = providers.gradleProperty("fabricApi").get()
val modMenu = providers.gradleProperty("modMenu").get()

version = "1.0.1+$minecraft"

repositories {
    maven("https://maven.terraformersmc.com/releases/") { content { includeGroup("com.terraformersmc") } }
}

val core = configurations.create("core") { isTransitive = false }

dependencies {
    minecraft("com.mojang:minecraft:$minecraft")
    implementation("net.fabricmc:fabric-loader:0.20.1")
    implementation("net.fabricmc.fabric-api:fabric-api:$fabricApi")

    compileOnly("com.terraformersmc:modmenu:$modMenu") { isTransitive = false }

    core(project(":core"))
    compileOnly(project(":core")) { isTransitive = false }
    for (part in listOf("imageio:imageio-webp", "imageio:imageio-core", "imageio:imageio-metadata", "common:common-lang", "common:common-io", "common:common-image")) {
        include(implementation("com.twelvemonkeys.$part:3.15.3")!!) // icons of Modrinth are WebP, the game reads only PNG
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = java.toInt()
}

val nativeSources = file("native")
val nativeBuild = layout.buildDirectory.dir("native")

val configureNative = tasks.register<Exec>("configureNative") {
    commandLine(
        "cmake", "-G", "Ninja", "-S", nativeSources, "-B", nativeBuild.get(),
        "-DJAVA_HOME=${System.getProperty("java.home")}"
    )
}

val buildNative = tasks.register<Exec>("buildNative") {
    dependsOn(configureNative)
    commandLine("cmake", "--build", nativeBuild.get())
}

tasks.processResources {
    val properties = mapOf("version" to version, "minecraft" to minecraft, "java" to java)
    inputs.properties(properties)
    filesMatching("fabric.mod.json") { expand(properties) }

    // The same names as in NativeCore
    val ready = providers.gradleProperty("natives") // folder with libraries for all systems
    if (ready.isPresent) {
        from(ready) { into("natives") }
    } else {
        val system = System.getProperty("os.name").substringBefore(' ').lowercase()
        from(files(nativeBuild) { builtBy(buildNative) }) {
            include(System.mapLibraryName("modinjector_core"))
            into("natives/$system-${System.getProperty("os.arch")}")
        }
    }
}

tasks.jar {
    dependsOn(core)
    from({ core.map { zipTree(it) } }) { include("**/*.class") }
    from("LICENSE")
}
