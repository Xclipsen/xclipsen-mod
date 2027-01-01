import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import java.io.IOException
import java.net.ServerSocket
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration
import java.util.Base64
import java.time.ZoneOffset
import java.util.jar.JarFile
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

plugins {
	id("net.fabricmc.fabric-loom")
	id("org.jetbrains.kotlin.jvm")
	`maven-publish`
}

// The core mod (`xclipsen_mod_core`), loaded by the loader in loader/. `./gradlew jar` builds a dev version
// `X.Y.Z-dev.<UTC date>.<UTC time>` of the next release X.Y.Z (mod_version); `-Prelease` builds X.Y.Z itself.
// The time is written without leading zeros (00:36:38 -> 3638): SemVer forbids leading zeros in numeric pre-release
// identifiers, and the backend rejects such versions. Numeric identifiers still compare numerically, so order holds.
val coreReleaseVersion = property("mod_version").toString()
version = if (providers.gradleProperty("release").isPresent) {
	coreReleaseVersion
} else {
	val now = ZonedDateTime.now(ZoneOffset.UTC)
	"$coreReleaseVersion-dev." + now.format(DateTimeFormatter.ofPattern("yyyyMMdd")) + "." + (now.hour * 10000 + now.minute * 100 + now.second)
}
group = property("maven_group").toString()

base {
	archivesName.set("${property("archives_base_name")}-core")
}

// One file name per release line, so dev builds do not pile up in build/libs.
tasks.withType<Jar>().configureEach {
	archiveVersion.set(if (providers.gradleProperty("release").isPresent) coreReleaseVersion else "$coreReleaseVersion-dev")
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
	// hypixel-mod-api ships nested in the loader JAR (loader/build.gradle.kts), not in the core.

	testImplementation(platform("org.junit:junit-bom:${property("junit_version")}"))
	testImplementation("org.junit.jupiter:junit-jupiter")
	testImplementation("org.jetbrains.kotlin:kotlin-test")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
	useJUnitPlatform {
		excludeTags("benchmark")
	}
	// EnglishMessagesTest reads these sources directly, so changes there must rerun the tests.
	inputs.dir("src/main").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("mainSources")
	inputs.dir("loader/src/main").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("loaderSources")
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

// The unit tests also cover the testmod's pure simulation logic (mining dig rules, regeneration, statistics).
sourceSets.test {
	compileClasspath += testmod.output
	runtimeClasspath += testmod.output
}

loom {
	mods {
		register("xclipsen_mod_core") {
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
		}
		// Unattended Hideonleaf bot run: loads the test world, starts the bot, screenshots, quits after N seconds.
		// scripts/sim-autotest.sh runs it headless with the -P options below (docs/hideonleaf-planner.md).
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
				"autotestRenderWorld" to "xclipsen.autotest.renderWorld",
				"testmodBobbyRegionDir" to "xclipsen.testmod.bobbyRegionDir",
				// Mining scenario (scripts/sim-autotest.sh, docs/testing.md).
				"testmodWorld" to "xclipsen.testmod.world",
				"testmodDwarvenRegionDir" to "xclipsen.testmod.dwarvenRegionDir",
				"autotestScenario" to "xclipsen.autotest.scenario",
				"autotestMiner" to "xclipsen.autotest.miner",
				"autotestSet" to "xclipsen.autotest.set",
				"autotestGourmandAt" to "xclipsen.autotest.gourmandAt",
				"autotestPortalAt" to "xclipsen.autotest.portalAt",
				"autotestInventoryAt" to "xclipsen.autotest.inventoryAt",
				"autotestMinerConfig" to "xclipsen.autotest.minerConfig",
				"autotestCommissions" to "xclipsen.autotest.commissions",
				"autotestWalk" to "xclipsen.autotest.walk",
				"autotestDummy" to "xclipsen.autotest.dummy",
				"autotestMined" to "xclipsen.autotest.mined",
			).forEach { (gradleProperty, systemProperty) ->
				providers.gradleProperty(gradleProperty).orNull?.let { property(systemProperty, it) }
			}
			providers.gradleProperty("testmodAutoXmx").orNull?.let { vmArg("-Xmx$it") }
			providers.gradleProperty("testmodAutoJfr").orNull?.let { vmArg("-XX:StartFlightRecording=filename=$it,settings=profile,dumponexit=true") }
			providers.gradleProperty("testmodAutoGraphicsBackend").orNull?.let { programArgs("--graphicsBackend", it) }
			headlessEnvironment.forEach { (name, value) -> environmentVariable(name, value) }
		}
	}
}

