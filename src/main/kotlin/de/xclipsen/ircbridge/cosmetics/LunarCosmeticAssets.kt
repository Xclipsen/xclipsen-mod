package de.xclipsen.ircbridge.cosmetics

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Comparator
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipFile

data class LunarAssetFile(val path: String, val size: Long, val sha256: String)

data class LunarAssetPack(
    val hash: String,
    val definitions: List<CosmeticDefinition>,
    val files: Map<String, LunarAssetFile>,
    val roots: Map<String, Path>,
) {
    fun resolve(relative: String): Path? {
        val file = files[relative] ?: return null
        val root = roots[relative] ?: return null
        val target = root.resolve(file.path).normalize()
        return target.takeIf { it.startsWith(root) && Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
    }
}

/** Instance-local Shizo Lunar ZIPs, without a base pack, network endpoint, or Shizo installation. */
object LunarCosmeticAssets {
    private val logger = LoggerFactory.getLogger("Xclipsen/LunarAssets")
    val root: Path = FabricLoader.getInstance().gameDir.resolve("xclipsen-cosmetics/local").toAbsolutePath().normalize()
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "xclipsen-lunar-import").apply { isDaemon = true } }
    private val busy = AtomicBoolean()
    private val started = AtomicBoolean()
    private val generation = AtomicLong()
    private val hashPattern = Regex("[a-f0-9]{64}")
    private val pathPattern = Regex("lunar/[0-9]+/[a-z0-9._/-]+")
    private val idPattern = Regex("essential:lunar_[0-9]+")
    private const val MAX_HEADER = 16 * 1024 * 1024
    private const val MAX_FILE = 16L * 1024 * 1024
    private const val MAX_PACK = 2L * 1024 * 1024 * 1024
    private const val MAX_FILES = 30_000

    @Volatile var current: LunarAssetPack? = null
        private set
    @Volatile var status: String = "Import a Shizo Lunar cosmetics ZIP to get started."
        private set
    @Volatile var revision: Int = 0
        private set

    fun initialize() {
        if (started.compareAndSet(false, true)) refresh()
    }

    fun isBusy(): Boolean = busy.get()

    fun refresh() = submit(emptyList())

    fun importZips(paths: List<Path>) {
        if (paths.size !in 1..200 || paths.any { !it.fileName.toString().endsWith(".zip", ignoreCase = true) }) {
            status = "Drop between 1 and 200 Shizo Lunar ZIP files."
            return
        }
        submit(paths.toList())
    }

    private fun submit(paths: List<Path>) {
        if (!started.get() || worker.isShutdown || !busy.compareAndSet(false, true)) return
        val token = generation.get()
        status = if (paths.isEmpty()) "Verifying installed Lunar packs…" else "Importing Lunar pack…"
        worker.execute {
            try {
                for (path in paths) importNow(path)
                val (pack, invalidPacks) = loadInstalled()
                Minecraft.getInstance().execute {
                    if (generation.get() != token) return@execute
                    current = pack
                    CosmeticRegistry.installImported(pack.hash, pack.definitions)
                    revision++
                    status = if (invalidPacks == 0) "${pack.definitions.size} Lunar cosmetics available."
                    else "${pack.definitions.size} cosmetics available; $invalidPacks invalid pack(s) skipped."
                    busy.set(false)
                }
            } catch (error: Exception) {
                logger.warn("Lunar pack import failed: {}", error.message)
                Minecraft.getInstance().execute {
                    if (generation.get() != token) return@execute
                    status = "Import failed: ${error.message?.filterNot(Char::isISOControl)?.take(150) ?: "invalid pack"}"
                    busy.set(false)
                }
            }
        }
    }

    private fun importNow(source: Path) {
        require(Files.isRegularFile(source) && Files.size(source) in 1..MAX_PACK) { "invalid ZIP size" }
        Files.createDirectories(root)
        val stage = Files.createTempDirectory(root, ".import-")
        try {
            ZipFile(source.toFile()).use { zip ->
                val entries = zip.entries().asSequence().take(MAX_FILES + 2).toList()
                require(entries.size <= MAX_FILES + 1 && entries.map { it.name }.toSet().size == entries.size) { "too many or duplicate ZIP entries" }
                val descriptor = zip.getEntry("shizo-addon.json") ?: error("missing shizo-addon.json; use a Shizo Lunar ZIP")
                val header = zip.getInputStream(descriptor).use { it.readNBytes(MAX_HEADER + 1) }
                require(header.size <= MAX_HEADER) { "catalog too large" }
                val parsed = parse(header, stage)
                require(entries.filterNot { it.isDirectory }.all { it.name == "shizo-addon.json" || it.name in parsed.files }) { "unlisted file in ZIP" }
                val installed = current
                val existingRoots = installed?.definitions?.associate { definition ->
                    definition.id to installed.roots["${definition.assetPath}/geometry.steve.json"]?.fileName.toString()
                }.orEmpty()
                require(parsed.definitions.none { definition ->
                    definition.id in existingRoots && existingRoots[definition.id] != parsed.hash
                }) { "conflicting cosmetic IDs; import only one version of each cosmetic" }
                var total = 0L
                for (file in parsed.files.values) {
                    check(!Thread.currentThread().isInterrupted) { "import interrupted" }
                    val entry = zip.getEntry(file.path) ?: error("missing asset")
                    require(!entry.isDirectory && entry.size == file.size) { "asset size mismatch" }
                    total += file.size
                    require(total <= MAX_PACK) { "expanded pack too large" }
                    val target = stage.resolve(file.path)
                    Files.createDirectories(target.parent)
                    val digest = MessageDigest.getInstance("SHA-256")
                    var count = 0L
                    zip.getInputStream(entry).use { input ->
                        Files.newOutputStream(target).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                check(!Thread.currentThread().isInterrupted) { "import interrupted" }
                                val n = input.read(buffer)
                                if (n < 0) break
                                count += n
                                require(count <= file.size) { "asset exceeds declared size" }
                                digest.update(buffer, 0, n)
                                output.write(buffer, 0, n)
                            }
                        }
                    }
                    require(count == file.size && digest.digest().hex() == file.sha256) { "asset checksum mismatch" }
                }
                Files.write(stage.resolve("shizo-addon.json"), header)
                val destination = root.resolve(parsed.hash)
                if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                    require(Files.isDirectory(destination, LinkOption.NOFOLLOW_LINKS)) { "invalid installed pack directory" }
                    verify(parse(header, destination))
                } else {
                    Files.move(stage, destination, StandardCopyOption.ATOMIC_MOVE)
                }
            }
        } finally {
            if (Files.exists(stage)) Files.walk(stage).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
        }
    }

    private fun loadInstalled(): Pair<LunarAssetPack, Int> {
        val definitions = mutableListOf<CosmeticDefinition>()
        val files = linkedMapOf<String, LunarAssetFile>()
        val roots = linkedMapOf<String, Path>()
        val hashes = mutableListOf<String>()
        val ids = hashSetOf<String>()
        var invalidPacks = 0
        if (Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) Files.list(root).use { dirs ->
            dirs.filter { hashPattern.matches(it.fileName.toString()) }.sorted().limit(201).forEach { dir ->
                try {
                    require(hashes.size < 200 && Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) { "invalid pack directory" }
                    val header = Files.newInputStream(dir.resolve("shizo-addon.json")).use { it.readNBytes(MAX_HEADER + 1) }
                    require(header.size <= MAX_HEADER && sha256(header) == dir.fileName.toString()) { "catalog changed" }
                    val pack = parse(header, dir)
                    require(pack.definitions.none { it.id in ids } && pack.files.keys.none(files::containsKey)) { "duplicate cosmetic IDs" }
                    require(definitions.size + pack.definitions.size <= 20_000 && files.size + pack.files.size <= 60_000) { "too many imported cosmetics" }
                    verify(pack)
                    hashes += pack.hash
                    definitions += pack.definitions
                    ids += pack.definitions.map { it.id }
                    files.putAll(pack.files)
                    roots.putAll(pack.roots)
                } catch (error: Exception) {
                    check(!Thread.currentThread().isInterrupted) { "verification interrupted" }
                    invalidPacks++
                    logger.warn("Skipping invalid Lunar pack: {}", error.message)
                }
            }
        }
        return LunarAssetPack(sha256(hashes.joinToString("\n").toByteArray()), definitions, files, roots) to invalidPacks
    }

    private fun parse(header: ByteArray, directory: Path): LunarAssetPack {
        val json = JsonParser.parseString(header.toString(Charsets.UTF_8)).asJsonObject
        require(json.get("format")?.asInt == 1 && json.get("addonFormat")?.asInt == 1) { "unsupported pack format" }
        val catalog = json.getAsJsonObject("catalog") ?: error("missing catalog")
        require(catalog.get("format")?.asInt == 1) { "unsupported catalog" }
        val assets = json.getAsJsonArray("files") ?: error("missing assets")
        require(assets.size() in 1..MAX_FILES) { "invalid asset count" }
        val files = linkedMapOf<String, LunarAssetFile>()
        var total = 0L
        for (value in assets) {
            val entry = value.asJsonObject
            val path = entry.get("path").asString
            val size = entry.get("size").asLong
            val hash = entry.get("sha256").asString
            require(path.length <= 240 && pathPattern.matches(path) && path.split('/').none { it == "." || it == ".." || it.isEmpty() }) { "invalid asset path" }
            require(size in 1..MAX_FILE && hashPattern.matches(hash)) { "invalid asset descriptor" }
            require(directory.resolve(path).normalize().startsWith(directory) && !files.containsKey(path)) { "duplicate or unsafe asset" }
            total += size
            require(total <= MAX_PACK) { "pack too large" }
            files[path] = LunarAssetFile(path, size, hash)
        }
        val entries = catalog.getAsJsonArray("cosmetics") ?: error("missing cosmetics")
        require(entries.size() in 1..10_000) { "invalid cosmetic count" }
        val ids = hashSetOf<String>()
        val definitions = entries.map { value ->
            val entry = value.asJsonObject
            val id = entry.get("id").asString
            val path = entry.get("assetPath").asString
            require(idPattern.matches(id) && id.length <= 96 && ids.add(id) && path == "lunar/${id.removePrefix("essential:lunar_")}") { "invalid cosmetic ID" }
            val slot = CosmeticSlot.fromProtocolName(entry.get("slot").asString) ?: error("unsupported cosmetic slot")
            val name = entry.get("displayName").asString.filterNot(Char::isISOControl).take(160)
            require(name.isNotBlank() && "$path/geometry.steve.json" in files && ("$path/texture.png" in files || "$path/texture.webp" in files)) { "missing geometry or texture" }
            val variants = entry.getAsJsonArray("variants")?.map { it.asString }.orEmpty()
            require(variants.size <= 128 && variants.distinct().size == variants.size && variants.all { it.matches(Regex("[a-z0-9._-]{1,80}")) && it != "." && it != ".." }) { "invalid variants" }
            val default = entry.get("defaultVariant")?.takeUnless { it.isJsonNull }?.asString
            require(default == null || default in variants) { "invalid default variant" }
            CosmeticDefinition(id, slot, name, variants, default, assetPath = path,
                hasAlexGeometry = entry.flag("hasAlex"), hasAnimations = "$path/animations.json" in files,
                hasTexture = true, hasEmissive = "$path/emissive.png" in files)
        }
        return LunarAssetPack(sha256(header), definitions, files, files.keys.associateWith { directory })
    }

    private fun verify(pack: LunarAssetPack) {
        val realRoot = pack.roots.values.first().toRealPath()
        for (file in pack.files.values) {
            check(!Thread.currentThread().isInterrupted) { "verification interrupted" }
            val path = pack.resolve(file.path) ?: error("missing installed asset")
            require(path.toRealPath().startsWith(realRoot) && Files.size(path) == file.size) { "invalid installed asset" }
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(path).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    check(!Thread.currentThread().isInterrupted) { "verification interrupted" }
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            require(digest.digest().hex() == file.sha256) { "installed asset checksum mismatch" }
        }
    }

    fun shutdown() {
        generation.incrementAndGet()
        worker.shutdownNow()
        busy.set(false)
    }

    private fun JsonObject.flag(name: String): Boolean = get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean == true
    private fun sha256(data: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(data).hex()
    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }
}
