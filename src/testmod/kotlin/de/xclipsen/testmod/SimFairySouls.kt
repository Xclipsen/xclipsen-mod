package de.xclipsen.testmod

import de.xclipsen.ircbridge.EspSkins
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.fairysouls.FairySoul
import de.xclipsen.ircbridge.fairysouls.FairySouls
import de.xclipsen.ircbridge.fairysouls.ShownCount
import net.minecraft.core.component.DataComponents
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.SimpleContainer
import net.minecraft.world.SimpleMenuProvider
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntitySpawnReason
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemLore
import net.minecraft.world.phys.Vec3
import java.util.Locale
import java.util.UUID
import kotlin.math.sqrt

/**
 * The Fairy Souls of a travel world's island (`/hlt souls start`, scenario `fairysouls` of [AutoTest]), for the Auto Fairy Souls bot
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

	private val stats = SimSoulStats()
	private val tasks = ArrayList<Task>()
	private val tab = SimTabLines("area")
	@Volatile
	private var profileId = UUID.randomUUID().toString()
	private var area: SoulArea? = null
	private var state: SimSoulState? = null
	private var hung: List<Hung> = emptyList()
	private var tabDue = false
	private var lastClick: Pair<Int, String>? = null

	/** Missing souls the player came near, in order: which one kills them ([SimSettings.SOUL_DEATH_AT]). */
	private val approached = LinkedHashSet<String>()
	private var deathsLeft = 0

	/** What was found before the start and what the mod is to know of it, for the client. */
	@Volatile
	var before: SimSoulState.Before? = null
		private set

	/** The SkyBlock profile, another one for every server, so that no list of an earlier run counts. */
	val profile: String get() = profileId
	private val isRunning: Boolean get() = state != null

	/** Hangs the souls of the world's island; [wanted] as in [SimSoulState.before]. Null when they hang, else why not. */
	fun start(server: MinecraftServer, player: ServerPlayer, seed: Long, wanted: String = ""): String? {
		stop(server)
		val island = TestWorld.world?.travel?.let { IslandType.valueOf(it.type) } ?: return "souls hang only in the travel worlds"
		val souls = FairySouls.on(island)
		val here = SoulArea.of(island)
		if (souls.isEmpty() || here == null) return "there are no Fairy Souls on $island"
		val ids = souls.map { it.id }
		val found = try {
			SimSoulState.before(ids, wanted, SimSettings.SOULS_FOUND.value, SimSettings.SOULS_UNKNOWN.value, seed)
		} catch (exception: IllegalArgumentException) {
			return exception.message
		}
		area = here
		state = SimSoulState(ids, found.found, SimSettings.SOUL_CLICKS.value)
		hung = souls.map(::Hung)
		stats.reset(server.tickCount, found.known)
		deathsLeft = if (SimSettings.SOUL_DEATH_AT.value > 0) SimSettings.SOUL_DEATH_TIMES.value else 0
		before = found
		tabDue = true
		TravelSimulation.area = here.label
		player.sendSystemMessage(Component.literal("§aYou are playing on profile: §e$PROFILE_NAME"))
		sendProfileId(player)
		log("START $island: ${ids.size} souls, ${found.found.size} found before${found.unknown.let { if (it.isEmpty()) "" else ", not known to the mod: ${it.joinToString()}" }}, seed $seed")
		return null
	}

	/** Also before the world saves: the stands do not stay in it. */
	fun stop(server: MinecraftServer) {
		hung.forEach { it.stand?.discard() }
		tab.remove(server)
		clear()
	}

	fun reset() {
		clear()
		tab.reset()
		profileId = UUID.randomUUID().toString()
	}

	private fun clear() {
		hung = emptyList()
		state = null
		area = null
		before = null
		tasks.clear()
		approached.clear()
		lastClick = null
		TravelSimulation.area = ""
	}

	fun sendProfileId(player: ServerPlayer) = player.sendSystemMessage(Component.literal("§8Profile ID: $profileId"))

	fun status(): String {
		val state = state ?: return "§7No souls hang here; /hlt souls start"
		return "§d${area?.label}: ${state.found.size}/${state.ids.size} found, ${hung.count { it.stand != null }} in sight"
	}

	/** Writes the run's report into the log; [botRan] false when there was no bot to start. */
	fun report(server: MinecraftServer, botRan: Boolean) {
		val state = state ?: return
		stats.report(server.tickCount, state.ids, before?.found?.size ?: 0, state.missing).forEach { log("RUN $it") }
		val failures = stats.failures(botRan)
		log("RUN RESULT ${if (failures.isEmpty()) "ok" else "FAILED: ${failures.joinToString()}"}")
	}

	fun tick(server: MinecraftServer) {
		if (!isRunning) return
		val player = server.playerList.players.firstOrNull() ?: return
		val now = server.tickCount
		if (now % HANG_INTERVAL == 0) hung.forEach { hang(player, it) }
		if (now % PARTICLE_INTERVAL == 0) hung.forEach { sparkle(player, it) }
		stats.onTick(now, player.x, player.y, player.z, player.containerMenu !== player.inventoryMenu)
		val due = tasks.filter { it.due <= now }
		tasks.removeAll(due)
		due.forEach { it.run(player) }
		if (tabDue && now % TAB_INTERVAL == 0) showTab(server)
		watchNear(player)
	}

	private fun later(server: MinecraftServer, ticks: Int, run: (ServerPlayer) -> Unit) {
		tasks += Task(server.tickCount + ticks, run)
	}

	// ── Souls ───────────────────────────────────────────────────────────

	private fun hang(player: ServerPlayer, hung: Hung) {
		val away = hung.soul.at.distSqr(player.blockPosition())
		val stand = hung.stand
		if (stand != null) {
			if (away <= GONE * GONE && !stand.isRemoved) return
			stand.discard()
			hung.stand = null
		}
		val level = player.level()
		if (away > SEEN * SEEN || !level.isPositionEntityTicking(hung.soul.at)) return
		val made = EntityTypes.ARMOR_STAND.create(level, EntitySpawnReason.COMMAND) ?: return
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
			stats.onAnswer(soul.id, answer == SimSoulState.Answer.FOUND, server.tickCount)
			clicker.sendSystemMessage(Component.literal(answer.line))
			tabDue = tabDue || answer == SimSoulState.Answer.FOUND
			log("ANSWER ${soul.id} $answer, ${state.found.size}/${state.ids.size}")
		}
	}

	/** Puts the player on a floor from which the first soul of [ids] with one can be clicked; its id, or null when none has one. */
	fun goBeside(player: ServerPlayer, ids: List<String>): String? {
		val level = player.level()
		for (soul in hung.map { it.soul }.filter { it.id in ids }.sortedBy { ids.indexOf(it.id) }) {
			val middle = Vec3.atCenterOf(soul.at)
			val floor = SimPortal.floorNear(level, soul.at, BESIDE) { cell ->
				cell != soul.at && Vec3.atBottomCenterOf(cell).add(0.0, player.eyeHeight.toDouble(), 0.0).distanceTo(middle) <= BESIDE
			} ?: continue
			AotvSimulation.teleport(player, Vec3.atBottomCenterOf(floor))
			return soul.id
		}
		return null
	}

	fun onWarp(command: Boolean) {
		if (isRunning) stats.onWarp(command)
	}

	// ── Death ───────────────────────────────────────────────────────────

	private fun watchNear(player: ServerPlayer) {
		val state = state ?: return
		val eye = player.eyePosition
		for (id in state.missing) {
			val soul = hung.first { it.soul.id == id }.soul
			val away = sqrt(Vec3.atCenterOf(soul.at).distanceToSqr(eye))
			if (away > NEAR) continue
			stats.onNear(id, away)
			if (deathsLeft == 0 || away > DEADLY) continue
			approached += id
			if (approached.indexOf(id) == SimSettings.SOUL_DEATH_AT.value - 1) {
				deathsLeft--
				return die(player, id)
			}
		}
	}

	/** `/hlt souls die`, or a death the terrain brought: true when the souls hang here and the player is back at the island's spawn. */
	fun onDeath(player: ServerPlayer): Boolean {
		if (!isRunning) return false
		die(player, null)
		return true
	}

	/** SkyBlock has no death screen: the line in the chat, and the player stands at the spawn with full health. */
	private fun die(player: ServerPlayer, soul: String?) {
		val at = player.position()
		player.sendSystemMessage(Component.literal("§c ☠ §r§7You died."))
		player.sendSystemMessage(Component.literal("§cYou died and lost 1,000 coins!"))
		player.health = player.maxHealth
		player.clearFire()
		if (player.containerMenu !== player.inventoryMenu) player.closeContainer()
		AotvSimulation.teleport(player, TestWorld.landing)
		stats.onDeath(soul, player.level().server.tickCount)
		log("DEATH at ${number(at.x)},${number(at.y)},${number(at.z)}${soul?.let { ", soul $it" } ?: ""}")
	}

	// ── Menus ───────────────────────────────────────────────────────────

	/** Opens [page] after [SimSettings.SOUL_MENU_LAG], as the answer to a command or a click. False without souls. */
	fun open(player: ServerPlayer, page: SoulPage): Boolean {
		if (!isRunning) return false
		later(player.level().server, SimSettings.SOUL_MENU_LAG.value) { show(it, page) }
		return true
	}

	private fun show(player: ServerPlayer, page: SoulPage) {
		val items = SoulPages.items(page, counts() ?: return)
		val chest = SimpleContainer(SoulPages.SIZE)
		for (slot in 0 until SoulPages.SIZE) chest.setItem(slot, stack(Items.BLACK_STAINED_GLASS_PANE, " "))
		for (item in items) chest.setItem(item.slot, stack(item))
		stats.onMenu(page.title)
		log("MENU ${page.title}")
		player.openMenu(SimpleMenuProvider({ id, inventory, _ -> Menu(id, inventory, chest, items) }, Component.literal(page.title)))
	}

	/** A menu whose items only do something when clicked: nothing can be taken or put in, the client gets back what it moved. */
	private class Menu(id: Int, inventory: Inventory, chest: SimpleContainer, private val items: List<SoulPageItem>) :
		ChestMenu(MenuType.GENERIC_9x6, id, inventory, chest, SoulPages.SIZE / 9) {
		override fun clicked(slotId: Int, button: Int, input: ContainerInput, player: Player) {
			val item = items.firstOrNull { it.slot == slotId } ?: return
			if (player !is ServerPlayer) return
			// Not in here: the server is still at work on this menu's click.
			if (item.closes) later(player.level().server, 0) { it.closeContainer() }
			item.opens?.let { open(player, it) }
		}

		override fun quickMoveStack(player: Player, index: Int): ItemStack = ItemStack.EMPTY
	}

	private fun counts(): Map<SoulArea, ShownCount>? {
		val state = state ?: return null
		return SoulArea.entries.associateWith { ShownCount(if (it == area) state.found.size else if (SimSettings.SOUL_OTHERS_FOUND.value) it.total else 0, it.total) }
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
		return named(made, item.name).also { it.set(DataComponents.LORE, ItemLore(item.lore.map(::line))) }
	}

	private fun stack(item: net.minecraft.world.item.Item, name: String): ItemStack = named(ItemStack(item), name)

	private fun named(stack: ItemStack, name: String): ItemStack = stack.also { it.set(DataComponents.CUSTOM_NAME, line(name)) }

	private fun line(text: String): Component = Component.literal(text).withStyle { it.withItalic(false) }

	// ── Tab list ────────────────────────────────────────────────────────

	private fun showTab(server: MinecraftServer) {
		val state = state ?: return
		val area = area ?: return
		tabDue = false
		tab.show(
			server,
			listOf("§b§lArea: §r§7${area.label}", " Fairy Souls: §e${state.found.size}§7/§d${area.total}", "§e§lProfile: §r§a$PROFILE_NAME").map { Component.literal(it) },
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
	private const val BESIDE = 2
}
