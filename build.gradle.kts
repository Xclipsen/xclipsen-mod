import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.jar.JarFile

plugins {
	id("net.fabricmc.fabric-loom")
	id("org.jetbrains.kotlin.jvm")
	`maven-publish`
}

version = property("mod_version").toString()
group = property("maven_group").toString()

base {
	archivesName.set(property("archives_base_name").toString())
}

repositories {
	mavenCentral()
	maven("https://maven.fabricmc.net/")
	maven("https://api.modrinth.com/maven")
	maven("https://repo.hypixel.net/repository/Hypixel/")
}

dependencies {
	minecraft("com.mojang:minecraft:${property("minecraft_version")}")
	implementation("net.fabricmc:fabric-loader:${property("loader_version")}")
	implementation("net.fabricmc.fabric-api:fabric-api:${property("fabric_version")}")
	implementation("net.fabricmc:fabric-language-kotlin:${property("fabric_kotlin_version")}")
	val hypixelModApi = "maven.modrinth:hypixel-mod-api:${property("hypixel_mod_api_version")}"
	implementation(hypixelModApi)
	compileOnly("net.hypixel:mod-api:${property("hypixel_mod_api_core_version")}")
	include(hypixelModApi)

	testImplementation(platform("org.junit:junit-bom:${property("junit_version")}"))
	testImplementation("org.junit.jupiter:junit-jupiter")
	testImplementation("org.jetbrains.kotlin:kotlin-test")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
	useJUnitPlatform {
		excludeTags("benchmark")
	}
	testLogging {
		events("failed")
		exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
	}
}

// Offline Hideonleaf planner benchmark on a dumped Galatea terrain (docs/hideonleaf-planner.md); never part of `test`.
// -PbenchCases, -PbenchPasses, -PbenchConfigs, -PbenchLabel and -PbenchTerrain are passed on to the benchmark;
// -PbenchJfr=<file> records a JFR profile of the benchmark JVM.
tasks.register<Test>("plannerBenchmark") {
	description = "Replays the Hideonleaf travel corpus with each planner and writes build/planner-benchmark/<label>/."
	group = "verification"
	testClassesDirs = sourceSets.test.get().output.classesDirs
	classpath = sourceSets.test.get().runtimeClasspath
	useJUnitPlatform {
		includeTags("benchmark")
	}
	maxHeapSize = "1g"
	outputs.upToDateWhen { false }
	providers.gradleProperty("benchJfr").orNull?.let { jvmArgs("-XX:StartFlightRecording=filename=$it,settings=profile,dumponexit=true") }
	mapOf(
		"benchCases" to "hideonleaf.bench.cases",
		"benchPasses" to "hideonleaf.bench.passes",
		"benchConfigs" to "hideonleaf.bench.configs",
		"benchLabel" to "hideonleaf.bench.label",
		"benchTerrain" to "hideonleaf.bench.terrain",
		"benchDebugCase" to "hideonleaf.bench.debugCase",
	).forEach { (gradleProperty, systemProperty) ->
		providers.gradleProperty(gradleProperty).orNull?.let { systemProperty(systemProperty, it) }
	}
	testLogging {
		events("passed", "skipped", "failed")
		showStandardStreams = true
		exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
	}
}

// Client game tests live in the separate `gametest` source set, so the release jar is unaffected.
// scripts/client-screenshots.sh runs them headless; see docs/testing.md.
fabricApi {
	configureTests {
		createSourceSet = true
		modId = "xclipsen_mod_gametest"
		enableGameTests = false
		enableClientGameTests = true
		eula = true
		clearRunDirectory = true
	}
}

// A reused Gradle daemon keeps the environment it was started with, so the display, the Mesa/Vulkan overrides and
// the XCLIPSEN_ settings of a headless invocation are forwarded explicitly to the game it starts.
val headlessEnvironment: List<Map.Entry<String, String>> =
	listOf("DISPLAY", "XAUTHORITY", "XCLIPSEN_", "LIBGL_", "MESA_", "GALLIUM_", "LP_", "VK_")
		.flatMap { providers.environmentVariablesPrefixedBy(it).get().entries }