// `-PtestmodAutoLaunchFile=<file>` writes the client's command line there, NUL-separated, instead of starting it.
tasks.named<JavaExec>("runTestmodAuto") {
	val launchFile = providers.gradleProperty("testmodAutoLaunchFile").orNull ?: return@named
	doFirst {
		val command = listOf(javaLauncher.get().executablePath.toString()) + allJvmArgs + mainClass.get() +
			args.orEmpty() + argumentProviders.flatMap { it.asArguments() }
		File(launchFile).writeText(command.joinToString("\u0000"))
		throw StopExecutionException()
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
	// The in-game "What's new" notes (ReleaseNotes.kt reads xclipsen/RELEASE_NOTES.md from the core JAR).
	from("RELEASE_NOTES.md") {
		into("xclipsen")
	}
}

// A release ships its in-game notes: `-Prelease` needs a `## X.Y.Z` section with lines in RELEASE_NOTES.md, and runs the
// unit tests first, whose ReleaseNotesTest checks every line of the file with the mod's own parser. The upload depends on
// it (not the jar: the test classes compile against the jar), so a release with bad notes never reaches privat.
val checkReleaseNotes = tasks.register("checkReleaseNotes") {
	group = "verification"
	description = "Fails a release build whose version has no valid section in RELEASE_NOTES.md."
	val notesFile = layout.projectDirectory.file("RELEASE_NOTES.md")
	val releaseVersion = coreReleaseVersion
	val isRelease = providers.gradleProperty("release").isPresent
	inputs.file(notesFile)
	if (isRelease) dependsOn(tasks.named("test"))
	onlyIf { isRelease }
	doLast {
		val lines = notesFile.asFile.readLines()
		val start = lines.indexOfFirst { it.trim() == "## $releaseVersion" }
		if (start < 0) {
			throw GradleException("RELEASE_NOTES.md has no \"## $releaseVersion\" section: rename \"## Unreleased\" for the release (AGENTS.md, Releases).")
		}
		if (lines.drop(start + 1).takeWhile { !it.startsWith("## ") }.none { it.startsWith("- ") }) {
			throw GradleException("RELEASE_NOTES.md section \"## $releaseVersion\" has no lines.")
		}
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

// Every `./gradlew jar` uploads the core JAR, signed, into the `privat` release channel of the mod backend
// (docs/loader-plan.md). The signing key and upload token live only on lab, ionos and netcup in
// ~/.config/xclipsen-release/ (signing-key.pem, upload-token); without them, or offline, the upload is skipped with a
// note. An upload replaces the whole build in `privat`, so it aborts when HEAD lacks something from origin/main.
val releaseSecretsDir: File = File(System.getProperty("user.home"), ".config/xclipsen-release")

val uploadPrivateBuild = tasks.register("uploadPrivateBuild") {
	group = "distribution"
	description = "Signs the core JAR and uploads it into the privat release channel."
	dependsOn(checkReleaseNotes)
	val jarFile = tasks.jar.flatMap { it.archiveFile }
	val minecraftVersion = project.property("minecraft_version").toString()
	val skip = providers.gradleProperty("skipUpload").isPresent || providers.environmentVariable("CI").isPresent
	// The public nginx limits bodies to 1 MiB, so the upload goes straight to the backend on ionos (127.0.0.1:8765):
	// directly when it runs on this machine, otherwise through `ssh -L` to the SSH host `ionos`.
	val uploadUrl = providers.gradleProperty("releaseUploadUrl")
	val sshHost = providers.gradleProperty("releaseUploadSshHost").orElse("ionos")
	val note = providers.exec {
		commandLine("git", "log", "-1", "--format=%h %s")
		isIgnoreExitValue = true
	}.standardOutput.asText.map { it.trim().take(200) }
	val dirty = providers.exec {
		commandLine("git", "status", "--porcelain", "--untracked-files=no")
		isIgnoreExitValue = true
	}.standardOutput.asText.map { it.isNotBlank() }
	val repository = rootDir
	onlyIf { !skip }

	doLast {
		val keyFile = releaseSecretsDir.resolve("signing-key.pem")
		val tokenFile = releaseSecretsDir.resolve("upload-token")
		if (!keyFile.isFile || !tokenFile.isFile) {
			logger.lifecycle("Skipping privat upload: ${releaseSecretsDir.path}/signing-key.pem or upload-token is missing.")
			return@doLast
		}

		fun git(vararg arguments: String): Pair<Int, String> {
			val process = ProcessBuilder(
				"git", "-c", "http.lowSpeedLimit=1000", "-c", "http.lowSpeedTime=20", *arguments,
			).directory(repository).redirectErrorStream(true).apply { environment()["GIT_TERMINAL_PROMPT"] = "0" }.start()
			process.outputStream.close()
			val output = process.inputStream.bufferedReader().use { it.readText().trim() }
			return process.waitFor() to output
		}
		// Twice: a fetch in another worktree can hold the lock on origin/main for a moment.
		if (git("fetch", "--quiet", "origin", "main").first != 0) {
			Thread.sleep(2000)
			val (code, output) = git("fetch", "--quiet", "origin", "main")
			if (code != 0) {
				logger.warn("Privat upload skipped: origin/main could not be fetched: ${output.take(200)}")
				return@doLast
			}
		}
		if (git("merge-base", "--is-ancestor", "origin/main", "HEAD").first != 0) {
			throw GradleException(
				"Privat upload aborted: this commit lacks these commits of origin/main, so la would lose them in game:\n" +
					git("log", "--oneline", "--no-merges", "--max-count=10", "HEAD..origin/main").second +
					"\nMerge your branch and upload from main, or bring origin/main into it. To only build: -PskipUpload.",
			)
		}
		val onlyHere = git("log", "--oneline", "--no-merges", "--max-count=10", "origin/main..HEAD").second

		val jar = jarFile.get().asFile
		val bytes = jar.readBytes()
		// The version inside the JAR, not project.version: a later standalone run computes a new dev version.
		val coreVersion = JarFile(jar).use { file ->
			val metadata = file.getInputStream(file.getJarEntry("fabric.mod.json")).use { it.readBytes().toString(Charsets.UTF_8) }
			Regex("\"version\"\\s*:\\s*\"([^\"]+)\"").find(metadata)?.groupValues?.get(1)
				?: throw GradleException("No version in ${jar.name}")
		}
		val keyDer = Base64.getMimeDecoder().decode(
			keyFile.readText().replace(Regex("-----[A-Z ]+-----"), "").trim(),
		)
		val privateKey = KeyFactory.getInstance("Ed25519")
			.generatePrivate(PKCS8EncodedKeySpec(keyDer))
		val signature = Signature.getInstance("Ed25519").run {
			initSign(privateKey)
			update(bytes)
			Base64.getUrlEncoder().withoutPadding().encodeToString(sign())
		}
		val buildNote = (note.getOrElse("") + if (dirty.getOrElse(false)) " (+local changes)" else "").trim()
		fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8)
		val query = "minecraft=${encode(minecraftVersion)}&version=${encode(coreVersion)}&signature=$signature&note=${encode(buildNote)}"
		val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
		fun backendUp(base: String): Boolean = try {
			val health = HttpRequest.newBuilder(URI.create("$base/health")).timeout(Duration.ofSeconds(3)).GET().build()
			client.send(health, HttpResponse.BodyHandlers.ofString()).let { it.statusCode() == 200 && it.body().contains("ok") }
		} catch (_: IOException) {
			false
		}

		var tunnel: Process? = null
		try {
			val base = uploadUrl.orNull ?: "http://127.0.0.1:8765".takeIf(::backendUp) ?: run {
				val port = ServerSocket(0).use { it.localPort }
				tunnel = ProcessBuilder(
					"ssh", "-N", "-o", "BatchMode=yes", "-o", "ExitOnForwardFailure=yes",
					"-L", "127.0.0.1:$port:127.0.0.1:8765", sshHost.get(),
				).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
				val local = "http://127.0.0.1:$port"
				val deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos()
				while (!backendUp(local)) {
					if (!tunnel!!.isAlive || System.nanoTime() > deadline) throw IOException("SSH tunnel to ${sshHost.get()} failed")
					Thread.sleep(250)
				}
				local
			}
			val request = HttpRequest.newBuilder(URI.create("$base/api/releases/upload?$query"))
				.timeout(Duration.ofSeconds(60))
				.header("Authorization", "Bearer ${tokenFile.readText().trim()}")
				.header("Content-Type", "application/java-archive")
				.POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
				.build()
			val response = client.send(request, HttpResponse.BodyHandlers.ofString())
			if (response.statusCode() == 200) {
				logger.lifecycle("Uploaded ${jar.name} ($coreVersion) into the privat channel.")
				if (onlyHere.isNotEmpty()) logger.lifecycle("Not in main yet, tell la that the next build may lack it:\n$onlyHere")
			} else {
				logger.warn("Privat upload of $coreVersion failed: HTTP ${response.statusCode()} ${response.body().take(200)}")
			}
		} catch (exception: IOException) {
			logger.warn("Privat upload of $coreVersion skipped: ${exception.message ?: exception.javaClass.simpleName}")
		} finally {
			tunnel?.destroy()
		}
	}
}

tasks.jar {
	finalizedBy(uploadPrivateBuild)
}

publishing {
	publications {
		create<MavenPublication>("mavenJava") {
			artifactId = property("archives_base_name").toString()
			from(components["java"])
		}
	}
}
