package de.xclipsen.ircbridge

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonIOException
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import de.xclipsen.ircbridge.automation.travel.WarpMemory
import de.xclipsen.ircbridge.autominer.AutoMinerOptions
import de.xclipsen.ircbridge.autominer.CommissionMacroOptions
import de.xclipsen.ircbridge.autominer.RouteMinerOptions
import de.xclipsen.ircbridge.divan.DivanEndMode
import de.xclipsen.ircbridge.divan.DivanTools
import de.xclipsen.ircbridge.effects.EffectLevels
import de.xclipsen.ircbridge.effects.EffectSets
import de.xclipsen.ircbridge.fairysouls.FairySoulProfile
import de.xclipsen.ircbridge.fairysouls.FairySouls
import de.xclipsen.ircbridge.fairysouls.SoulLedger
import de.xclipsen.ircbridge.hideonleaf.HideonleafMacroOptions
import de.xclipsen.ircbridge.hideonleaf.HideonleafTargets
import de.xclipsen.ircbridge.minigame.client.MinigameProgress
import de.xclipsen.ircbridge.mobkill.MobKillingRule
import de.xclipsen.ircbridge.slayer.MaddoxFlow
import de.xclipsen.ircbridge.slayer.SlayerTiers
import de.xclipsen.ircbridge.spotify.SpotifyLyricsOptions
import net.fabricmc.loader.api.FabricLoader
import org.slf4j.Logger
import java.io.IOException
import java.io.Writer
import java.net.URI
import java.net.URISyntaxException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