loom {
	runs.named("clientGameTest") {
		vmArg("-Xmx${providers.gradleProperty("clientGameTestXmx").getOrElse("2G")}")
		providers.gradleProperty("clientGameTestGraphicsBackend").orNull?.let { programArgs("--graphicsBackend", it) }
		headlessEnvironment.forEach { (name, value) -> environmentVariable(name, value) }
	}
}

// Dev-only "fake Hypixel" testmod (src/testmod). It is never packaged into the release jar;
// launch it together with the main mod through `./gradlew runTestmodClient`.
val testmod: SourceSet = sourceSets.create("testmod") {
	compileClasspath += sourceSets.main.get().compileClasspath + sourceSets.main.get().output
	runtimeClasspath += sourceSets.main.get().runtimeClasspath + sourceSets.main.get().output
}

// Dev tooling of the mod itself: the testmod may use the mod's internal API (the planner terrain dump).
kotlin.target.compilations.named("testmod") {
	associateWith(kotlin.target.compilations.getByName("main"))
}

// Test world of the testmod runs: -PtestmodWorld=galatea (default) or hub. The hub's terrain is imported from
// data/hub-region (merged Bobby regions, gitignored) unless -PtestmodBobbyRegionDir names another folder.
val testmodWorld: String? = providers.gradleProperty("testmodWorld").orNull
val testmodBobbyRegionDir: String? = providers.gradleProperty("testmodBobbyRegionDir").orNull
	?: file("data/hub-region").absolutePath.takeIf { testmodWorld == "hub" }

loom {
	mods {
		register("xclipsen_mod") {
			sourceSet(sourceSets.main.get())
		}
		register("xclipsen_testmod") {
			sourceSet(testmod)
		}
	}

	runs {
		register("testmodClient") {
			client()
			name("Testmod Client")
			source(testmod)
			runDir("run")
			testmodWorld?.let { property("xclipsen.testmod.world", it) }
			testmodBobbyRegionDir?.let { property("xclipsen.testmod.bobbyRegionDir", it) }
		}
		// Unattended bot run (-PautotestMode=hideonleaf|spotfarm|travel): loads the test world, starts the scenario's bot,
		// screenshots, quits after N seconds. scripts/sim-autotest.sh runs it headless with the -P options below
		// (docs/simulation.md).
		register("testmodAuto") {
			client()
			name("Testmod Auto Bot")
			source(testmod)
			runDir(providers.gradleProperty("testmodAutoRunDir").getOrElse("run"))
			property("xclipsen.autotest", (project.findProperty("autotestSeconds") ?: "240").toString())
			mapOf(
				"autotestLatency" to "xclipsen.autotest.latency",
				"autotestVariation" to "xclipsen.autotest.variation",
				"autotestDumpTerrain" to "xclipsen.autotest.dumpTerrain",
				"autotestStartAt" to "xclipsen.autotest.startAt",
				"autotestFollowBullet" to "xclipsen.autotest.followBullet",
				"autotestClickDistance" to "xclipsen.autotest.clickDistance",
				"autotestMode" to "xclipsen.autotest.mode",
				"autotestLegs" to "xclipsen.autotest.legs",
				"autotestLegTimeout" to "xclipsen.autotest.legTimeout",
				"autotestLegModes" to "xclipsen.autotest.legModes",
			).forEach { (gradleProperty, systemProperty) ->
				providers.gradleProperty(gradleProperty).orNull?.let { property(systemProperty, it) }
			}
			testmodWorld?.let { property("xclipsen.testmod.world", it) }
			testmodBobbyRegionDir?.let { property("xclipsen.testmod.bobbyRegionDir", it) }
			providers.gradleProperty("testmodAutoXmx").orNull?.let { vmArg("-Xmx$it") }
			providers.gradleProperty("testmodAutoJfr").orNull?.let { vmArg("-XX:StartFlightRecording=filename=$it,settings=profile,dumponexit=true") }
			providers.gradleProperty("testmodAutoGraphicsBackend").orNull?.let { programArgs("--graphicsBackend", it) }
			headlessEnvironment.forEach { (name, value) -> environmentVariable(name, value) }
		}
	}
}

