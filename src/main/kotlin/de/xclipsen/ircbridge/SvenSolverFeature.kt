package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.slayer.SlayerOwnerTag
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.animal.wolf.Wolf
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import java.util.Locale

/**
 * Sven 5 Solver (a port of Shizo's module): during your own Sven Packmaster V fight on Galatea it marks the wolf to
 * hit. While the boss is visible that is the boss itself; once it turns invisible it possesses one of its Alpha
 * Chiefs, and [SvenPossessionScores] follows the boss's soul particles and name tag to that chief.
 *
 * Detection runs on the client tick. Only entity ids are kept, so nothing outlives a world; the glow mixin, the render
 * callback and the particle hook (`mixin/ClientPacketListenerMixin`) just read them.
 */
object SvenSolverFeature {
	const val DEFAULT_COLOR_HEX = "#55FF55"

	private const val NO_ENTITY = -1
	/** Radius of the name-tag scans around the player, as in the reference module. */
	private const val SCAN_RADIUS = 48.0
	/** Marker lines ("<name>'s SLAYER BOSS") are searched this far around a boss or chief tag. */
	private const val MARKER_RANGE_XZ = 0.75
	private const val MARKER_RANGE_Y = 2.0
	/** A tag's wolf, when it is not the entity spawned right before the tag, is searched this far around it. */
	private const val WOLF_RANGE_XZ = 0.75
	private const val WOLF_RANGE_Y = 3.0
	private const val BOX_EXPANSION = 0.5
	private const val SOUL_PARTICLE_COUNT = 2
	private const val MAX_SOULS_PER_TICK = 64
	/** While no boss of yours is tracked, the 48-block tag search runs only every few ticks. */
	private const val BOSS_SEARCH_INTERVAL_TICKS = 5
	private val DEFAULT_RGB = ClientColor.parseRgb(DEFAULT_COLOR_HEX) ?: 0

	private val scores = SvenPossessionScores()
	private val souls = ArrayList<SvenSoul>()
	/** Chief kind per chief entity id from the last scan, for the status command. */
	private val chiefKinds = LinkedHashMap<Int, String>()
	/** The last "SLAYER BOSS!" line named the Packmaster Soul. */
	private var soulSpawned = false
	private var bossId = NO_ENTITY
	private var tagId = NO_ENTITY
	private var targetId = NO_ENTITY
	private var bossInvisible = false
	private var searchCooldown = 0

	// Module options, read once per tick so the glow and render hooks only read fields.
	private var highlight = false
	private var drawBox = false
	private var drawTracer = false
	private var boxStyle = EspBoxStyle.BOX
	private var colorHex = ""
	private var colorRgb = DEFAULT_RGB

	/** True while a boss of yours is tracked; only then the particle hook forwards packets. */
	val collectingSouls: Boolean
		get() = bossId != NO_ENTITY

	fun onTick(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config?.svenSolverModuleEnabled != true) {
			if (soulSpawned || highlight || bossId != NO_ENTITY || tagId != NO_ENTITY) clear()
			return
		}
		val level = client.level
		val player = client.player
		if (level == null || player == null || !isOnGalateaIsland()) {
			resetFight()
			return
		}
		readOptions(config)

		val owner = player.gameProfile.name
		var boss = entity<Wolf>(level, bossId)
		var tag = entity<ArmorStand>(level, tagId)
		if (boss?.isAlive != true || tag == null || tag.isRemoved) {
			resetFight()
			if (searchCooldown > 0) {
				searchCooldown--
				return
			}
			tag = findBossTag(level, player, owner)
			boss = tag?.let { found ->
				val chiefIds = chiefWolfIds(level, player)
				wolfAt(level, found) { wolf -> wolf.id !in chiefIds }
			}
			chiefKinds.clear()
			if (tag == null || boss == null) {
				searchCooldown = BOSS_SEARCH_INTERVAL_TICKS - 1
				return
			}
			tagId = tag.id
			bossId = boss.id
		}