class BridgeConfigManager(
	private val logger: Logger,
	/** The game's `config` folder; tests pass a temporary folder. */
	configDir: Path = FabricLoader.getInstance().configDir,
) {
	private val baseDir: Path = configDir.resolve("Xclipsen")
	private val sharedPath: Path = baseDir.resolve("config.json")
	private val playersDir: Path = baseDir.resolve("players")
	private val backupsDir: Path = baseDir.resolve("backups")
	private val legacyPaths: List<Path> = listOf(
		configDir.resolve("xclipsen-mod.json"),
		configDir.resolve("xclipsen-irc-bridge.json"),
	)
	private var activeProfileId: UUID? = null
	/** Migration backups that failed at load ([HIDEONLEAF_MACRO_BACKUP], [COMMISSION_MACRO_BACKUP], [AUTO_MINER_VEIN_BACKUP], [CAMPFIRE_SMOKE_BACKUP]): the first save tries them once more before it writes the files. */
	private val pendingMigrationBackups = ArrayList<String>()

	@Synchronized
	fun load(profileId: UUID): BridgeConfig {
		pendingMigrationBackups.clear()
		return try {
			Files.createDirectories(baseDir)
			Files.createDirectories(playersDir)
			migrateLegacyConfig()
			activeProfileId = profileId

			if (Files.notExists(sharedPath)) {
				val defaults = normalized(BridgeConfig())
				writePlayerConfig(profileId, defaults)
				writeSharedConfig(defaults)
				logger.info("Created shared config at {} and account data at {}", sharedPath, playerPath(profileId))
				defaults
			} else {
				val sharedJson = readJsonObject(sharedPath)
				if (sharedJson.schemaVersion() != CONFIG_SCHEMA_VERSION) {
					migrateToSharedConfig(profileId, sharedJson)
				}

				applyStagedRestores(profileId)

				val settingsJson = readJsonObject(sharedPath)
				val playerPath = playerPath(profileId)
				val accountJson = if (Files.exists(playerPath)) readJsonObject(playerPath) else JsonObject()
				val merged = mergeConfig(settingsJson, accountJson)
				val resetDraftWaypoints = merged.waypointFormatVersion != WAYPOINT_FORMAT_VERSION
				val migratedLegacyPestEsp = migrateLegacyPestEsp(settingsJson, merged)
				val migratedHideonleafMacro = migrateHideonleafMacroToggle(settingsJson, merged)
				val migratedDevBackend = migrateDevBackendDefault(settingsJson, merged)
				val migratedCommissionMacro = migrateCommissionMacro(settingsJson, merged)
				val migratedAutoMinerVein = migrateAutoMinerVein(settingsJson, merged)
				val migratedCampfireSmoke = migrateCampfireSmoke(settingsJson, merged)
				val normalized = normalized(merged)
				// A file cut off to nothing (a crash while writing) is no error to Gson.
				if (accountJson.size() == 0 && Files.exists(playerPath)) normalized.fairySoulProgress = savedFairySouls(profileId)
				// The macro and smoke migrations rewrite both files, so their previous state is kept first. Without that copy the files
				// stay as they are for now and the migrated value only applies in memory; the first save tries the copy once
				// more and then writes anyway, so a disk that keeps failing never blocks saving.
				val backups = listOfNotNull(
					HIDEONLEAF_MACRO_BACKUP.takeIf { migratedHideonleafMacro },
					COMMISSION_MACRO_BACKUP.takeIf { migratedCommissionMacro },
					AUTO_MINER_VEIN_BACKUP.takeIf { migratedAutoMinerVein },
					CAMPFIRE_SMOKE_BACKUP.takeIf { migratedCampfireSmoke },
				)
				backups.filterNotTo(pendingMigrationBackups) { backupBeforeMigration(it, profileId) }
				val backupKept = pendingMigrationBackups.isEmpty()
				val migrated = migratedLegacyPestEsp || migratedHideonleafMacro || migratedDevBackend || migratedCommissionMacro ||
					migratedAutoMinerVein || migratedCampfireSmoke
				if (backupKept && (resetDraftWaypoints || migrated || Files.notExists(playerPath))) {
					writePlayerConfig(profileId, normalized)
					writeSharedConfig(normalized)
					if (resetDraftWaypoints) logger.info("Removed incompatible draft waypoint data")
					if (migratedLegacyPestEsp) logger.info("Migrated legacy Pest ESP configuration")
					if (migratedHideonleafMacro) logger.info("Migrated the Hideonleaf Macro toggle from the Hideonleaf Helper")
					if (migratedDevBackend) logger.info("Moved the developer mode backend from the old local default to {}", DEFAULT_DEV_BACKEND_BASE_URL)
					if (migratedCommissionMacro) logger.info("Moved the Auto Miner's Commissions settings to the Commission Macro")
					if (migratedAutoMinerVein) logger.info("Dropped the Auto Miner's Preset, Targets and Custom Blocks (it works one vein now)")
					if (migratedCampfireSmoke) logger.info("Moved Hide Campfire Smoke from Foraging Cleanup to the Particle Manager")
				}
				backupDaily(profileId)
				normalized
			}
		} catch (exception: Exception) {
			logger.error("Failed to load config for profile {}", profileId, exception)
			backupUnreadable(profileId)
			normalized(BridgeConfig()).also { it.fairySoulProgress = savedFairySouls(profileId) }
		}
	}

	@Throws(IOException::class)
	@Synchronized
	fun save(config: BridgeConfig) {
		val profileId = activeProfileId ?: throw IOException("Cannot save account data without an active profile UUID")
		pendingMigrationBackups.forEach { backupBeforeMigration(it, profileId) }
		pendingMigrationBackups.clear()
		val value = normalized(config)
		writePlayerConfig(profileId, value)
		writeSharedConfig(value)
	}

	/** What the backup in the mod backend holds of the files as they are on disk, or null without the file. */
	internal fun snapshot(kind: SettingsSnapshot.Kind, profileId: UUID): JsonObject? {
		val path = snapshotSource(kind, profileId)
		val source = synchronized(this) { if (Files.exists(path)) readJsonObject(path) else null }
		return source?.let { SettingsSnapshot.of(kind, it) }
	}

	/** The file [snapshot] reads, e.g. to see by its time whether anything changed. */
	internal fun snapshotSource(kind: SettingsSnapshot.Kind, profileId: UUID): Path =
		if (kind == SettingsSnapshot.Kind.SETTINGS) sharedPath else playerPath(profileId)

	/**
	 * Lays [data], a backup from the mod backend, beside the config. The next start takes it over ([load]), because the
	 * running game holds the settings and the progress in memory and would write them over it.
	 */
	@Throws(IOException::class)
	@Synchronized
	internal fun stageRestore(kind: SettingsSnapshot.Kind, profileId: UUID, data: JsonObject) =
		writeJsonAtomically(stagedRestore(kind, profileId), SettingsSnapshot.of(kind, data))

	internal fun stagedRestore(kind: SettingsSnapshot.Kind, profileId: UUID): Path =
		baseDir.resolve("restore").resolve(if (kind == SettingsSnapshot.Kind.SETTINGS) "settings.json" else "account-${profileId.toString().lowercase(Locale.ROOT)}.json")

	/** Puts a staged backup into the files before they are read; the files as they were go to `backups/`. */
	private fun applyStagedRestores(profileId: UUID) {
		for (kind in SettingsSnapshot.Kind.entries) {
			val staged = stagedRestore(kind, profileId)
			if (!Files.exists(staged)) continue
			try {
				val path = snapshotSource(kind, profileId)
				val data = readJsonObject(staged)
				if (!backupBeforeMigration("$RESTORE_BACKUP-${LocalDateTime.now().format(BACKUP_TIMESTAMP_FORMAT)}", profileId)) throw IOException("No backup of the files as they are")
				val current = if (Files.exists(path)) readJsonObject(path) else JsonObject().apply { addProperty(SCHEMA_VERSION_FIELD, CONFIG_SCHEMA_VERSION) }
				writeJsonAtomically(path, SettingsSnapshot.restore(kind, current, data))
				Files.delete(staged)
				logger.info("Took over the {} backup from the mod backend", kind.id)
			} catch (exception: Exception) {
				logger.warn("Could not take over the {} backup; the files stay as they are", kind.id, exception)
				runCatching { Files.move(staged, staged.resolveSibling("${staged.fileName}.failed"), StandardCopyOption.REPLACE_EXISTING) }
			}
		}
	}

	fun path(): Path = sharedPath

	fun sharedPath(): Path = sharedPath

	fun credentialPath(): Path = baseDir.resolve("credentials.json")

	fun activeProfileId(): UUID? = activeProfileId

	/** Patch only the visitor tracker fields so a background save cannot replace newer GUI settings. */
	@Synchronized
	fun saveVisitorLogbook(profileId: UUID, progress: Map<String, Boolean>, spokenTo: List<String>) {
		val path = playerPath(profileId)
		val player = if (Files.exists(path)) readJsonObject(path) else JsonObject()
		player.add("visitorLogbookProgress", GSON.toJsonTree(VisitorCatalog.normalizeProgress(progress)))
		player.add("visitorSpokenTo", GSON.toJsonTree(VisitorCatalog.normalizeSpokenTo(spokenTo)))
		writeJsonAtomically(path, player)
	}

	/** Patch only the daily task progress so a background save cannot replace newer GUI settings. */
	@Synchronized
	fun saveDailiesProgress(profileId: UUID, progress: Map<String, DailyProgress>) {
		val path = playerPath(profileId)
		val player = if (Files.exists(path)) readJsonObject(path) else JsonObject()
		player.add("dailiesProgress", GSON.toJsonTree(DailiesCatalog.normalizeProgress(progress)))
		writeJsonAtomically(path, player)
	}

	/** Patch only the minigame progress so a background save cannot replace newer GUI settings. */
	@Synchronized
	fun saveMinigameProgress(profileId: UUID, progress: MinigameProgress) {
		val path = playerPath(profileId)
		val player = if (Files.exists(path)) readJsonObject(path) else JsonObject()
		player.add(MINIGAME_PROGRESS_FIELD, GSON.toJsonTree(MinigameProgress.normalize(progress)))
		writeJsonAtomically(path, player)
	}

	/** Patch only the found Fairy Souls so a background save cannot replace newer GUI settings. */
	@Synchronized
	fun saveFairySoulProgress(profileId: UUID, progress: Map<String, FairySoulProfile>) {
		val path = playerPath(profileId)
		val player = if (Files.exists(path)) readOrSetAside(path) else JsonObject()
		player.add(FAIRY_SOUL_PROGRESS_FIELD, GSON.toJsonTree(FairySoulProfile.normalizeAll(progress)))
		writeJsonAtomically(path, player)
	}

	fun normalize(config: BridgeConfig): BridgeConfig = normalized(config)

	private fun migrateLegacyConfig() {
		if (Files.exists(sharedPath)) {
			return
		}

		val legacyPath = legacyPaths.firstOrNull(Files::exists) ?: return
		Files.move(legacyPath, sharedPath)
		logger.info("Migrated legacy config {} to {}", legacyPath, sharedPath)
	}

	/**
	 * Moves flat (no schema) and per-account (schema 1) configs to shared settings. The settings of the account that
	 * is active during the update become the shared settings; every previous file is kept under `backups/`.
	 */
	private fun migrateToSharedConfig(profileId: UUID, sharedJson: JsonObject) {
		val backupDir = backupsDir.resolve("pre-shared-config")
		if (Files.notExists(backupDir)) copyConfigFiles(backupDir, includeAllPlayers = true)

		val source = if (sharedJson.schemaVersion() == PER_ACCOUNT_SCHEMA_VERSION) {
			// A first-time account has no settings yet, so fall back to the most recently saved account.
			val playerPath = playerPath(profileId).takeIf(Files::exists) ?: newestPlayerFile()
			val playerJson = playerPath?.let(::readJsonObject) ?: JsonObject()
			playerJson.deepCopy().apply {
				remove(SCHEMA_VERSION_FIELD)
				for (field in INFRASTRUCTURE_FIELDS) sharedJson.get(field)?.let { add(field, it.deepCopy()) }
			}
		} else {
			sharedJson
		}
		val migratedConfig = GSON.fromJson(source, BridgeConfig::class.java)
		migrateLegacyPestEsp(source, migratedConfig)
		migrateHideonleafMacroToggle(source, migratedConfig)
		migrateDevBackendDefault(source, migratedConfig)
		migrateCommissionMacro(source, migratedConfig)
		migrateAutoMinerVein(source, migratedConfig)
		migrateCampfireSmoke(source, migratedConfig)
		val normalizedConfig = normalized(migratedConfig)
		// Commit the shared schema last so an interrupted migration is retried safely.
		writePlayerConfig(profileId, normalizedConfig)
		writeSharedConfig(normalizedConfig)
		logger.info("Migrated config to shared settings from profile {} and preserved backups at {}", profileId, backupDir)
	}

	/**
	 * Keeps the files a migration is about to rewrite, once, under `backups/[name]`: the shared settings without the IRC
	 * token and the account file of [profileId]. The copy is made in a staging folder and then renamed, so an interrupted
	 * copy is retried instead of passing for the backup. False when the copy could not be made.
	 */
	internal fun backupBeforeMigration(name: String, profileId: UUID): Boolean {
		val backupDir = backupsDir.resolve(name)
		if (Files.exists(backupDir)) return true
		val staging = backupsDir.resolve("$name.tmp")
		return try {
			// A staging folder left by a failed attempt may hold another profile's file: start from an empty one.
			deleteTree(staging)
			copyConfigFiles(staging, includeAllPlayers = false, profileId = profileId)
			Files.move(staging, backupDir, StandardCopyOption.ATOMIC_MOVE)
			logger.info("Preserved the config files before the migration at {}", backupDir)
			true
		} catch (exception: IOException) {
			logger.warn("Could not back up the config files to {}; leaving them unchanged", backupDir, exception)
			try {
				deleteTree(staging)
			} catch (_: IOException) {
			}
			false
		}
	}

	/** Deletes [path] and everything below it, if it exists; symbolic links are deleted, never followed. */
	private fun deleteTree(path: Path) {
		if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
		Files.walk(path).use { paths -> paths.sorted(Comparator.reverseOrder()).toList() }.forEach(Files::deleteIfExists)
	}

	/** Keeps one copy of the shared settings and of the account's progress per day so a broken or unwanted file can be restored. */
	private fun backupDaily(profileId: UUID) {
		backupDaily("config", sharedPath)
		backupDaily("$PLAYER_BACKUP_PREFIX$profileId", playerPath(profileId))
	}

	private fun backupDaily(name: String, source: Path) {
		try {
			val dailyDir = backupsDir.resolve("daily")
			Files.createDirectories(dailyDir)
			val today = dailyDir.resolve("$name-${LocalDate.now()}.json")
			if (Files.exists(today) || Files.notExists(source)) return
			val content = readJsonObject(source)
			if (content.size() == 0) return
			writeJsonAtomically(today, withoutSecrets(content))
			val pattern = Regex(Regex.escape(name) + DAILY_BACKUP_SUFFIX)
			Files.list(dailyDir).use { files ->
				files.filter { it.fileName.toString().matches(pattern) }
					.sorted(Comparator.reverseOrder())
					.toList()
			}.drop(DAILY_BACKUP_LIMIT).forEach(Files::deleteIfExists)
		} catch (exception: IOException) {
			logger.warn("Could not write the daily config backup", exception)
		}
	}

	/** A failed load continues with defaults that the next save would write over the real files, so keep them first. */
	private fun backupUnreadable(profileId: UUID) {
		try {
			val stamp = LocalDateTime.now().format(BACKUP_TIMESTAMP_FORMAT)
			val backupDir = copyConfigFiles(backupsDir.resolve("unreadable-$stamp"), includeAllPlayers = false, profileId = profileId)
			logger.warn("Preserved the unreadable config files at {}", backupDir)
		} catch (exception: Exception) {
			logger.error("Could not back up the unreadable config files", exception)
		}
	}

	/**
	 * The JSON in [path] for a save that must not wait for the next save of the settings. A file with broken JSON goes to the
	 * backups and an empty object takes its place. A disk error is thrown: the file may be fine.
	 */
	private fun readOrSetAside(path: Path): JsonObject {
		// Read first, parse then: Gson reports a failed read and broken JSON as the same exception, with an IOException in both.
		val text = String(Files.readAllBytes(path), Charsets.UTF_8)
		return try {
			GSON.fromJson(text, JsonObject::class.java) ?: JsonObject()
		} catch (exception: JsonParseException) {
			val stamp = LocalDateTime.now().format(BACKUP_TIMESTAMP_FORMAT)
			val copy = backupsDir.resolve("unreadable-$stamp").resolve("players").resolve(path.fileName)
			Files.createDirectories(copy.parent)
			Files.copy(path, copy, StandardCopyOption.REPLACE_EXISTING)
			logger.warn("{} is broken and starts anew; a copy is at {}", path, copy, exception)
			JsonObject()
		}
	}

	/**
	 * The found Fairy Souls of an account whose files could not be read: from its own file when that one is fine, else from its
	 * newest backup. Only they are brought back; it takes weeks to find them again.
	 */
	private fun savedFairySouls(profileId: UUID): MutableMap<String, FairySoulProfile> {
		val own = playerPath(profileId)
		val daily = "$PLAYER_BACKUP_PREFIX$profileId-"
		val backups = try {
			Files.walk(backupsDir, BACKUP_DEPTH).use { files ->
				files.filter { it.fileName == own.fileName || it.fileName.toString().startsWith(daily) }.toList()
			}.sortedByDescending { Files.getLastModifiedTime(it) }
		} catch (_: Exception) {
			emptyList()
		}
		for (file in listOf(own) + backups) {
			val saved = runCatching {
				val field = JsonObject().apply { add(FAIRY_SOUL_PROGRESS_FIELD, readJsonObject(file).get(FAIRY_SOUL_PROGRESS_FIELD)) }
				FairySoulProfile.normalizeAll(GSON.fromJson(field, BridgeConfig::class.java).fairySoulProgress)
			}.getOrNull()
			if (saved.isNullOrEmpty()) continue
			if (file != own) saved.values.forEach(SoulLedger::restored)
			logger.info("Took the found Fairy Souls from {}", file)
			return saved
		}
		return mutableMapOf()
	}

	private fun copyConfigFiles(target: Path, includeAllPlayers: Boolean, profileId: UUID? = null): Path {
		Files.createDirectories(target.resolve("players"))
		if (Files.exists(sharedPath)) {
			// Copy the raw bytes when the JSON itself is broken; otherwise strip the IRC token from the extra copy.
			val sharedJson = runCatching { readJsonObject(sharedPath) }.getOrNull()
			if (sharedJson != null) writeJsonAtomically(target.resolve(sharedPath.fileName), withoutSecrets(sharedJson))
			else Files.copy(sharedPath, target.resolve(sharedPath.fileName), StandardCopyOption.REPLACE_EXISTING)
		}
		val players = if (includeAllPlayers) {
			Files.list(playersDir).use { files -> files.filter { it.fileName.toString().endsWith(".json") }.toList() }
		} else {
			listOfNotNull(profileId?.let(::playerPath)?.takeIf(Files::exists))
		}
		players.forEach { Files.copy(it, target.resolve("players").resolve(it.fileName), StandardCopyOption.REPLACE_EXISTING) }
		return target
	}

	private fun newestPlayerFile(): Path? =
		Files.list(playersDir).use { files ->
			files.filter { it.fileName.toString().endsWith(".json") }
				.toList()
				.maxByOrNull { Files.getLastModifiedTime(it) }
		}

	private fun withoutSecrets(value: JsonObject): JsonObject = value.deepCopy().apply { remove(SECRET_FIELD) }

	private fun JsonObject.schemaVersion(): Int? = runCatching { get(SCHEMA_VERSION_FIELD)?.asInt }.getOrNull()

	private fun mergeConfig(settings: JsonObject, account: JsonObject): BridgeConfig {
		val merged = GSON.toJsonTree(BridgeConfig()).asJsonObject
		for ((field, value) in settings.entrySet()) {
			if (field != SCHEMA_VERSION_FIELD && field != DEV_BACKEND_DEFAULT_FIELD && field !in ACCOUNT_FIELDS) {
				merged.add(field, value.deepCopy())
			}
		}
		for (field in ACCOUNT_FIELDS) {
			account.get(field)?.let { merged.add(field, it.deepCopy()) }
		}
		return GSON.fromJson(merged, BridgeConfig::class.java)
	}

	private fun migrateLegacyPestEsp(source: JsonObject, config: BridgeConfig): Boolean {
		val legacyFieldsPresent = LEGACY_PEST_ESP_FIELDS.any(source::has)
		if (!legacyFieldsPresent || source.booleanOrDefault(LEGACY_PEST_ESP_ENABLED, false) != true) return legacyFieldsPresent
		val existingRules = config.espRules.orEmpty()
		if (existingRules.any {
			it.kind() == EspTargetKind.HYPIXEL_MOB && EspHypixelMobGroup.fromId(it.filterValue) == EspHypixelMobGroup.PESTS
		}) return true
		if (existingRules.size >= EspRule.MAX_RULES) {
			logger.warn("Could not migrate enabled legacy Pest ESP because the Custom ESP rule limit was reached")
			return true
		}

		val pestRule = EspRuleTemplate.PESTS.create().also { rule ->
			rule.tracerEnabled = source.booleanOrDefault(LEGACY_PEST_ESP_TRACER, true)
			rule.colorHex = ClientColor.normalize(source.stringOrNull(LEGACY_PEST_ESP_COLOR), rule.colorHex)
		}
		config.espRules = existingRules.toMutableList().apply { add(pestRule) }
		config.espModuleEnabled = true
		return true
	}

	/** Sets the Hideonleaf Macro toggle of a config saved before the module existed; true when [source] lacked it. */
	private fun migrateHideonleafMacroToggle(source: JsonObject, config: BridgeConfig): Boolean {
		config.hideonleafMacroEnabled = hideonleafMacroEnabledFromLegacy(source) ?: return false
		return true
	}

	/** Moves the developer mode backend of settings saved with the old local default to the test server; true when it did. */
	private fun migrateDevBackendDefault(source: JsonObject, config: BridgeConfig): Boolean {
		config.devBackendBaseUrl = devBackendBaseUrlFromLegacy(source) ?: return false
		return true
	}

	/** Moves the Auto Miner's Commissions settings to the Commission Macro module ([commissionMacroFromLegacy]); true when it did. */
	private fun migrateCommissionMacro(source: JsonObject, config: BridgeConfig): Boolean = commissionMacroFromLegacy(source, config)

	/** Drops the Auto Miner's Preset, Targets and Custom Blocks ([autoMinerVeinFromLegacy]); true when [source] had them. */
	private fun migrateAutoMinerVein(source: JsonObject, config: BridgeConfig): Boolean = autoMinerVeinFromLegacy(source, config)

	/** Moves Foraging Cleanup's Hide Campfire Smoke to the Particle Manager ([campfireSmokeFromLegacy]); true when [source] had it. */
	private fun migrateCampfireSmoke(source: JsonObject, config: BridgeConfig): Boolean = campfireSmokeFromLegacy(source, config)

	private fun JsonObject.booleanOrDefault(field: String, fallback: Boolean): Boolean =
		runCatching { get(field)?.asBoolean }.getOrNull() ?: fallback

	private fun JsonObject.stringOrNull(field: String): String? =
		runCatching { get(field)?.asString }.getOrNull()

	private fun writeSharedConfig(config: BridgeConfig) {
		val source = GSON.toJsonTree(config).asJsonObject
		val output = JsonObject().apply {
			addProperty(SCHEMA_VERSION_FIELD, CONFIG_SCHEMA_VERSION)
			addProperty(DEV_BACKEND_DEFAULT_FIELD, DEFAULT_DEV_BACKEND_BASE_URL)
			for ((field, value) in source.entrySet()) {
				if (field !in ACCOUNT_FIELDS) {
					add(field, value.deepCopy())
				}
			}
		}
		writeJsonAtomically(sharedPath, output)
	}

	private fun writePlayerConfig(profileId: UUID, config: BridgeConfig) {
		val source = GSON.toJsonTree(config).asJsonObject
		val output = JsonObject().apply {
			addProperty(SCHEMA_VERSION_FIELD, CONFIG_SCHEMA_VERSION)
			for (field in ACCOUNT_FIELDS) {
				source.get(field)?.let { add(field, it.deepCopy()) }
			}
		}
		writeJsonAtomically(playerPath(profileId), output)
	}

	private fun readJsonObject(path: Path): JsonObject =
		Files.newBufferedReader(path).use { reader ->
			GSON.fromJson(reader, JsonObject::class.java) ?: JsonObject()
		}

	private fun writeJsonAtomically(path: Path, value: JsonObject) {
		Files.createDirectories(path.parent)
		val temporaryPath = path.resolveSibling("${path.fileName}.tmp")
		try {
			Files.newBufferedWriter(temporaryPath).use { writer -> writeJson(writer, value) }
			try {
				Files.move(
					temporaryPath,
					path,
					StandardCopyOption.ATOMIC_MOVE,
					StandardCopyOption.REPLACE_EXISTING,
				)
			} catch (_: AtomicMoveNotSupportedException) {
				Files.move(temporaryPath, path, StandardCopyOption.REPLACE_EXISTING)
			}
		} finally {
			Files.deleteIfExists(temporaryPath)
		}
	}

	private fun playerPath(profileId: UUID): Path = playersDir.resolve("${profileId.toString().lowercase(Locale.ROOT)}.json")

	private fun normalized(config: BridgeConfig?): BridgeConfig {
		val value = config ?: BridgeConfig()
		value.backendBaseUrl = MOD_BACKEND_BASE_URL
		value.minigameBackendBaseUrl = MOD_BACKEND_BASE_URL
		value.devBackendBaseUrl = normalizeServerBaseUrl(value.devBackendBaseUrl, DEFAULT_DEV_BACKEND_BASE_URL)
		value.ircServerBaseUrl = normalizeConfiguredIrcServerBaseUrl(value.ircServerBaseUrl)
		value.backendAuthToken = normalizeAuthToken(value.backendAuthToken)
		value.linkedDiscordDisplayName = normalizedTemplate(value.linkedDiscordDisplayName, "")
		value.ircCommandFormat = normalizedTemplate(value.ircCommandFormat, "[IRC] <%player%> %message%")
		value.backendPollIntervalMs = max(500L, min(60_000L, value.backendPollIntervalMs))
		value.shulkerGlowColorHex = normalizedHexColor(value.shulkerGlowColorHex, "#36C5F0")
		value.shulkerProjectileGlowColorHex = normalizedHexColor(value.shulkerProjectileGlowColorHex, "#FF4D4D")
		value.shulkerTracerLineColorHex = normalizedHexColor(value.shulkerTracerLineColorHex, "#36C5F0")
		value.shulkerTracerLineMode = if (value.shulkerTracerLineEnabled) value.shulkerTracerLineMode.coerceIn(0, 3) else 0
		value.shulkerTracerLineEnabled = value.shulkerTracerLineMode > 0
		value.shulkerTracerLineWidth = value.shulkerTracerLineWidth.coerceIn(1.0f, 8.0f)
		value.hideonleafLostFightAlertSoundId = SoundCatalog.normalizeSoundId(value.hideonleafLostFightAlertSoundId)
		value.hideonleafLostFightAlertSoundVolume = value.hideonleafLostFightAlertSoundVolume.coerceIn(0.0f, 2.0f)
		value.hideonleafLostFightAlertSoundPitch = value.hideonleafLostFightAlertSoundPitch.coerceIn(0.1f, 2.0f)
		value.hideonleafSpawnPoints = HideonleafTargets.normalize(value.hideonleafSpawnPoints)
		value.hideonleafMacroVariationPercent = value.hideonleafMacroVariationPercent.coerceIn(0, HideonleafMacroOptions.MAX_VARIATION_PERCENT)
		value.hideonleafMacroLookSpeedPercent = value.hideonleafMacroLookSpeedPercent
			.coerceIn(HideonleafMacroOptions.MIN_LOOK_SPEED_PERCENT, HideonleafMacroOptions.MAX_LOOK_SPEED_PERCENT)
		value.hideonleafMacroMaxRuntimeMinutes = value.hideonleafMacroMaxRuntimeMinutes.coerceIn(0, HideonleafMacroOptions.MAX_RUNTIME_LIMIT_MINUTES)
		value.hideonleafMacroClickDistance = HideonleafMacroOptions.clickDistanceOf(value.hideonleafMacroClickDistance)
		value.hideonleafMacroFailsafeAlertSoundId = SoundCatalog.normalizeSoundId(value.hideonleafMacroFailsafeAlertSoundId)
		value.hideonleafMacroFailsafeAlertSoundVolume = value.hideonleafMacroFailsafeAlertSoundVolume.takeIf(Float::isFinite)?.coerceIn(0.0f, 2.0f) ?: 1.0f
		value.hideonleafMacroFailsafeAlertSoundPitch = value.hideonleafMacroFailsafeAlertSoundPitch.takeIf(Float::isFinite)?.coerceIn(0.1f, 2.0f) ?: 1.0f
		value.duplicoEspModuleEnabled = normalizedBoolean(value.duplicoEspModuleEnabled)
		value.hideyhoEspModuleEnabled = normalizedBoolean(value.hideyhoEspModuleEnabled)
		value.safariEspMode = SafariEspMode.normalize(value.safariEspMode)
		value.svenSolverColorHex = normalizedHexColor(value.svenSolverColorHex, SvenSolverFeature.DEFAULT_COLOR_HEX)
		value.svenSolverBoxStyle = EspBoxStyle.from(value.svenSolverBoxStyle).serializedName
		value.chScannerBoxStyle = EspBoxStyle.from(value.chScannerBoxStyle).serializedName
		value.divanMacroEndMode = DivanEndMode.from(value.divanMacroEndMode).serializedName
		value.divanMacroBackpackFrom = value.divanMacroBackpackFrom.coerceIn(DivanTools.MIN_BACKPACK, DivanTools.MAX_BACKPACK)
		value.divanMacroBackpackTo = value.divanMacroBackpackTo.coerceIn(DivanTools.MIN_BACKPACK, DivanTools.MAX_BACKPACK)
		value.divanMacroMaxRuntimeMinutes = value.divanMacroMaxRuntimeMinutes.coerceIn(0, DivanTools.MAX_RUNTIME_MINUTES)
		value.divanMacroAlarmSoundId = SoundCatalog.normalizeSoundId(value.divanMacroAlarmSoundId)
		value.divanMacroAlarmSoundVolume = value.divanMacroAlarmSoundVolume.takeIf(Float::isFinite)?.coerceIn(0.0f, 2.0f) ?: 1.0f
		value.divanMacroAlarmSoundPitch = value.divanMacroAlarmSoundPitch.takeIf(Float::isFinite)?.coerceIn(0.1f, 2.0f) ?: 1.0f
		value.mobKillingRules = MobKillingRule.normalize(value.mobKillingRules)
		value.mobKillingWeaponSlot = value.mobKillingWeaponSlot.coerceIn(1, 9)
		value.mobKillingHealSlot = value.mobKillingHealSlot.coerceIn(0, 9)
		value.mobKillingHealBelowPercent = value.mobKillingHealBelowPercent.coerceIn(10, 90)
		value.mobKillingBlowgunSlot = value.mobKillingBlowgunSlot.coerceIn(0, 9)
		value.mobKillingSlayerTier = value.mobKillingSlayerTier.coerceIn(SlayerTiers.MIN, SlayerTiers.MAX)
		value.mobKillingBossWeaponSlot = value.mobKillingBossWeaponSlot.coerceIn(0, 9)
		value.mobKillingMinibossWeaponSlot = value.mobKillingMinibossWeaponSlot.coerceIn(0, 9)
		value.mobKillingSlayerMinPurse = value.mobKillingSlayerMinPurse.coerceIn(0, MaddoxFlow.MOST_MIN_PURSE)
		value.mobKillingAlarmSoundId = SoundCatalog.normalizeSoundId(value.mobKillingAlarmSoundId)
		value.mobKillingAlarmSoundVolume = value.mobKillingAlarmSoundVolume.takeIf(Float::isFinite)?.coerceIn(0.0f, 2.0f) ?: 1.0f
		value.mobKillingAlarmSoundPitch = value.mobKillingAlarmSoundPitch.takeIf(Float::isFinite)?.coerceIn(0.1f, 2.0f) ?: 1.0f
		value.autoFairySoulsIslandsOff = FairySouls.known(value.autoFairySoulsIslandsOff)
		value.autoFairySoulsAlarmSoundId = SoundCatalog.normalizeSoundId(value.autoFairySoulsAlarmSoundId)
		value.autoFairySoulsAlarmSoundVolume = value.autoFairySoulsAlarmSoundVolume.takeIf(Float::isFinite)?.coerceIn(0.0f, 2.0f) ?: 1.0f
		value.autoFairySoulsAlarmSoundPitch = value.autoFairySoulsAlarmSoundPitch.takeIf(Float::isFinite)?.coerceIn(0.1f, 2.0f) ?: 1.0f
		value.timeChangerMode = value.timeChangerMode.coerceIn(0, ClientTimeChanger.modeCount - 1)
		value.spotifyLyricsOffsetMs = SpotifyLyricsOptions.normalizeOffset(value.spotifyLyricsOffsetMs)
		value.spotifyLyricsVisibleLines = SpotifyLyricsOptions.normalizeVisibleLines(value.spotifyLyricsVisibleLines)
		value.autoExperimentsClickDelayMs = value.autoExperimentsClickDelayMs.coerceIn(50, 5_000)
		value.autoExperimentsDelayVarietyMs = value.autoExperimentsDelayVarietyMs.coerceIn(0, 5_000)
		value.highClassDiceTrackerEnabled = normalizedBoolean(value.highClassDiceTrackerEnabled)
		value.autoExperimentsSerumCount = value.autoExperimentsSerumCount.coerceIn(0, 3)
		value.autoExperimentsRenewalCount = value.autoExperimentsRenewalCount.coerceIn(0, 3)
		value.dungeonDoorMode = value.dungeonDoorMode.coerceIn(0, MortDoorBarrierFeature.modeCount - 1)
		value.mousematModuleEnabled = normalizedBoolean(value.mousematModuleEnabled)
		value.mousematAutoLockEnabled = normalizedBoolean(value.mousematAutoLockEnabled)
		value.mousematUnlockOnHotbarChange = normalizedBoolean(value.mousematUnlockOnHotbarChange)
		value.mousematFarmingKeybindsEnabled = normalizedBoolean(value.mousematFarmingKeybindsEnabled)
		value.mousematFarmingKeybindsIncludeMousemat = normalizedBoolean(value.mousematFarmingKeybindsIncludeMousemat)
		value.mousematFarmingKeybindsIncludeSunsGrasp = normalizedBoolean(value.mousematFarmingKeybindsIncludeSunsGrasp)
		value.mousematFarmingKeybindsExcludeBarn = normalizedBoolean(value.mousematFarmingKeybindsExcludeBarn)
		MousematFarmingKeybinds.normalizeConfig(value)
		value.pestTimerModuleEnabled = normalizedBoolean(value.pestTimerModuleEnabled)
		value.pestTimerWarnSeconds = value.pestTimerWarnSeconds.coerceIn(PestTimerFeature.MIN_WARN_SECONDS, PestTimerFeature.MAX_WARN_SECONDS)
		value.pestTimerCustomCooldownEnabled = normalizedBoolean(value.pestTimerCustomCooldownEnabled)
		value.pestTimerFinneganEnabled = normalizedBoolean(value.pestTimerFinneganEnabled)
		// Cooldowns below the gear-only minimum are only reachable with Finnegan, so such saved values keep the perk on.
		if (!value.pestTimerFinneganEnabled && value.pestTimerCustomCooldownSeconds < PestTimerFeature.MIN_COOLDOWN_SECONDS) {
			value.pestTimerFinneganEnabled = true
		}
		value.pestTimerCustomCooldownSeconds = PestTimerFeature.normalizeCooldownSeconds(value.pestTimerCustomCooldownSeconds, value.pestTimerFinneganEnabled)
		value.pestTimerRepeatUntilLoadout = normalizedBoolean(value.pestTimerRepeatUntilLoadout)
		value.pestTimerHudEnabled = normalizedBoolean(value.pestTimerHudEnabled)
		value.pestTimerTitleEnabled = normalizedBoolean(value.pestTimerTitleEnabled)
		value.pestTimerSpawnAlertEnabled = normalizedBoolean(value.pestTimerSpawnAlertEnabled)
		value.autoSetSpawnModuleEnabled = normalizedBoolean(value.autoSetSpawnModuleEnabled)
		value.autoSetSpawnPlots = AutoSetSpawnFeature.normalizePlots(value.autoSetSpawnPlots)
		value.autoSetSpawnHeights = AutoSetSpawnFeature.normalizeHeights(value.autoSetSpawnHeights)
		value.pestTimerSoundId = SoundCatalog.normalizeSoundId(value.pestTimerSoundId)
		value.pestTimerSoundVolume = value.pestTimerSoundVolume.takeIf(Float::isFinite)?.coerceIn(0.0f, 2.0f) ?: 1.0f
		value.pestTimerSoundPitch = value.pestTimerSoundPitch.takeIf(Float::isFinite)?.coerceIn(0.1f, 2.0f) ?: 1.0f
		value.visitorHelperModuleEnabled = normalizedBoolean(value.visitorHelperModuleEnabled)
		value.visitorHelperEspEnabled = normalizedBoolean(value.visitorHelperEspEnabled)
		value.visitorHelperTracerEnabled = normalizedBoolean(value.visitorHelperTracerEnabled)
		value.visitorHelperNearestTracerOnly = normalizedBoolean(value.visitorHelperNearestTracerOnly)
		value.visitorHelperLogbookChecksEnabled = normalizedBoolean(value.visitorHelperLogbookChecksEnabled)
		value.visitorHelperIncludeUnknown = normalizedBoolean(value.visitorHelperIncludeUnknown)
		value.visitorLogbookProgress = VisitorCatalog.normalizeProgress(value.visitorLogbookProgress)
		value.visitorSpokenTo = VisitorCatalog.normalizeSpokenTo(value.visitorSpokenTo)
		value.waypointsModuleEnabled = normalizedBoolean(value.waypointsModuleEnabled)
		if (value.waypointFormatVersion != WAYPOINT_FORMAT_VERSION) {
			value.waypointGroups = mutableListOf()
			value.waypointFormatVersion = WAYPOINT_FORMAT_VERSION
		}
		value.waypointGroups = WaypointFeature.normalizeGroups(value.waypointGroups)
		value.waypointDefaultType = XclipsenWaypointType.from(value.waypointDefaultType).serializedName
		value.waypointRenderLine = normalizedBoolean(value.waypointRenderLine)
		value.waypointLineColorHex = normalizedHexColor(value.waypointLineColorHex, "#00FF00")
		value.waypointLineAlpha = value.waypointLineAlpha.takeIf(Float::isFinite)?.coerceIn(0.0f, 1.0f) ?: 1.0f
		value.waypointLineWidth = value.waypointLineWidth.takeIf(Float::isFinite)?.coerceIn(1.0f, 15.0f) ?: 5.0f
		value.waypointAllowSkipping = normalizedBoolean(value.waypointAllowSkipping)
		value.waypointAllowGoingBackwards = normalizedBoolean(value.waypointAllowGoingBackwards)
		value.waypointActivationRadius = value.waypointActivationRadius.takeIf(Float::isFinite)?.coerceIn(1.0f, 10.0f) ?: 2.0f
		value.waypointChatEnabled = normalizedBoolean(value.waypointChatEnabled)
		value.waypointEtherwarpEnabled = normalizedBoolean(value.waypointEtherwarpEnabled)
		value.waypointEtherwarpColorHex = normalizedHexColor(value.waypointEtherwarpColorHex, "#B04DFF")
		value.waypointEtherwarpLookMinMs = value.waypointEtherwarpLookMinMs.coerceIn(ETHERWARP_LOOK_MIN_MS, ETHERWARP_LOOK_MAX_MS)
		value.waypointEtherwarpLookMaxMs = value.waypointEtherwarpLookMaxMs.coerceIn(value.waypointEtherwarpLookMinMs, ETHERWARP_LOOK_MAX_MS)
		value.waypointEtherwarpOvershoot = normalizedBoolean(value.waypointEtherwarpOvershoot)
		value.waypointEtherwarpClickDelayTicks = value.waypointEtherwarpClickDelayTicks.coerceIn(0, ETHERWARP_CLICK_DELAY_MAX_TICKS)
		value.waypointEtherwarpRestoreSlot = normalizedBoolean(value.waypointEtherwarpRestoreSlot)
		value.waypointEtherwarpKeepHeldKeys = normalizedBoolean(value.waypointEtherwarpKeepHeldKeys)
		value.waypointEtherwarpLookBack = normalizedBoolean(value.waypointEtherwarpLookBack)
		value.waypointEtherwarpChainPauseTicks = value.waypointEtherwarpChainPauseTicks.coerceIn(0, ETHERWARP_CHAIN_PAUSE_MAX_TICKS)
		value.waypointEtherwarpReachRadius = value.waypointEtherwarpReachRadius.takeIf(Float::isFinite)?.coerceIn(1.0f, 10.0f) ?: 3.0f
		value.espModuleEnabled = normalizedBoolean(value.espModuleEnabled)
		value.espRules = EspRule.normalizeRules(value.espRules)
		value.espCategories = EspCategory.normalize(value.espCategories, value.espRules)
		value.espRules = EspCategory.ordered(value.espRules, value.espCategories)
		value.mobModelEntityType = normalizeEntityTypeId(value.mobModelEntityType)
		value.mobModelVariant = normalizeMobModelVariant(value.mobModelVariant)
		value.mobModelScale = value.mobModelScale.coerceIn(0.25f, 4.0f)
		value.soundManagerModuleEnabled = normalizedBoolean(value.soundManagerModuleEnabled)
		value.particleManagerModuleEnabled = normalizedBoolean(value.particleManagerModuleEnabled)
		value.effectLevels = EffectLevels.normalized(value.effectLevels)
		value.effectSets = EffectSets.normalized(value.effectSets)
		value.itemUpdateFixModuleEnabled = normalizedBoolean(value.itemUpdateFixModuleEnabled)
		value.guiScannerModuleEnabled = normalizedBoolean(value.guiScannerModuleEnabled)
		value.profilesModuleEnabled = normalizedBoolean(value.profilesModuleEnabled)
		value.profilesAutoCloseLoadoutMenu = normalizedBoolean(value.profilesAutoCloseLoadoutMenu)
		value.profilesPreventLoadoutReopen = normalizedBoolean(value.profilesPreventLoadoutReopen)
		value.profilesHudEnabled = normalizedBoolean(value.profilesHudEnabled)
		ProfilesFeature.normalizeConfig(value)
		MacroStart.normalize(value)
		value.shizoPackCompatibilityModuleEnabled = normalizedBoolean(value.shizoPackCompatibilityModuleEnabled)
		value.customCrosshairPattern = CustomCrosshairFeature.normalizePattern(value.customCrosshairPattern)
		value.silentDisconnectLastStatus = normalizeSilentDisconnectStatus(value.silentDisconnectLastStatus)
		value.dungeonAutoKickFloor = normalizeDungeonAutoKickFloor(value.dungeonAutoKickFloor)
		value.dungeonAutoKickMaxPbSeconds = value.dungeonAutoKickMaxPbSeconds.coerceIn(60, 900)
		value.dungeonAutoKickMinSecretsThousands = value.dungeonAutoKickMinSecretsThousands.coerceIn(0, 200)
		value.dungeonAutoKickMinMagicalPower = value.dungeonAutoKickMinMagicalPower.coerceIn(0, 2_500)
		value.pickaxeAbilityCooldownAlertSoundId = SoundCatalog.normalizeSoundId(value.pickaxeAbilityCooldownAlertSoundId)
		value.pickaxeAbilityCooldownAlertSoundVolume = value.pickaxeAbilityCooldownAlertSoundVolume.coerceIn(0.0f, 2.0f)
		value.pickaxeAbilityCooldownAlertSoundPitch = value.pickaxeAbilityCooldownAlertSoundPitch.coerceIn(0.1f, 2.0f)
		value.pickobulusHelperModuleEnabled = normalizedBoolean(value.pickobulusHelperModuleEnabled)
		value.pickaxeAbilityBlockInMineshaftEnabled = normalizedBoolean(value.pickaxeAbilityBlockInMineshaftEnabled)
		value.miningSpreadModuleEnabled = normalizedBoolean(value.miningSpreadModuleEnabled)
		value.miningSpreadRecordEnabled = normalizedBoolean(value.miningSpreadRecordEnabled)
		value.miningSpreadShowLastEnabled = normalizedBoolean(value.miningSpreadShowLastEnabled)
		value.miningSpreadPreviewEnabled = normalizedBoolean(value.miningSpreadPreviewEnabled)
		value.miningSpreadAdvisorEnabled = normalizedBoolean(value.miningSpreadAdvisorEnabled)
		value.commissionsModuleEnabled = normalizedBoolean(value.commissionsModuleEnabled)
		value.commissionsHudEnabled = normalizedBoolean(value.commissionsHudEnabled)
		value.commissionsHighlightEnabled = normalizedBoolean(value.commissionsHighlightEnabled)
		value.commissionsAutoClaimEnabled = normalizedBoolean(value.commissionsAutoClaimEnabled)
		value.commissionsAdvisorEnabled = normalizedBoolean(value.commissionsAdvisorEnabled)
		value.commissionsHudShowLeft = normalizedBoolean(value.commissionsHudShowLeft)
		value.commissionsHudHideDone = normalizedBoolean(value.commissionsHudHideDone)
		value.commissionsHighlightMithril = normalizedBoolean(value.commissionsHighlightMithril)
		value.commissionsHighlightTitanium = normalizedBoolean(value.commissionsHighlightTitanium)
		value.commissionsHighlightMineshaftPortals = normalizedBoolean(value.commissionsHighlightMineshaftPortals)
		value.commissionsTitaniumWait = normalizedBoolean(value.commissionsTitaniumWait)
		value.commissionsFaceOverlay = normalizedBoolean(value.commissionsFaceOverlay)
		value.miningSpreadAdvisorTracer = normalizedBoolean(value.miningSpreadAdvisorTracer)
		value.miningSpreadAdvisorFollowUp = normalizedBoolean(value.miningSpreadAdvisorFollowUp)
		value.miningSpreadAdvisorFaceOverlay = normalizedBoolean(value.miningSpreadAdvisorFaceOverlay)
		value.chimeraBookDropEffectsSoundId = SoundCatalog.normalizeSoundId(value.chimeraBookDropEffectsSoundId)
		value.chimeraBookDropEffectsSoundVolume = value.chimeraBookDropEffectsSoundVolume.coerceIn(0.0f, 2.0f)
		value.chimeraBookDropEffectsSoundPitch = value.chimeraBookDropEffectsSoundPitch.coerceIn(0.1f, 2.0f)
		value.pickaxeAbilityCooldownAlertText = normalizedTemplate(value.pickaxeAbilityCooldownAlertText, PickaxeAbilityCooldownFeature.DEFAULT_ALERT_TEXT)
		value.fireFreezeCircleColorHex = normalizedHexColor(value.fireFreezeCircleColorHex, "#00F5FF")
		value.fireFreezeCircleLineWidth = value.fireFreezeCircleLineWidth.coerceIn(1.0f, 8.0f)
		value.fireFreezeRefreezeAlertSoundId = SoundCatalog.normalizeSoundId(value.fireFreezeRefreezeAlertSoundId)
		value.fireFreezeRefreezeAlertSoundVolume = value.fireFreezeRefreezeAlertSoundVolume.coerceIn(0.0f, 2.0f)
		value.fireFreezeRefreezeAlertSoundPitch = value.fireFreezeRefreezeAlertSoundPitch.coerceIn(0.1f, 2.0f)
		value.mineshaftAutoWarpCorpseRule = normalizedTemplate(value.mineshaftAutoWarpCorpseRule, "")
		value.mineshaftAutoWarpDelayMs = value.mineshaftAutoWarpDelayMs.coerceIn(500L, 30_000L)
		value.mineshaftAutoWarpWindowMs = value.mineshaftAutoWarpWindowMs.coerceIn(5_000L, 60_000L)
		AutoMinerOptions.normalize(value)
		CommissionMacroOptions.normalize(value)
		RouteMinerOptions.normalize(value)
		value.mineshaftAutoWarpInviteNames = MineshaftInviteList.normalize(normalizedTemplate(value.mineshaftAutoWarpInviteNames, ""))
		value.mineshaftAutoWarpInviteTimeoutSeconds = value.mineshaftAutoWarpInviteTimeoutSeconds.coerceIn(10, 60)
		value.slayerRngMeterDisplayEnabled = normalizedBoolean(value.slayerRngMeterDisplayEnabled)
		value.slayerRngMeterOptimalRemovalEnabled = normalizedBoolean(value.slayerRngMeterOptimalRemovalEnabled)
		value.slayerRngMeterCompactMode = normalizedBoolean(value.slayerRngMeterCompactMode)
		value.slayerRngMeterUseMagicFind = normalizedBoolean(value.slayerRngMeterUseMagicFind)
		value.slayerRngMeterMagicFind = value.slayerRngMeterMagicFind.coerceIn(0, 900)
		value.slayerRngMeterActiveSlayer = normalizedShortKey(value.slayerRngMeterActiveSlayer)
		value.slayerRngMeterState = (value.slayerRngMeterState ?: mutableMapOf())
			.mapKeys { entry -> normalizedShortKey(entry.key) }
			.filterKeys { it.isNotBlank() }
			.mapValues { entry -> normalizeSlayerRngMeterState(entry.value) }
			.toMutableMap()
		value.slayerRngMeterWikiCacheUpdatedAtMs = value.slayerRngMeterWikiCacheUpdatedAtMs.coerceAtLeast(0L)
		value.slayerRngMeterWikiCache = (value.slayerRngMeterWikiCache ?: mutableMapOf())
			.mapKeys { entry -> normalizedShortKey(entry.key) }
			.filterKeys { it.isNotBlank() }
			.mapValues { entry -> normalizeSlayerRngMeterDropCache(entry.value) }
			.toMutableMap()
		value.slayerSpawnAnnouncerText = normalizedTemplate(value.slayerSpawnAnnouncerText, SlayerFeature.DEFAULT_ANNOUNCER_TEXT)
		value.slayerSpawnAnnouncerSoundId = SoundCatalog.normalizeSoundId(value.slayerSpawnAnnouncerSoundId)
		value.slayerSpawnAnnouncerSoundVolume = value.slayerSpawnAnnouncerSoundVolume.coerceIn(0.0f, 2.0f)
		value.slayerSpawnAnnouncerSoundPitch = value.slayerSpawnAnnouncerSoundPitch.coerceIn(0.1f, 2.0f)
		DailiesCatalog.normalizeConfig(value)
		value.minigamesOnline = normalizedBoolean(value.minigamesOnline)
		value.minigameInviteToasts = normalizedBoolean(value.minigameInviteToasts)
		value.minigameSounds = normalizedBoolean(value.minigameSounds)
		value.minigameProgress = MinigameProgress.normalize(value.minigameProgress)
		value.fairySoulProgress = FairySoulProfile.normalizeAll(value.fairySoulProgress)
		value.travelWarpsLocked = WarpMemory.normalizeLocked(value.travelWarpsLocked)
		value.travelWarpsLearned = WarpMemory.normalizeLearned(value.travelWarpsLearned)
		value.uiAccentColor = normalizedHexColor(value.uiAccentColor, XclipsenUiTokens.DEFAULT_ACCENT_HEX)
		migrateAccent(value)
		value.uiAnimationsEnabled = normalizedBoolean(value.uiAnimationsEnabled)
		value.uiLastCategory = ModuleFilter.normalizedId(value.uiLastCategory)
		value.uiLastSection = ConfigSection.normalizedId(value.uiLastSection)
		value.menuLayout = MenuDimension.normalize(value.menuLayout)
		value.menuFavorites = ModuleFavorites.normalize(value.menuFavorites)
		value.backendSyncEnabled = normalizedBoolean(value.backendSyncEnabled)
		return value
	}

	private fun safeString(value: String?, fallback: String): String = value ?: fallback

	private fun normalizedBoolean(value: Boolean): Boolean = value

	private fun normalizedTemplate(value: String?, fallback: String): String {
		val candidate = safeString(value, fallback)
			.replace('\r', ' ')
			.replace('\n', ' ')
			.trim()
		if (candidate.isBlank()) {
			return fallback
		}

		return if (candidate.length > 256) candidate.substring(0, 256) else candidate
	}

	private fun normalizedShortKey(value: String?): String {
		val candidate = safeString(value, "")
			.replace('\r', ' ')
			.replace('\n', ' ')
			.replace(Regex("\\s+"), " ")
			.trim()
		return if (candidate.length > 96) candidate.substring(0, 96) else candidate
	}

	private fun normalizeSlayerRngMeterState(value: SlayerRngMeterState?): SlayerRngMeterState {
		val state = value ?: SlayerRngMeterState()
		state.currentMeter = state.currentMeter.coerceAtLeast(-1L)
		state.gainPerBoss = state.gainPerBoss.coerceAtLeast(-1L)
		state.goalNeeded = state.goalNeeded.coerceAtLeast(-1L)
		state.itemGoal = normalizedShortKey(state.itemGoal)
		state.lastSelectedItemGoal = normalizedShortKey(state.lastSelectedItemGoal)
		state.oddsPercent = state.oddsPercent.takeIf { it.isFinite() }?.coerceIn(-1.0, 100.0) ?: -1.0
		state.lastSelectedOddsPercent = state.lastSelectedOddsPercent.takeIf { it.isFinite() }?.coerceIn(-1.0, 100.0) ?: -1.0
		return state
	}

	private fun normalizeSlayerRngMeterDropCache(value: SlayerRngMeterDropCache?): SlayerRngMeterDropCache {
		val cache = value ?: SlayerRngMeterDropCache()
		cache.slayer = normalizedShortKey(cache.slayer)
		cache.item = normalizedShortKey(cache.item)
		cache.oddsPercent = cache.oddsPercent.takeIf { it.isFinite() }?.coerceIn(-1.0, 100.0) ?: -1.0
		cache.goalNeeded = cache.goalNeeded.coerceAtLeast(-1L)
		return cache
	}

	private fun normalizeServerBaseUrl(value: String?, fallback: String): String {
		val candidate = safeString(value, fallback).trim()
		if (candidate.isBlank()) {
			return fallback
		}

		return try {
			val uri = URI.create(candidate)
			val scheme = safeString(uri.scheme, "").lowercase(Locale.ROOT)
			if (scheme != "http" && scheme != "https") {
				return fallback
			}

			val host = safeString(uri.host, "")
			if (host.isBlank()) {
				return fallback
			}

			val normalized = URI(
				scheme,
				uri.userInfo,
				host,
				uri.port,
				null,
				null,
				null,
			).toString()

			if (normalized.endsWith("/")) normalized.dropLast(1) else normalized
		} catch (_: IllegalArgumentException) {
			fallback
		} catch (_: URISyntaxException) {
			fallback
		}
	}

	private fun normalizeConfiguredIrcServerBaseUrl(value: String?): String {
		val candidate = safeString(value, "http://127.0.0.1:8765").trim()
		return normalizeIrcServerBaseUrl(candidate) ?: ""
	}

	private fun normalizeAuthToken(value: String?): String {
		val candidate = safeString(value, "change-me").trim()
		if (!isValidIrcAuthToken(candidate)) {
			return ""
		}
		return candidate
	}

	private fun normalizedHexColor(value: String?, fallback: String): String {
		return ClientColor.normalize(value, fallback)
	}

	private fun normalizeEntityTypeId(value: String?): String {
		val fallback = "minecraft:zombie"
		val candidate = safeString(value, fallback)
			.trim()
			.lowercase(Locale.ROOT)
		if (candidate.isBlank()) {
			return fallback
		}
		val namespaced = if (':' in candidate) candidate else "minecraft:$candidate"
		return if (ENTITY_TYPE_PATTERN.matches(namespaced)) namespaced else fallback
	}

	private fun normalizeMobModelVariant(value: String?): String {
		val candidate = safeString(value, "")
			.replace('\r', ' ')
			.replace('\n', ' ')
			.trim()
			.lowercase(Locale.ROOT)
		return if (candidate.length <= 96) candidate else candidate.substring(0, 96)
	}

	private fun normalizeSilentDisconnectStatus(value: String?): String {
		val candidate = safeString(value, "online")
			.trim()
			.lowercase(Locale.ROOT)
		return if (SILENT_DISCONNECT_STATUSES.contains(candidate)) candidate else "online"
	}

	private fun normalizeDungeonAutoKickFloor(value: String?): String {
		val candidate = safeString(value, "7")
			.trim()
			.removePrefix("F")
			.removePrefix("f")
			.removePrefix("M")
			.removePrefix("m")
		return if (DUNGEON_AUTOKICK_FLOORS.contains(candidate)) candidate else "7"
	}

	companion object {
		/**
		 * Writes [value] as JSON to [writer]. Gson wraps the writer's IOException (disk full, I/O error) in an unchecked
		 * JsonIOException; it is thrown here as the IOException that every caller handles as a failed write.
		 */
		@Throws(IOException::class)
		internal fun writeJson(writer: Writer, value: JsonObject) {
			try {
				GSON.toJson(value, writer)
			} catch (exception: JsonIOException) {
				throw (exception.cause as? IOException) ?: IOException(exception)
			}
		}

		const val MOD_BACKEND_BASE_URL = "https://api.xclipsen.de"
		/** Developer mode's mod backend: the test instance on netcup, so dev logins and debug uploads stay off production. */
		const val DEFAULT_DEV_BACKEND_BASE_URL = "https://api.test.xclipsen.de"
		/** Spellings of the dev backend default before [DEFAULT_DEV_BACKEND_BASE_URL], a local backend that rarely runs. */
		internal val LEGACY_DEV_BACKEND_BASE_URLS = setOf("http://127.0.0.1:8765", "http://localhost:8765")
		/**
		 * The dev backend default the shared settings were saved under. Without it they predate the test server default,
		 * so [devBackendBaseUrlFromLegacy] moves a dev backend still on the old local default once.
		 */
		internal const val DEV_BACKEND_DEFAULT_FIELD = "devBackendDefault"
		private const val SCHEMA_VERSION_FIELD = "schemaVersion"
		private const val LEGACY_PEST_ESP_ENABLED = "pestEspModuleEnabled"
		private const val LEGACY_PEST_ESP_COLOR = "pestEspColorHex"
		private const val LEGACY_PEST_ESP_TRACER = "pestEspTracerEnabled"
		private val LEGACY_PEST_ESP_FIELDS = setOf(LEGACY_PEST_ESP_ENABLED, LEGACY_PEST_ESP_COLOR, LEGACY_PEST_ESP_TRACER)
		/** Schema 1 kept every setting per account; schema 2 shares settings and keeps only [ACCOUNT_FIELDS] per account. */
		private const val PER_ACCOUNT_SCHEMA_VERSION = 1
		private const val CONFIG_SCHEMA_VERSION = 2
		private const val SECRET_FIELD = "backendAuthToken"
		private const val MINIGAME_PROGRESS_FIELD = "minigameProgress"
		private const val FAIRY_SOUL_PROGRESS_FIELD = "fairySoulProgress"
		private const val DAILY_BACKUP_LIMIT = 7
		private const val DAILY_BACKUP_SUFFIX = "-\\d{4}-\\d{2}-\\d{2}\\.json"
		private const val PLAYER_BACKUP_PREFIX = "player-"
		/** `backups/<name>/players/<uuid>.json`. */
		private const val BACKUP_DEPTH = 3
		private val BACKUP_TIMESTAMP_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
		/** Backup folder of the files as they were before the Hideonleaf Macro toggle was split from the helper. */
		internal const val HIDEONLEAF_MACRO_BACKUP = "pre-hideonleaf-macro"
		internal const val COMMISSION_MACRO_BACKUP = "pre-commission-macro"
		/** Backup folder of the files as they were before the Auto Miner's Preset, Targets and Custom Blocks went. */
		internal const val AUTO_MINER_VEIN_BACKUP = "pre-auto-miner-vein"
		/** Backup folder of the files as they were before Hide Campfire Smoke went to the Particle Manager. */
		internal const val CAMPFIRE_SMOKE_BACKUP = "pre-particle-manager"
		private const val RESTORE_BACKUP = "pre-restore"
		const val WAYPOINT_FORMAT_VERSION = 1
		const val ETHERWARP_LOOK_MIN_MS = 40
		const val ETHERWARP_CLICK_DELAY_MAX_TICKS = 5
		const val ETHERWARP_CHAIN_PAUSE_MAX_TICKS = 10
		const val ETHERWARP_LOOK_MAX_MS = 1500
		private val GSON: Gson = GsonBuilder().setPrettyPrinting().create()
		/** Progress that belongs to one Minecraft account and stays in `players/<uuid>.json`. */
		internal val ACCOUNT_FIELDS = setOf(
			"visitorLogbookProgress",
			"visitorSpokenTo",
			"slayerRngMeterState",
			"silentDisconnectLastStatus",
			"silentDisconnectRestorePending",
			"linkedDiscordDisplayName",
			"dailiesProgress",
			"travelWarpsLocked",
			FAIRY_SOUL_PROGRESS_FIELD,
			MINIGAME_PROGRESS_FIELD,
		)
		/** Installation settings that already lived in the shared file before settings were shared. */
		internal val INFRASTRUCTURE_FIELDS = setOf(
			"backendBaseUrl",
			"minigameBackendBaseUrl",
			"devModeEnabled",
			"devBackendBaseUrl",
			"ircServerBaseUrl",
			"backendAuthToken",
			"backendPollIntervalMs",
			"checkForUpdatesEnabled",
			"autoUpdateEnabled",
			"ircCommandFormat",
		)
		private val ENTITY_TYPE_PATTERN = Regex("[a-z0-9_.-]+:[a-z0-9_/.-]+")
		private val SILENT_DISCONNECT_STATUSES = setOf("online", "busy", "away", "offline")
		private val DUNGEON_AUTOKICK_FLOORS = setOf("1", "2", "3", "4", "5", "6", "7")
	}
}