tasks.processResources {
	inputs.property("version", project.version)
	inputs.property("minecraft_version", project.property("minecraft_version"))
	inputs.property("loader_version", project.property("loader_version"))

	filesMatching("fabric.mod.json") {
		expand(
			mapOf(
				"version" to project.version,
				"minecraft_version" to project.property("minecraft_version"),
				"loader_version" to project.property("loader_version"),
			),
		)
	}
}

tasks.named<ProcessResources>("processTestmodResources") {
	inputs.property("minecraft_version", project.property("minecraft_version"))

	filesMatching("fabric.mod.json") {
		expand(mapOf("minecraft_version" to project.property("minecraft_version")))
	}
}

tasks.withType<JavaCompile>().configureEach {
	options.release.set(25)
}

tasks.withType<KotlinJvmCompile>().configureEach {
	compilerOptions.jvmTarget.set(JvmTarget.JVM_25)
}

kotlin {
	jvmToolchain(25)
}

java {
	withSourcesJar()
	sourceCompatibility = JavaVersion.VERSION_25
	targetCompatibility = JavaVersion.VERSION_25
}

val prismTargetDirs: List<String> = listOf(
	// """C:\Users\leon.arning\AppData\Roaming\PrismLauncher\instances\26.1.2""",
	"/home/la/.local/share/PrismLauncher/instances/26.3 Normal für clippy/minecraft/mods",
)

fun Project.findRemappedModJar(): File {
	val jarName = "${base.archivesName.get()}-${project.version}.jar"
	return layout.buildDirectory.dir("libs").get().file(jarName).asFile
		.also { if (!it.exists()) throw GradleException("Remapped mod jar not found: ${it.path}") }
}

fun Project.resolvePrismModsDir(targetDir: String): File? {
	val root = file(targetDir)
	val candidates = listOf(
		root.resolve("minecraft/mods"),
		root.resolve(".minecraft/mods"),
		root,
	)

	return candidates.firstOrNull(File::isDirectory)
}

fun Project.copyRemappedModToPrismTargets() {
	val modJar = findRemappedModJar()
	var copiedAny = false

	prismTargetDirs.forEach { targetDir ->
		val target = resolvePrismModsDir(targetDir)
		if (target == null) {
			println("Skipping Prism deploy; no mods directory found for: $targetDir")
			return@forEach
		}

		val destination = target.resolve(modJar.name)
		val temporary = target.resolve(".${modJar.name}.tmp")
		try {
			Files.copy(modJar.toPath(), temporary.toPath(), StandardCopyOption.REPLACE_EXISTING)
			JarFile(temporary).use { jar ->
				require(jar.getJarEntry("fabric.mod.json") != null) { "Staged Prism mod is not a valid Fabric JAR" }
			}
			try {
				Files.move(
					temporary.toPath(),
					destination.toPath(),
					StandardCopyOption.ATOMIC_MOVE,
					StandardCopyOption.REPLACE_EXISTING,
				)
			} catch (_: AtomicMoveNotSupportedException) {
				Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
			}
		} finally {
			Files.deleteIfExists(temporary.toPath())
		}

		val root = file(targetDir)
		val cleanupRoots = if (target != root && root.isDirectory) listOf(root, target) else listOf(target)
		cleanupRoots.flatMap { cleanupRoot ->
			fileTree(cleanupRoot) {
				include("xclipsen-irc-bridge-*.jar", "xclipsen-mod-*.jar")
			}.files
		}.filter { it != destination }.forEach(File::delete)

		copiedAny = true
		println("Deployed ${modJar.name} to ${target.path}")
	}

	if (!copiedAny) {
		println("Skipped Prism deploy; no configured target directories were available.")
	}
}

tasks.register("copyPrismMods") {
	group = "distribution"
	description = "Copies the mod jar to the configured PrismLauncher test instances."
	dependsOn("jar")

	doLast {
		copyRemappedModToPrismTargets()
	}
}

tasks.named("build") {
	finalizedBy("copyPrismMods")
}

publishing {
	publications {
		create<MavenPublication>("mavenJava") {
			artifactId = property("archives_base_name").toString()
			from(components["java"])
		}
	}
}
