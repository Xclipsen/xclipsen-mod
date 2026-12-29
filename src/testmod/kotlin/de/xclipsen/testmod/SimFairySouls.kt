package de.xclipsen.testmod

import de.xclipsen.ircbridge.EspSkins
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.WarpLimits
import de.xclipsen.ircbridge.fairysouls.FairySoul
import de.xclipsen.ircbridge.fairysouls.FairySouls
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import java.util.Locale
import java.util.UUID
import kotlin.math.sqrt

/**
 * The Fairy Souls of a run's islands ([SimIslands]; `/hlt souls start`, scenario `fairysouls` of [AutoTest]), for the Auto Fairy Souls bot
 * and the mod's own tracker: an armor stand with the soul's head at every place of the mod's list, its answer to a click, the menus
 * from the SkyBlock Menu to the "Fairy Souls Guide" ([SoulPages]), the tab list's count, `/profileid`, and a death on demand. It proves how the
 * steps play together, not how Hypixel plays: how high a soul hangs, its particles, when answers and menus come and what the tab list
 * says is assumed (docs/testing.md). Server thread, except [before] and [profile].
 */
internal object SimFairySouls {
	/** Skyblocker's texture of a Fairy Soul, the icon of the Quest Log too. */
	private const val SOUL_TEXTURE = "299ea120bd83d0c81a3c4627f5bce1b12fb03bcb57779c63dcc77e3f4ae8a793"
	private const val PROFILE_NAME = "Peach"

	private class Task(val due: Int, val run: (ServerPlayer) -> Unit)

	/** The stand is only there while the player is near, as the server shows entities. */
	private class Hung(val soul: FairySoul) {
		var stand: ArmorStand? = null
	}

	/** Not saved with its chunk: it would come back as a second one that answers nothing. */
	private class Stand(level: Level) : ArmorStand(EntityTypes.ARMOR_STAND, level) {
		override fun shouldBeSaved() = false
	}

	private val stats = SimSoulStats()
	private val tasks = ArrayList<Task>()
	private val tab = SimTabLines("area")
	@Volatile
	private var profileId = UUID.randomUUID().toString()
	private var state: SimSoulState? = null
	/** The souls of every island of the run, by their ids. */
	private var islands: Map<IslandType, List<String>> = emptyMap()
	/** Where the player was in the last tick. */
	private var island: IslandType? = null
	private var diedAt = -DEAD_TICKS
	private var hung: List<Hung> = emptyList()
	private var tabDue = false
	private var lastClick: Pair<Int, String>? = null

	/** Missing souls the player came near, in order: which one kills them ([SimSettings.SOUL_DEATH_AT]), at which one they are moved away ([SimSettings.SOUL_STRAY_AT]). */
	private val approached = LinkedHashSet<String>()
	private var deathsLeft = 0
	private var strays = false
	private var menusOpened = 0
	/** The disturbances the settings ask for and that have not come yet. */
	private val awaited = LinkedHashSet<String>()

	/** What was found before the start and what the mod is to know of it, for the client. */
	@Volatile
	var before: SimSoulState.Before? = null
		private set

	/** The SkyBlock profile, another one for every server, so that no list of an earlier run counts. */
	val profile: String get() = profileId
	private val isRunning: Boolean get() = state != null
	private val here: IslandType? get() = SimIslands.here?.let { IslandType.valueOf(it.island.type) }