fun normalizeIrcServerBaseUrl(value: String): String? {
	return try {
		val uri = URI.create(value)
		val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
		val host = uri.host?.lowercase(Locale.ROOT) ?: return null
		if (scheme != "https" && !(scheme == "http" && isLoopbackHost(host))) return null
		if (uri.userInfo != null || uri.rawPath.orEmpty().isNotEmpty() && uri.rawPath != "/" || uri.rawQuery != null || uri.rawFragment != null) return null
		if (uri.port == 0 || uri.port > 65_535) return null
		URI(scheme, null, host, uri.port, null, null, null).toString().removeSuffix("/")
	} catch (_: IllegalArgumentException) {
		null
	} catch (_: URISyntaxException) {
		null
	}
}

private fun isLoopbackHost(host: String): Boolean =
	host == "localhost" || host == "::1" || host.split('.').let { parts ->
		parts.size == 4 && parts[0] == "127" && parts.all { part -> part.toIntOrNull() in 0..255 }
	}

/**
 * The Hideonleaf Macro toggle for shared settings saved before the module existed, or null when [settings] already
 * have it. The macro used to be part of the Hideonleaf Helper, so it starts enabled exactly when the helper was.
 */
internal fun hideonleafMacroEnabledFromLegacy(settings: JsonObject): Boolean? {
	if (settings.has("hideonleafMacroEnabled")) return null
	return runCatching { settings.get("hideonleafHelperEnabled")?.asBoolean }.getOrNull() ?: false
}

