// The Xclipsen Loader: a small pure-Java Fabric mod that users install once. On every start it fetches the signed
// core mod (`xclipsen_mod_core`, the root project) of its release channel from the mod backend and adds it to
// Fabric's mod list before Mixin starts. See docs/loader-plan.md.

plugins {
	java
}

version = property("loader_mod_version").toString()
group = property("maven_group").toString()

base {
	archivesName.set(property("archives_base_name").toString())
}

repositories {
	mavenCentral()
	maven("https://maven.fabricmc.net/")
	maven("https://api.modrinth.com/maven")
}

// Mods nested into the loader JAR (Fabric jar-in-jar), so the core does not have to ship them.
val nestedMods: Configuration by configurations.creating {
	isTransitive = false
}

dependencies {
	// Loader internals are needed for the injection (FabricLoaderImpl, ModCandidateImpl, ...).
	compileOnly("net.fabricmc:fabric-loader:${property("loader_version")}")
	nestedMods("maven.modrinth:hypixel-mod-api:${property("hypixel_mod_api_version")}")
}

java {
	sourceCompatibility = JavaVersion.VERSION_25
	targetCompatibility = JavaVersion.VERSION_25
}

tasks.withType<JavaCompile>().configureEach {
	options.release.set(25)
	options.encoding = "UTF-8"
}

tasks.processResources {
	val nestedFiles = nestedMods.incoming.files
	inputs.property("version", project.version)
	inputs.property("minecraft_version", project.property("minecraft_version"))
	inputs.property("loader_version", project.property("loader_version"))
	inputs.files(nestedFiles)

	filesMatching("fabric.mod.json") {
		val jars = nestedFiles.files.joinToString(",") { "{\"file\":\"META-INF/jars/${it.name}\"}" }
		expand(
			mapOf(
				"version" to project.version,
				"minecraft_version" to project.property("minecraft_version"),
				"loader_version" to project.property("loader_version"),
				"nested_jars" to jars,
			),
		)
	}
}

tasks.jar {
	from(nestedMods) {
		into("META-INF/jars")
	}
	manifest {
		attributes("Implementation-Version" to project.version)
	}
}