	/** Hangs the souls of the run's islands; [wanted] as in [SimSoulState.before]. Null when they hang, else why not. */
	fun start(server: MinecraftServer, player: ServerPlayer, seed: Long, wanted: String = ""): String? {
		stop(server)
		if (SimIslands.islands.isEmpty()) return "souls hang only in the travel worlds"
		val on = SimIslands.islands.map { IslandType.valueOf(it.type) }.associateWith { FairySouls.on(it) }
		on.entries.firstOrNull { it.value.isEmpty() || SoulArea.of(it.key) == null }?.let { return "there are no Fairy Souls on ${it.key}" }
		if (SimSettings.SOUL_DEATH_HUB.value && IslandType.HUB !in on) return "soulDeathHub needs the Hub among the islands"
		val souls = on.values.flatten()
		val ids = souls.map { it.id }
		val found = try {
			SimSoulState.before(ids, wanted, SimSettings.SOULS_FOUND.value, SimSettings.SOULS_UNKNOWN.value, seed)
		} catch (exception: IllegalArgumentException) {
			return exception.message
		}
		islands = on.mapValues { (_, souls) -> souls.map { it.id } }
		state = SimSoulState(ids, found.found, SimSettings.SOUL_CLICKS.value)
		hung = souls.map(::Hung)
		stats.reset(server.tickCount, found.known, mayDoubt = !SimSettings.SOUL_TAB.value && islands.values.any { here -> shown(here.count { it in found.found }) < here.count { it in found.known } })
		menusOpened = 0
		deathsLeft = if (SimSettings.SOUL_DEATH_AT.value > 0) SimSettings.SOUL_DEATH_TIMES.value else 0
		strays = SimSettings.SOUL_STRAY_AT.value > 0
		if (SimSettings.SOUL_STRAY_LEAVING.value) awaited += SimSettings.SOUL_STRAY_LEAVING.key
		listOf(SimSettings.SOUL_DEATH_AT, SimSettings.SOUL_DEATH_IN_MENU, SimSettings.SOUL_STRAY_AT).filter { it.value > 0 }.mapTo(awaited) { it.key }
		before = found
		SimTia.start(SimTiaTrade.left(found().values.sum()) + SimSettings.TIA_WAITING.value * SimTiaTrade.PRICE)
		player.sendSystemMessage(Component.literal("§aYou are playing on profile: §e$PROFILE_NAME"))
		sendProfileId(player)
		log("START ${on.keys.joinToString()}: ${ids.size} souls, ${found.found.size} found before${found.unknown.let { if (it.isEmpty()) "" else ", not known to the mod: ${it.joinToString()}" }}, seed $seed")
		return null
	}

	/** Also before the world saves: the stands do not stay in it. */
	fun stop(server: MinecraftServer) {
		hung.forEach { it.stand?.discard() }
		tab.remove(server)
		SimTia.clear()
		clear()
	}

	fun reset() {
		clear()
		SimTia.clear()
		tab.reset()
		profileId = UUID.randomUUID().toString()
	}

	private fun clear() {
		hung = emptyList()
		state = null
		islands = emptyMap()
		island = null
		diedAt = -DEAD_TICKS
		before = null
		tasks.clear()
		approached.clear()
		awaited.clear()
		lastClick = null
		TravelSimulation.area = ""
	}

	fun sendProfileId(player: ServerPlayer) = player.sendSystemMessage(Component.literal("§8Profile ID: $profileId"))

	fun status(): String {
		val state = state ?: return "§7No souls hang here; /hlt souls start"
		return "§d${islands.keys.joinToString { it.displayName }}: ${state.found.size}/${state.ids.size} found, ${hung.count { it.stand != null }} in sight"
	}

	/** Writes the run's report into the log; [held]: the keys that are down after the end. */
	fun report(server: MinecraftServer, end: SimSoulStats.End, held: List<String>) {
		val state = state ?: return
		stats.report(server.tickCount, state.ids, before?.found?.size ?: 0, state.missing, islands.mapKeys { it.key.name }).forEach { log("RUN $it") }
		val tia = SimTia.trade.takeIf { IslandType.HUB in islands }
		tia?.let { log("RUN ${it.report()}") }
		// In a row it goes to her at the end, if it knows her menu.
		val failures = stats.failures(end, state.missing, awaited, held) + tia?.failures(isDone = end.isDone && islands.size > 1 && !SimSettings.TIA_FOREIGN_MENU.value).orEmpty()
		log("RUN RESULT ${if (failures.isEmpty()) "ok" else "FAILED: ${failures.joinToString()}"}${end.cut?.let { " (the run was cut: $it)" } ?: ""}")
	}

	fun tick(server: MinecraftServer) {
		if (!isRunning || TravelSimulation.isBetweenServers) return
		val player = server.playerList.players.firstOrNull() ?: return
		val now = server.tickCount
		if (island != here) {
			island = here
			tabDue = true
			TravelSimulation.area = here?.let(SoulArea::of)?.label.orEmpty()
			here?.let { stats.onIsland(it.name, now) }
		}
		SimTia.tick(player)
		if (now % HANG_INTERVAL == 0) hung.forEach { hang(player, it) }
		if (now % PARTICLE_INTERVAL == 0) hung.forEach { sparkle(player, it) }
		stats.onTick(now, player.x, player.y, player.z, player.containerMenu !== player.inventoryMenu)
		val due = tasks.filter { it.due <= now }
		tasks.removeAll(due)
		due.forEach { it.run(player) }
		if (tabDue && now % TAB_INTERVAL == 0) showTab(server)
		watchNear(player)
	}