/**
 * The Commission Macro module (la 2026-12-20) takes over the Auto Miner's Commissions preset, Royal Pigeon claim and Walk
 * to Ore. For settings saved before it existed (no `commissionMacroModuleEnabled`) but with the Auto Miner: the macro
 * starts from the Auto Miner's look, Max Runtime, failsafe and HUD settings and its Royal Pigeon choice; when the Preset
 * was Commissions it also gets the module switch and the start setup (the Auto Miner's Preset itself is gone,
 * [autoMinerVeinFromLegacy]). Walk to Ore has no successor: the macro always travels. True when [config] changed.
 */
internal fun commissionMacroFromLegacy(settings: JsonObject, config: BridgeConfig): Boolean {
	if (settings.has("commissionMacroModuleEnabled") || !settings.has("autoMinerModuleEnabled")) return false
	val preset = runCatching { settings.get("autoMinerPreset")?.asString }.getOrNull()?.trim()?.lowercase(Locale.ROOT)
	val commissions = preset == AutoMinerOptions.LEGACY_PRESET_COMMISSIONS
	config.commissionMacroPigeonClaim = runCatching { settings.get("autoMinerPigeonClaim")?.asBoolean }.getOrNull() ?: true
	config.commissionMacroVariationPercent = config.autoMinerVariationPercent
	config.commissionMacroLookSpeedPercent = config.autoMinerLookSpeedPercent
	config.commissionMacroIdleTimeoutSeconds = config.autoMinerIdleTimeoutSeconds
	config.commissionMacroMaxRuntimeMinutes = config.autoMinerMaxRuntimeMinutes
	config.commissionMacroFailsafeRotation = config.autoMinerFailsafeRotation
	config.commissionMacroFailsafeStaffChat = config.autoMinerFailsafeStaffChat
	config.commissionMacroFailsafeNameMention = config.autoMinerFailsafeNameMention
	config.commissionMacroFailsafeChatWords = config.autoMinerFailsafeChatWords
	config.commissionMacroFailsafeLowHealth = config.autoMinerFailsafeLowHealth
	config.commissionMacroFailsafeAlertEnabled = config.autoMinerFailsafeAlertEnabled
	config.commissionMacroFailsafeAlertSoundId = config.autoMinerFailsafeAlertSoundId
	config.commissionMacroFailsafeAlertSoundVolume = config.autoMinerFailsafeAlertSoundVolume
	config.commissionMacroFailsafeAlertSoundPitch = config.autoMinerFailsafeAlertSoundPitch
	config.commissionMacroStatusHudEnabled = config.autoMinerStatusHudEnabled
	if (commissions) {
		config.commissionMacroModuleEnabled = config.autoMinerModuleEnabled
		config.commissionMacroStartProfileId = config.autoMinerStartProfileId
		config.commissionMacroStartLoadoutSlot = config.autoMinerStartLoadoutSlot
	}
	return true
}

