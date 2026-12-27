import net.fabricmc.loom.LoomGradleExtension

plugins {
    id("net.fabricmc.fabric-loom-remap") version "1.20.2"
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
    mappings(loom.officialMojangMappings())
    modImplementation("net.fabricmc:fabric-loader:0.20.1")
    modImplementation("net.fabricmc.fabric-api:fabric-api:$fabricApi")

    modCompileOnly("com.terraformersmc:modmenu:$modMenu") { isTransitive = false }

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

/** Names of Mojang that the code uses as strings, for modinjector.game.Names. */
val collectNames = tasks.register("collectNames") {
    val sources = files("core/src/main/java", "src/main/java/instantinstall/inspection/MixinInspector.java").asFileTree
    val mappings = LoomGradleExtension.get(project).mappingConfiguration.tinyMappings
    val result = layout.buildDirectory.file("names/names.properties")
    inputs.files(sources)
    inputs.property("minecraft", minecraft)
    outputs.file(result)

    doLast {
        val strings = sources.flatMap { source -> Regex("\"([^\"\\n]+)\"").findAll(source.readText()).map { it.groupValues[1] } }.toSet()
        val packages = strings.filter { it.startsWith("net/minecraft/") }
        fun isUsed(clazz: String) = packages.any(clazz::startsWith) || clazz.indices.any { clazz[it] == '/' && clazz.substring(it + 1) in strings }

        val names = sortedSetOf<String>()
        mappings.toFile().forEachLine { line ->
            val columns = line.split('\t')
            val isClass = columns[0] == "c"
            val isMember = columns[0].isEmpty() && columns[1] in listOf("f", "m")
            if (!isClass && !isMember) return@forEachLine
            val (intermediary, mojang) = columns.takeLast(2)
            if (if (isClass) isUsed(mojang) else mojang in strings) names += "$intermediary=$mojang"
        }
        result.get().asFile.writeText(names.joinToString("\n"))
    }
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

    from(collectNames) { into("modinjector/game") }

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