	fun later(server: MinecraftServer, ticks: Int, run: (ServerPlayer) -> Unit) {
		tasks += Task(server.tickCount + ticks, run)
	}

	// ── Souls ───────────────────────────────────────────────────────────

	private fun hang(player: ServerPlayer, hung: Hung) {
		val away = if (hung.soul.island == here) hung.soul.at.distSqr(player.blockPosition()) else Double.MAX_VALUE
		val stand = hung.stand
		if (stand != null) {
			if (away <= GONE * GONE && !stand.isRemoved) return
			stand.discard()
			hung.stand = null
		}
		val level = player.level()
		if (away > SEEN * SEEN || !level.isPositionEntityTicking(hung.soul.at)) return
		val made = Stand(level)
		made.isInvisible = true
		made.isNoGravity = true
		made.setPermanentlyInvulnerable(true)
		made.setItemSlot(EquipmentSlot.HEAD, EspSkins.headStack(SOUL_TEXTURE))
		val at = hung.soul.at
		made.snapTo(at.x + 0.5 + SimSettings.SOUL_STAND_ASIDE.value, at.y + SimSettings.SOUL_STAND_UP.value, at.z + 0.5, 0.0f, 0.0f)
		level.addFreshEntity(made)
		hung.stand = made
	}

	private fun sparkle(player: ServerPlayer, hung: Hung) {
		if (hung.stand == null || hung.soul.at.distSqr(player.blockPosition()) > SPARKLE * SPARKLE) return
		val at = Vec3.atCenterOf(hung.soul.at)
		val kind = if (state?.isFound(hung.soul.id) == true) ParticleTypes.CRIT else ParticleTypes.PORTAL
		player.level().sendParticles(player, kind, false, false, at.x, at.y, at.z, PARTICLES, PARTICLE_SPREAD, PARTICLE_SPREAD, PARTICLE_SPREAD, 0.0)
	}

	/** A right or a left click on an entity: true when it is a soul. One click of the player may arrive as several packets of a tick. */
	fun onClick(player: ServerPlayer, entity: Entity): Boolean {
		val soul = hung.firstOrNull { it.stand === entity }?.soul ?: return false
		val now = player.level().server.tickCount
		if (lastClick == now to soul.id) return true
		lastClick = now to soul.id
		val away = sqrt(entity.boundingBox.distanceToSqr(player.eyePosition))
		InputLatency.submit(player, "fairy soul", trace = false) { clicker, _ -> take(clicker, soul, away) }
		return true
	}

	private fun take(player: ServerPlayer, soul: FairySoul, away: Double) {
		val state = state ?: return
		val server = player.level().server
		if (away > player.entityInteractionRange() + REACH_TOLERANCE) {
			stats.onTooFar(soul.id)
			return log("CLICK ${soul.id} from ${number(away)} blocks: too far away")
		}
		stats.onClick(soul.id, server.tickCount)
		val answer = state.click(soul.id)
		log("CLICK ${soul.id} from ${number(away)} blocks: ${answer ?: "needs one more"}")
		if (answer == null) return
		later(server, SimSettings.SOUL_ANSWER_DELAY.value) { clicker ->
			if (answer == SimSoulState.Answer.FOUND && SimSettings.SOUL_STRAY_LEAVING.key in awaited && islands[soul.island].orEmpty().none { it in state.missing }) strayLeaving(clicker, soul.id)
			stats.onAnswer(soul.id, answer == SimSoulState.Answer.FOUND, server.tickCount)
			clicker.sendSystemMessage(Component.literal(answer.line))
			if (answer == SimSoulState.Answer.FOUND) {
				tabDue = true
				SimTia.trade?.onFound()
			}
			log("ANSWER ${soul.id} $answer, ${state.found.size}/${state.ids.size}")
		}
	}

	/** Puts the player on a floor from which the first soul of [ids] with one is in reach and in sight; its id, or null when none has one. */
	fun goBeside(player: ServerPlayer, ids: List<String>): String? {
		val level = player.level()
		for (soul in hung.map { it.soul }.filter { it.id in ids }.sortedBy { ids.indexOf(it.id) }) {
			val middle = Vec3.atCenterOf(soul.at)
			val floor = SimPortal.floorNear(level, soul.at, BESIDE) { cell ->
				val eye = Vec3.atBottomCenterOf(cell).add(0.0, player.eyeHeight.toDouble(), 0.0)
				cell != soul.at && eye.distanceTo(middle) <= BESIDE &&
					level.clip(ClipContext(eye, middle, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player)).type == HitResult.Type.MISS
			} ?: continue
			AotvSimulation.teleport(player, Vec3.atBottomCenterOf(floor))
			return soul.id
		}
		return null
	}