/**
 * The Auto Miner works one vein (la 2026-12-20): its Preset, Targets and Custom Blocks are gone. Settings saved with any
 * of them keep Mineshaft hunting: the old Mineshaft preset turns Mineshaft Hunting on. True when [settings] had one (the
 * files are written again without them).
 */
internal fun autoMinerVeinFromLegacy(settings: JsonObject, config: BridgeConfig): Boolean {
	if (LEGACY_AUTO_MINER_FIELDS.none(settings::has)) return false
	val preset = runCatching { settings.get("autoMinerPreset")?.asString }.getOrNull()?.trim()?.lowercase(Locale.ROOT)
	if (preset == AutoMinerOptions.LEGACY_PRESET_MINESHAFT) config.autoMinerMineshaftHunting = true
	return true
}

/**
 * Hide Campfire Smoke of Foraging Cleanup is the Particle Manager's level of both campfire smokes (la 2026-12-25). Where
 * it hid the smoke, with the module and the switch on, both start at 0 %. True when [settings] had the switch (the files
 * are written again without it).
 */
internal fun campfireSmokeFromLegacy(settings: JsonObject, config: BridgeConfig): Boolean {
	if (!settings.has(LEGACY_HIDE_CAMPFIRE_SMOKE)) return false
	val hidden = listOf("foragingCleanupModuleEnabled", LEGACY_HIDE_CAMPFIRE_SMOKE).all { field ->
		runCatching { settings.get(field)?.asBoolean }.getOrNull() == true
	}
	if (hidden) CAMPFIRE_SMOKES.forEach { config.effectLevels.particles.entries.putIfAbsent(it, 0) }
	return true
}