		bossInvisible = boss.isInvisible
		if (!bossInvisible) {
			scores.clear()
			souls.clear()
			chiefKinds.clear()
			targetId = boss.id
			return
		}
		val chiefs = activeChiefs(level, player, owner, bossId)
		targetId = scores.update(chiefs, tag.x, tag.z, souls) ?: NO_ENTITY
		souls.clear()
	}

	/** Particle hook, on the client thread: remembers the invisible boss's SOUL particles (two per packet). */
	fun onLevelParticles(packet: ClientboundLevelParticlesPacket) {
		if (packet.count() != SOUL_PARTICLE_COUNT || packet.particle().type !== ParticleTypes.SOUL) return
		val boss = Minecraft.getInstance().level?.let { entity<Wolf>(it, bossId) } ?: return
		if (!boss.isInvisible || souls.size >= MAX_SOULS_PER_TICK) return
		souls += SvenSoul(packet.x(), packet.y(), packet.z())
	}

	fun onIncomingMessage(message: Component?) {
		if (XclipsenIrcBridgeClient.instance?.config()?.svenSolverModuleEnabled != true) return
		val signal = SvenSolverRules.chatSignal(SvenSolverRules.clean(message?.string ?: return)) ?: return
		Minecraft.getInstance().execute {
			when (signal) {
				SvenSolverRules.ChatSignal.SOUL_SPAWNED -> soulSpawned = true
				SvenSolverRules.ChatSignal.OTHER_SPAWNED -> soulSpawned = false
				SvenSolverRules.ChatSignal.RESET -> clear()
			}
		}
	}

	fun render(context: LevelRenderContext) {
		if (targetId == NO_ENTITY || (!drawBox && !drawTracer)) return
		val client = Minecraft.getInstance()
		val target = client.level?.getEntity(targetId) ?: return
		if (!isDrawable(target)) return
		val box = XclipsenWorldRenderUtils.interpolatedBoundingBox(target, XclipsenWorldRenderUtils.partialTick(client)).inflate(BOX_EXPANSION)
		SafariEspRenderer.renderBox(
			context,
			box,
			colorRgb,
			fill = drawBox && boxStyle.fill,
			outline = drawBox && boxStyle.outline,
			tracer = drawTracer,
		)
	}

	fun shouldGlow(entity: Entity): Boolean = highlight && targetId != NO_ENTITY && entity.id == targetId && isDrawable(entity)

	fun colorValue(entity: Entity): Int? = if (shouldGlow(entity)) colorRgb else null

	fun onWorldChange() = clear()

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "Unavailable"
		val boss = Minecraft.getInstance().level?.let { entity<Wolf>(it, bossId) }
		val target = when (targetId) {
			NO_ENTITY -> "none"
			bossId -> "boss"
			else -> "chief#$targetId(${chiefKinds[targetId] ?: "?"})"
		}
		val chiefText = chiefKinds.entries.joinToString(" ") { (id, kind) -> "$kind#$id" }.ifEmpty { "none" }
		val scoreText = scores.scores().entries
			.joinToString(" ") { (id, score) -> "#$id:" + String.format(Locale.ROOT, "%.2f", score) }
			.ifEmpty { "none" }
		return "enabled=${config.svenSolverModuleEnabled}, galatea=${isOnGalateaIsland()}, island=${LocationTracker.currentIsland}, " +
			"soulSpawned=$soulSpawned, boss=${if (bossId == NO_ENTITY) "none" else "#$bossId"}, bossAlive=${boss?.isAlive == true}, " +
			"invisible=$bossInvisible, chiefs=$chiefText, scores=$scoreText, target=$target, highlight=$highlight, " +
			"box=${if (drawBox) boxStyle.displayName else "off"}, tracer=$drawTracer"
	}

	private fun isOnGalateaIsland(): Boolean = LocationTracker.isOnHypixelSkyBlock && LocationTracker.currentIsland == IslandType.GALATEA

	/** Alive, and not the boss while it is invisible: it has no body to mark then. */
	private fun isDrawable(entity: Entity): Boolean = entity.isAlive && (entity.id != bossId || !entity.isInvisible)

	private fun readOptions(config: BridgeConfig) {
		highlight = config.svenSolverHighlightEnabled
		drawBox = config.svenSolverBoxEnabled
		drawTracer = config.svenSolverTracerEnabled
		boxStyle = EspBoxStyle.from(config.svenSolverBoxStyle)
		if (config.svenSolverColorHex != colorHex) {
			colorHex = config.svenSolverColorHex
			colorRgb = ClientColor.parseRgb(colorHex) ?: DEFAULT_RGB
		}
	}

	/** Your nearest boss name tag in the scan radius. */
	private fun findBossTag(level: ClientLevel, player: Player, owner: String): ArmorStand? =
		level.getEntitiesOfClass(ArmorStand::class.java, player.boundingBox.inflate(SCAN_RADIUS)) { stand ->
			SvenSolverRules.isBossTag(label(stand), soulSpawned) && isOwned(level, stand, owner)
		}.minByOrNull { player.distanceToSqr(it) }

	/** Your un-stunned Alpha Chiefs in the scan radius, without the boss wolf [bossId]. */
	private fun activeChiefs(level: ClientLevel, player: Player, owner: String, bossId: Int): List<SvenChief> {
		chiefKinds.clear()
		val stands = level.getEntitiesOfClass(ArmorStand::class.java, player.boundingBox.inflate(SCAN_RADIUS)) { stand ->
			SvenSolverRules.isActiveChiefTag(label(stand)) && isOwned(level, stand, owner)
		}
		val chiefs = ArrayList<SvenChief>(stands.size)
		for (stand in stands) {
			val wolf = wolfAt(level, stand) { it.id != bossId } ?: continue
			if (chiefs.any { it.id == wolf.id }) continue
			chiefs += SvenChief(wolf.id, wolf.x, wolf.y, wolf.z)
			chiefKinds[wolf.id] = SvenSolverRules.chiefKind(label(stand))
		}
		return chiefs
	}

	/** Every wolf under an Alpha Chief tag in the scan radius, stunned or not: none of them is the boss itself. */
	private fun chiefWolfIds(level: ClientLevel, player: Player): Set<Int> =
		level.getEntitiesOfClass(ArmorStand::class.java, player.boundingBox.inflate(SCAN_RADIUS)) { stand ->
			SvenSolverRules.isChiefTag(label(stand))
		}.mapNotNullTo(HashSet()) { stand -> wolfAt(level, stand) { true }?.id }

	/** The wolf a name tag belongs to: Hypixel spawns the mob right before its tag, else the nearest wolf under it. */
	private fun wolfAt(level: ClientLevel, tag: ArmorStand, match: (Wolf) -> Boolean): Wolf? {
		val pair = level.getEntity(tag.id - 1) as? Wolf
		if (pair != null && pair.isAlive && match(pair)) return pair
		return level.getEntitiesOfClass(Wolf::class.java, tag.boundingBox.inflate(WOLF_RANGE_XZ, WOLF_RANGE_Y, WOLF_RANGE_XZ)) {
			it.isAlive && match(it)
		}.minByOrNull { tag.distanceToSqr(it) }
	}

	/** The owner marker nearest to [tag] names [owner]. */
	private fun isOwned(level: ClientLevel, tag: ArmorStand, owner: String): Boolean {
		val marker = level.getEntitiesOfClass(ArmorStand::class.java, tag.boundingBox.inflate(MARKER_RANGE_XZ, MARKER_RANGE_Y, MARKER_RANGE_XZ)) {
			SlayerOwnerTag.owner(label(it)) != null
		}.minByOrNull { tag.distanceToSqr(it) }
		return SlayerOwnerTag.isPlayer(marker?.let { SlayerOwnerTag.owner(label(it)) }, owner)
	}

	private fun label(stand: ArmorStand): String {
		val name = stand.customName ?: return ""
		return SvenSolverRules.clean(name.string)
	}

	private inline fun <reified T : Entity> entity(level: ClientLevel, id: Int): T? =
		if (id == NO_ENTITY) null else level.getEntity(id) as? T

	private fun resetFight() {
		bossId = NO_ENTITY
		tagId = NO_ENTITY
		targetId = NO_ENTITY
		bossInvisible = false
		scores.clear()
		souls.clear()
		chiefKinds.clear()
	}

	private fun clear() {
		resetFight()
		soulSpawned = false
		highlight = false
		searchCooldown = 0
	}
}