	fun onWarp(player: ServerPlayer, command: Boolean) {
		if (isRunning) stats.onWarp(command, player.level().server.tickCount)
	}

	fun onPortal() = stats.onPortal()

	// ── Death ───────────────────────────────────────────────────────────

	private fun watchNear(player: ServerPlayer) {
		val state = state ?: return
		val eye = player.eyePosition
		for (soul in hung.map { it.soul }) {
			val id = soul.id
			if (soul.island != here || state.isFound(id)) continue
			val away = sqrt(Vec3.atCenterOf(soul.at).distanceToSqr(eye))
			if (away > NEAR) continue
			stats.onNear(id, away)
			if (deathsLeft == 0 && !strays || away > DEADLY) continue
			approached += id
			val place = approached.indexOf(id) + 1
			if (deathsLeft > 0 && place == SimSettings.SOUL_DEATH_AT.value) {
				deathsLeft--
				awaited -= SimSettings.SOUL_DEATH_AT.key
				return die(player, id)
			}
			if (strays && place == SimSettings.SOUL_STRAY_AT.value) return stray(player, id)
		}
	}

	/** As when staff moves the player: no line in the chat, and with [SimSettings.WARP_NEW_SERVER] another server. The bot has to stop. */
	private fun stray(player: ServerPlayer, soul: String) {
		strays = false
		awaited -= SimSettings.SOUL_STRAY_AT.key
		stats.onStray(soul, player.level().server.tickCount)
		log("STRAY at $soul: moved to the spawn without a word")
		TravelSimulation.moveTo(player, SimIslands.here?.landing ?: TestWorld.landing)
	}

	/** The hit holds the `/warp` to the next island back ([WarpLimits.FIGHT_MS]); in the middle of that wait the player is moved. */
	private fun strayLeaving(player: ServerPlayer, soul: String) {
		awaited -= SimSettings.SOUL_STRAY_LEAVING.key
		player.hurtServer(player.level(), player.damageSources().generic(), 1.0f)
		later(player.level().server, LEAVING_TICKS) { stray(it, soul) }
	}

	/** `/hlt souls die`, or a death the terrain brought: true when the souls hang here and the player is back at the island's spawn. */
	fun onDeath(player: ServerPlayer): Boolean {
		if (!isRunning) return false
		die(player, null)
		return true
	}

	/** SkyBlock has no death screen: the line in the chat, and the player stands at the spawn with full health, or with [SimSettings.SOUL_DEATH_HUB] in the Hub. */
	private fun die(player: ServerPlayer, soul: String?) {
		val now = player.level().server.tickCount
		// Still falling, or burning, on the way to the Hub.
		if (now - diedAt < DEAD_TICKS) return
		diedAt = now
		val at = player.position()
		player.sendSystemMessage(Component.literal("§c ☠ §r§7You died."))
		player.sendSystemMessage(Component.literal("§cYou died and lost 1,000 coins!"))
		player.health = player.maxHealth
		player.clearFire()
		val inMenu = player.containerMenu !== player.inventoryMenu
		if (inMenu) player.closeContainer()
		val hub = if (SimSettings.SOUL_DEATH_HUB.value) SimIslands.place(player.level().server, IslandType.HUB.name) else null
		// In the next tick: vanilla is still at work on what killed them.
		if (hub != null && hub !== SimIslands.here) TravelSimulation.moveTo(player, hub.landing, 1, hub) else AotvSimulation.teleport(player, SimIslands.here?.landing ?: TestWorld.landing)
		stats.onDeath(soul, player.level().server.tickCount, inMenu)
		log("DEATH at ${number(at.x)},${number(at.y)},${number(at.z)}${soul?.let { ", soul $it" } ?: ""}${if (inMenu) ", in a menu" else ""}")
	}

	// ── Menus ───────────────────────────────────────────────────────────

	/** Opens [page] after [SimSettings.SOUL_MENU_LAG], as the answer to a command or a click. False without souls. */
	fun open(player: ServerPlayer, page: SoulPage): Boolean {
		if (!isRunning) return false
		later(player.level().server, SimSettings.SOUL_MENU_LAG.value) { show(it, page) }
		return true
	}