private const val UI_STYLE_VERSION = 1

/** Gives a config from before the glass menu the new default accent, unless the player chose a colour; runs once. */
internal fun migrateAccent(config: BridgeConfig) {
	if (config.uiStyleVersion >= UI_STYLE_VERSION) return
	if (config.uiAccentColor == XclipsenUiTokens.FORMER_ACCENT_HEX) config.uiAccentColor = XclipsenUiTokens.DEFAULT_ACCENT_HEX
	config.uiStyleVersion = UI_STYLE_VERSION
}

private const val LEGACY_HIDE_CAMPFIRE_SMOKE = "foragingHideCampfireSmoke"
private val CAMPFIRE_SMOKES = listOf("minecraft:campfire_cosy_smoke", "minecraft:campfire_signal_smoke")

private val LEGACY_AUTO_MINER_FIELDS = listOf("autoMinerPreset", "autoMinerTargets", "autoMinerBlockIds")

fun isValidIrcAuthToken(value: String): Boolean =
	value.isNotBlank() && value.length <= 512 && value.none { it.isISOControl() }

/**
 * The dev backend for shared [settings] saved before the test server became the default, or null when they keep theirs.
 * Older builds wrote their local default `http://127.0.0.1:8765` into every config, where nothing runs on players' PCs,
 * so developer mode failed every mod backend login. That value moves to the test server once; a custom URL stays, and so
 * does a local backend set by hand later (settings saved since carry [BridgeConfigManager.DEV_BACKEND_DEFAULT_FIELD]).
 */
