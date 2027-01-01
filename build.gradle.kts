import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
	id("net.fabricmc.fabric-loom-remap")
	`maven-publish`
	id("org.jetbrains.kotlin.jvm") version "2.5.0"
}

repositories {
	// Sodium, Iris and Distant Horizons
	exclusiveContent {
		forRepository { maven("https://api.modrinth.com/maven") { name = "Modrinth" } }
		filter { includeGroup("maven.modrinth") }
	}
	mavenCentral()
}

// Exact Modrinth files: Sodium 0.8.12, Iris 1.10.7 and Distant Horizons 3.3.3, all for 1.21.11.
val sodium = "maven.modrinth:sodium:NFkjnzWE"
val iris = "maven.modrinth:iris:fDpuVzVr"
val horizons = "maven.modrinth:distanthorizons:oNqCUHFk"

loom {
	splitEnvironmentSourceSets()
	accessWidenerPath = file("src/client/resources/dualrdna.accesswidener")

	runs {
		named("client") {
			vmArg("-Xmx6G")
			programArgs("--width", "2560", "--height", "1440")
			// ./gradlew runClient -Pdual="bench=1;modes=2:0,2:1" passes dualrdna.* system properties
			providers.gradleProperty("dual").orNull?.split(";")?.forEach { vmArg("-Ddualrdna.$it") }
		}
	}

	mods {
		register("dualrdna") {
			sourceSet(sourceSets.main.get())
			sourceSet(sourceSets.getByName("client"))
		}
	}
}

dependencies {
	// To change the versions see the gradle.properties file
	// Compiled against but not shipped. -Psodium=1 runs the game with it.
	"modClientCompileOnly"(sodium)
	"modClientCompileOnly"(iris)
	"modClientCompileOnly"(horizons)
	// -Pdh=1 runs with Distant Horizons, alone or with the others.
	if (providers.gradleProperty("dh").isPresent) "modLocalRuntime"(horizons)
	// -Piris=1 needs Sodium too.
	if (providers.gradleProperty("sodium").isPresent || providers.gradleProperty("iris").isPresent) "modLocalRuntime"(sodium)
	if (providers.gradleProperty("iris").isPresent) {
		"modLocalRuntime"(iris)
		// The libraries Iris carries inside its jar.
		"localRuntime"("org.antlr:antlr4-runtime:4.13.1")
		"localRuntime"("io.github.douira:glsl-transformer:3.0.0-pre3")
		"localRuntime"("org.anarres:jcpp:1.4.14")
	}
	minecraft("com.mojang:minecraft:${providers.gradleProperty("minecraft_version").get()}")
    mappings(loom.officialMojangMappings())
	modImplementation("net.fabricmc:fabric-loader:${providers.gradleProperty("loader_version").get()}")

	// Fabric API. This is technically optional, but you probably want it anyway.
	modImplementation("net.fabricmc.fabric-api:fabric-api:${providers.gradleProperty("fabric_api_version").get()}")
	// Same LWJGL version Minecraft ships; bindings only, the loader comes with the graphics driver.
	include(implementation("org.lwjgl:lwjgl-vulkan:3.3.3")!!)
    modImplementation("net.fabricmc:fabric-language-kotlin:${providers.gradleProperty("fabric_kotlin_version").get()}")
}

tasks.processResources {
	val version = version
	inputs.property("version", version)

	filesMatching("fabric.mod.json") {
		expand("version" to version)
	}
}

tasks.withType<JavaCompile>().configureEach {
	options.release = 21
}

kotlin {
	compilerOptions {
		jvmTarget = JvmTarget.JVM_21
	}
}

java {
	// Loom will automatically attach sourcesJar to a RemapSourcesJar task and to the "build" task
	// if it is present.
	// If you remove this line, sources will not be generated.
	withSourcesJar()

	sourceCompatibility = JavaVersion.VERSION_21
	targetCompatibility = JavaVersion.VERSION_21
}

tasks.jar {
	val projectName = project.name
	inputs.property("projectName", projectName)

	from("LICENSE") {
		rename { "${it}_$projectName" }
	}
}

// configure the maven publication
publishing {
	publications {
		register<MavenPublication>("mavenJava") {
			from(components["java"])
		}
	}

	// See https://docs.gradle.org/current/userguide/publishing_maven.html for information on how to set up publishing.
	repositories {
		// Add repositories to publish to here.
		// Notice: This block does NOT have the same function as the block in the top level.
		// The repositories here will be used for publishing your artifact, not for
		// retrieving dependencies.
	}
}

// Runs the built jar in a normal, non-development game: gradlew prodClient
tasks.register<net.fabricmc.loom.task.prod.ClientProductionRunTask>("prodClient") {
	jvmArgs.addAll((findProperty("dual") as String? ?: "").split(";").filter { it.isNotBlank() }.map { "-Ddualrdna.$it" })
	jvmArgs.add("-Xmx6G")
	(findProperty("jvm") as String?)?.let { jvmArgs.addAll(it.split(" ")) }
	programArgs.addAll("--width", "2560", "--height", "1440")
	// Another game folder, such as a copy of a launcher profile with its mods
	(findProperty("gamedir") as String?)?.let { runDir.set(file(it)) }
}
dependencies {
	if (providers.gradleProperty("sodium").isPresent || providers.gradleProperty("iris").isPresent) "productionRuntimeMods"(sodium)
	if (providers.gradleProperty("iris").isPresent) "productionRuntimeMods"(iris)
	if (providers.gradleProperty("dh").isPresent) "productionRuntimeMods"(horizons)
	"productionRuntimeMods"("net.fabricmc.fabric-api:fabric-api:${property("fabric_api_version")}")
	"productionRuntimeMods"("net.fabricmc:fabric-language-kotlin:${property("fabric_kotlin_version")}")
}

// AMD's libraries are not in the repository. Without them FSR, frame generation and Ray Regeneration cannot work.
tasks.named<ProcessResources>("processClientResources") {
	val missing = listOf("loader_vk", "upscaler_vk", "framegeneration_vk", "loader_dx12", "denoiser_dx12")
		.map { file("src/client/resources/fsr/amd_fidelityfx_$it.dll") }
	doFirst {
		val names = missing.filter { !it.exists() }.map { it.name }
		if (names.isNotEmpty()) throw GradleException("Missing AMD libraries: $names. Run tools/get-amd-libraries.ps1 first, see docs/BUILDING.md.")
	}
}