	private fun show(player: ServerPlayer, page: SoulPage) {
		val items = SoulPages.items(page, found()).associateBy { it.slot }
		stats.onMenu(page)
		log("MENU ${page.title}")
		SimMenu.open(player, page.title, SoulPages.SIZE / 9, items.mapValues { (_, item) -> stack(item) }) { clicker, slot ->
			val item = items[slot]
			// Not in here: the server is still at work on this menu's click.
			if (item?.closes == true) later(clicker.level().server, 0) { it.closeContainer() }
			item?.opens?.let { open(clicker, it) }
		}
		// Before anyone has read it.
		if (++menusOpened == SimSettings.SOUL_DEATH_IN_MENU.value) later(player.level().server, MENU_DEATH_TICKS) {
			awaited -= SimSettings.SOUL_DEATH_IN_MENU.key
			die(it, null)
		}
	}

	/** What the guide makes of [found] souls of this island. */
	private fun shown(found: Int): Int = (found - SimSettings.SOUL_MENU_FEWER.value).coerceAtLeast(0)

	/** By area, what the guide counts. */
	private fun found(): Map<SoulArea, Int> = SoulArea.entries.associateWith { area ->
		val souls = islands[area.island]
		if (souls != null) shown(souls.count { state?.isFound(it) == true }) else if (SimSettings.SOUL_OTHERS_FOUND.value) area.total else 0
	}

	private fun stack(item: SoulPageItem): ItemStack {
		val made = when (item.icon) {
			SoulPageItem.Icon.SOUL -> EspSkins.headStack(SOUL_TEXTURE)
			SoulPageItem.Icon.HEAD -> ItemStack(Items.PLAYER_HEAD)
			SoulPageItem.Icon.PAPER -> ItemStack(Items.PAPER)
			SoulPageItem.Icon.BOOK -> ItemStack(Items.BOOK)
			SoulPageItem.Icon.QUILL -> ItemStack(Items.WRITABLE_BOOK)
			SoulPageItem.Icon.CLOCK -> ItemStack(Items.CLOCK)
			SoulPageItem.Icon.PLATE -> ItemStack(Items.LIGHT_WEIGHTED_PRESSURE_PLATE)
			SoulPageItem.Icon.ARROW -> ItemStack(Items.ARROW)
			SoulPageItem.Icon.BARRIER -> ItemStack(Items.BARRIER)
		}
		return SimMenu.button(made, item.name, item.lore)
	}

	// ── Tab list ────────────────────────────────────────────────────────

	/** Switches the tab list's line about the souls. */
	fun countInTab(shown: Boolean) {
		SimSettings.SOUL_TAB.set(shown)
		tabDue = true
	}

	private fun showTab(server: MinecraftServer) {
		val state = state ?: return
		val area = here?.let(SoulArea::of) ?: return
		val found = islands[here].orEmpty().count(state::isFound)
		tabDue = false
		tab.show(
			server,
			listOfNotNull(
				"§b§lArea: §r§7${area.label}", " Fairy Souls: §e$found§7/§d${area.total}".takeIf { SimSettings.SOUL_TAB.value }, "§e§lProfile: §r§a$PROFILE_NAME",
			).map { Component.literal(it) },
		)
	}

	private fun number(value: Double) = String.format(Locale.ROOT, "%.1f", value)

	private fun log(text: String) = TestWorld.LOGGER.info("[SimFairySouls] {}", text)

	/** How near a soul has to be to be seen, and how far it stays; from how near its particles show. */
	private const val SEEN = 48.0
	private const val GONE = 64.0
	private const val SPARKLE = 32.0
	private const val HANG_INTERVAL = 10
	private const val PARTICLE_INTERVAL = 10
	private const val PARTICLES = 5
	private const val PARTICLE_SPREAD = 0.25
	private const val TAB_INTERVAL = 20

	/** The player goes on while their click is on its way. */
	private const val REACH_TOLERANCE = 1.0
	/** Blocks around a soul in which the report counts how near the player came, and in which they die on demand. */
	private const val NEAR = 32.0
	private const val DEADLY = 5.0
	private const val MENU_DEATH_TICKS = 3
	private const val LEAVING_TICKS = 60
	private const val BESIDE = 2
	/** A death takes so long: another one in it is none. */
	private const val DEAD_TICKS = 3
}