internal fun devBackendBaseUrlFromLegacy(settings: JsonObject): String? {
	if (settings.has(BridgeConfigManager.DEV_BACKEND_DEFAULT_FIELD)) return null
	val stored = runCatching { settings.get("devBackendBaseUrl")?.asString }.getOrNull() ?: return null
	val key = stored.trim().lowercase(Locale.ROOT).removeSuffix("/")
	return if (key in BridgeConfigManager.LEGACY_DEV_BACKEND_BASE_URLS) BridgeConfigManager.DEFAULT_DEV_BACKEND_BASE_URL else null
}

fun activeModBackendBaseUrl(config: BridgeConfig): String =
	if (config.devModeEnabled) config.devBackendBaseUrl else BridgeConfigManager.MOD_BACKEND_BASE_URL

/** The active mod backend for chat and logs, by name and URL: production, the test server or a custom dev backend. */
fun modBackendDescription(config: BridgeConfig): String {
	val url = activeModBackendBaseUrl(config)
	val name = when (url) {
		BridgeConfigManager.MOD_BACKEND_BASE_URL -> "production"
		BridgeConfigManager.DEFAULT_DEV_BACKEND_BASE_URL -> "test server"
		else -> "custom dev backend"
	}
	return "$name (${url.ifBlank { "not set" }})"
}

/** What `/xclipsen dev [on|off|status]` reports: whether developer mode is on and which mod backend it uses. */
fun devModeStatusMessage(config: BridgeConfig): String =
	if (config.devModeEnabled) {
		"Developer mode on: mod backend = ${modBackendDescription(config)}. Logins, trackers and debug uploads go there; " +
			"/xclipsen dev off returns to production."
	} else {
		"Developer mode off: mod backend = ${modBackendDescription(config)}."
	}

/** Added to mod backend sign-in failures in developer mode, so a failing dev backend is not taken for production. */
fun devModeLoginNote(config: BridgeConfig): String? =
	if (config.devModeEnabled) {
		"Developer mode is on: mod backend = ${modBackendDescription(config)}. /xclipsen dev off returns to production."
	} else {
		null
	}

/**
 * Backends to ask for public Bazaar prices, in order. Prices are public and read-only, so with developer mode on a
 * missing or broken dev backend falls back to production instead of leaving the tracker on its hardcoded prices.
 */
fun skyblockPriceBackendBaseUrls(config: BridgeConfig): List<String> =
	listOf(activeModBackendBaseUrl(config), BridgeConfigManager.MOD_BACKEND_BASE_URL).filter { it.isNotBlank() }.distinct()
