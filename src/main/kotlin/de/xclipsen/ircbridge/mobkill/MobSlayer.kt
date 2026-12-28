package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.EntityLabels
import de.xclipsen.ircbridge.EspNameMatchMode
import de.xclipsen.ircbridge.EspRule
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.MenuClicks
import de.xclipsen.ircbridge.automation.SentCommands
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.TravelGoal
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import de.xclipsen.ircbridge.loot.LootTracker
import de.xclipsen.ircbridge.slayer.AtonedDangers
import de.xclipsen.ircbridge.slayer.MaddoxFlow
import de.xclipsen.ircbridge.slayer.MaddoxTexts
import de.xclipsen.ircbridge.slayer.RevenantAttribution
import de.xclipsen.ircbridge.slayer.RevenantNames
import de.xclipsen.ircbridge.slayer.SlayerOwnerTag
import de.xclipsen.ircbridge.slayer.SlayerRun
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import net.minecraft.world.entity.Display
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.item.DyeColor
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import org.slf4j.LoggerFactory
import java.util.Optional
import kotlin.math.hypot

/** What [MobSlayer] needs of the bot. */
internal interface SlayerHost {
	val tick: Long
	val traveler: Traveler
	val cells: WarpCells?
	val footwork: MobFootwork

	/** The mobs of the last scan. */
	val mobs: List<MobScanner.Seen>

	/** Ends what the bot is at: from now on the body is not its own, until [MobSlayer.tick] is false. */
	fun letGo()
	fun body(player: LocalPlayer): MobFootwork.Body
	fun announce(message: String)
}

/**
 * The Revenant slayer in the Mob Killing bot (docs/mob-killing.md): [SlayerRun] with the game around it. It tells the bot whose the
 * bosses and minibosses are, which of them come first and with which weapon, keeps the feet off the T5 boss's TNT and away from its
 * lightning ([AtonedDangers]), and starts the next quest through Maddox' own menus: nothing else is ever clicked, and a menu that is not
 * as expected is closed. Quests, bosses and every step of a call are logged with the texts Hypixel showed. Client thread.
 */
internal class MobSlayer(private val host: SlayerHost) {
	private var run: SlayerRun? = null
	private val dangers = AtonedDangers()
	private var boss: Entity? = null
	private var bossId = NO_BOSS
	private var bossName = ""
	private val seenLabels = HashSet<String>()
	private val refused = HashSet<String>()
	private var lastDetail = ""
	private var isFleeing = false
	private var fleeTo = NO_CELL

	/** What it is at for the HUD, or null when the bot has the body. */
	var doing: String? = null
		private set
	val isOn: Boolean get() = run != null

	/** The quest for the HUD, or null without the slayer. */
	val questLabel: String? get() = run?.let { it.quest.describe() ?: "No quest" }

	/** A run begins: the entries for the mobs of the slayer, none without it. */
	fun start(client: Minecraft, config: BridgeConfig): List<MobKillingRule> {
		clear()
		if (!isWanted(config)) return emptyList()
		val now = System.currentTimeMillis()
		val next = SlayerRun(config.mobKillingSlayerTier, config.mobKillingSlayerMinPurse.toLong())
		next.onSidebar(LocationTracker.sidebarLines(client), now)
		next.otherQuest(now)?.let {
			host.announce("a ${it.label} quest is running: going on without the Revenant slayer.")
			return emptyList()
		}
		run = next
		LOGGER.info("Mob Killing: slayer on, quest {}", next.quest.describe() ?: "none")
		return rules(config)
	}

	/** The run is over: a menu of ours is closed. */
	fun stop() {
		val flow = run?.flow
		if (flow?.abort("stopped", System.currentTimeMillis()) == MaddoxFlow.Action.Close) close()
		clear()
	}

	private fun clear() {
		run = null
		dangers.clear()
		boss = null
		bossId = NO_BOSS
		seenLabels.clear()
		refused.clear()
		lastDetail = ""
		isFleeing = false
		doing = null
	}

	/** The zombies of the Rift count for no Revenant quest. */
	private fun isWanted(config: BridgeConfig): Boolean = config.mobKillingSlayerEnabled && LocationTracker.currentIsland != IslandType.THE_RIFT

	/** The hotbar slots (1..9) it hits with besides the module's weapon. */
	fun weaponSlots(config: BridgeConfig): List<Int> =
		if (isWanted(config)) listOf(config.mobKillingBossWeaponSlot, config.mobKillingMinibossWeaponSlot).filter { it > 0 } else emptyList()

	// ── What the bot asks ─────────────────────────────────────────────

	/** The player's own boss or miniboss: before all others, nobody else's and never given up for long. */
	fun isOwn(id: Int): Boolean = run?.isOwn(id) == true

	fun isForeign(id: Int): Boolean = run?.isForeign(id) == true

	/** The own T5 boss lives: only the left click hurts it, and the mana is saved. */
	val isMeleeOnly: Boolean get() = run?.isMeleeOnly == true

	/** Breaks wait for the own boss and for a call. */
	val waits: Boolean get() = run?.waits == true

	/** Maddox' menu may be open: nothing else is to be done with the hands. */
	val isInMenu: Boolean get() = run?.flow?.inMenu == true

	/** Why the bot must stop, or null. */
	val stopReason: String? get() = run?.stopReason

	/** Whether [screen] is the menu a call has asked for. */
	fun expects(screen: Screen): Boolean = screen is AbstractContainerScreen<*> && run?.flow?.acceptsScreen(title(screen), System.currentTimeMillis()) == true

	// ── What there is to see and read ─────────────────────────────────

	/** With every scan of the bot. */
	fun look(level: ClientLevel, player: LocalPlayer) {
		val run = run ?: return
		val now = System.currentTimeMillis()
		val others = level.players().filter { it !== player && it.uuid.version() == REAL_PLAYER && !it.isSpectator }
		val mobs = host.mobs.mapNotNull { seen ->
			// The label of the own boss may be missing for a look, or say something else during its countdown.
			val name = seen.facts.nametags.firstOrNull { RevenantNames.isBoss(it.name) || RevenantNames.isMiniboss(it.name) }?.name ?: bossName.takeIf { seen.id == bossId } ?: return@mapNotNull null
			val entity = seen.entity
			val owner = seen.facts.summoner ?: if (RevenantNames.isBoss(name)) SlayerOwnerTag.ownerOf(labelsAbove(level, entity)) else null
			RevenantAttribution.Mob(seen.id, entity.uuid, entity.x, entity.y, entity.z, name, owner, others.any { it.distanceTo(entity) <= OTHERS_BLOCKS })
		}
		run.onScan(mobs, player.plainTextName, player.x, player.y, player.z, host.tick, now)
		dangers.prune(host.tick)
		val own = run.ownBoss
		boss = own?.let { host.mobs.firstOrNull { seen -> seen.id == it.id }?.entity }
		val labels = boss?.let { labelsAbove(level, it) }.orEmpty()
		if (own != null && own.id != bossId) LOGGER.info("Mob Killing: own boss {} (id {}, tier {})", own.name, own.id, run.bossTier)
		bossId = own?.id ?: NO_BOSS
		bossName = own?.name.orEmpty()
		// How the labels look and what they say in the fight is not known for sure.
		for (label in labels) if (seenLabels.size < MOST_LABELS && seenLabels.add(label.replace(NUMBER, "#"))) LOGGER.info("Mob Killing: label of the own boss: {}", label)
		if (own != null && run.isMeleeOnly) dangers.follow(own.x, own.z, labels.any { it.startsWith(AtonedDangers.BOOM) }, host.tick) else dangers.clear()
	}

	/** What the armor stands above [mob] say, also those too high above it to be told as its labels. */
	private fun labelsAbove(level: ClientLevel, mob: Entity): List<String> =
		level.getEntities(mob, mob.boundingBox.inflate(LABEL_BESIDE, 0.0, LABEL_BESIDE).expandTowards(0.0, LABEL_ABOVE, 0.0)) { it is ArmorStand || it is Display.TextDisplay }
			.filter { it.hasCustomName() || it is Display.TextDisplay }.flatMap(EntityLabels::names).filter(String::isNotBlank).distinct()

	/** From the level chunk mixin, for every block that changes in the client's world. */
	fun onBlockChanged(pos: BlockPos, state: BlockState) {
		if (isMeleeOnly) dangers.onBlock(pos.x, pos.y, pos.z, state.block in CIRCLE, host.tick)
	}

	/** A line of the server's chat. */
	fun onMessage(message: Component) {
		val run = run ?: return
		val now = System.currentTimeMillis()
		val text = EspRule.cleanText(message.string, MAX_TEXT)
		if (CALL_LINES.any(text::contains)) LOGGER.info("Mob Killing: slayer chat: {}", text)
		apply(Minecraft.getInstance(), run.onChat(text, now))
		commandIn(message)?.let { run.flow.onLink(it, now) }
	}

	/** The command of the first link in [message], or null. */
	private fun commandIn(message: Component): String? {
		var found: String? = null
		message.visit({ style, _ ->
			if (found == null) found = (style.clickEvent as? ClickEvent.RunCommand)?.command()
			Optional.empty<Unit>()
		}, Style.EMPTY)
		return found
	}

	// ── Each tick ─────────────────────────────────────────────────────

	/**
	 * One tick of the bot, before its own: true while the slayer has the body. A call begins only when the bot [mayStart] one, and it
	 * stands still from then on.
	 */
	fun tick(client: Minecraft, player: LocalPlayer, mayStart: Boolean): Boolean {
		doing = null
		val run = run ?: return false
		if (keepsOffBlast(player)) return true
		val now = System.currentTimeMillis()
		if (host.tick % SIDEBAR_TICKS == 0L) run.onSidebar(LocationTracker.sidebarLines(client), now)
		readMenu(client, run.flow, now)
		val standing = player.onGround() && hypot(player.deltaMovement.x, player.deltaMovement.z) < STANDING
		apply(client, run.tick(now, mayStart, standing, SentCommands.maySend(now)))
		run.takeCosts().takeIf { it > 0.0 }?.let { coins ->
			LootTracker.bookCosts(coins)
			LOGGER.info("Mob Killing: slayer quest for {} coins", coins.toLong())
		}
		report(client, run.flow)
		if (!run.flow.busy) {
			// One of Maddox' menus that came too late.
			if (client.gui.screen()?.let(::expects) == true) close()
			return false
		}
		doing = "Starting a slayer quest"
		stand()
		return true
	}

	/** The health is low: a call is broken off, so that the bot can heal and fight; a new try comes later. */
	fun hangUp(client: Minecraft) {
		val run = run ?: return
		apply(client, run.flow.hangUp("low health", System.currentTimeMillis()))
	}

	private fun stand() {
		host.letGo()
		// The feet may still run on after a Wither Impact.
		if (host.traveler.phase == Traveler.Phase.HOLDING && !WalkKeys.active) return
		host.traveler.hold()
		AutomationInput.sneak = false
	}

	/** Every step of a call goes to the log; that there is no quest for a while, to the player, once for each reason. */
	private fun report(client: Minecraft, flow: MaddoxFlow) {
		if (flow.detail == lastDetail) return
		lastDetail = flow.detail
		LOGGER.info("Mob Killing: slayer: {} ({})", flow.detail, flow.phase)
		if (flow.phase != MaddoxFlow.Phase.UNAVAILABLE && flow.phase != MaddoxFlow.Phase.FAILED) return
		if (refused.add(flow.problem)) host.announce("no slayer quest: ${flow.problem}; going on without one.")
	}

	private fun apply(client: Minecraft, action: MaddoxFlow.Action) {
		when (action) {
			MaddoxFlow.Action.None -> Unit
			is MaddoxFlow.Action.Command -> client.connection?.sendCommand(action.command)
			is MaddoxFlow.Action.Click -> openMenu(client)?.takeIf { title(it) == action.title }?.let { MenuClicks.leftClick(client, it.menu, action.slot) }
			MaddoxFlow.Action.Close -> close()
		}
	}

	private fun openMenu(client: Minecraft): AbstractContainerScreen<*>? = client.gui.screen() as? AbstractContainerScreen<*>

	private fun title(screen: Screen): String = EspRule.cleanText(screen.title.string, MAX_TEXT)

	/** Shows the call the menu it waits for. */
	private fun readMenu(client: Minecraft, flow: MaddoxFlow, now: Long) {
		if (!flow.inMenu) return
		val screen = openMenu(client) ?: return
		val title = title(screen)
		if (!flow.reads(title)) return
		val items = screen.menu.slots.dropLast(PLAYER_SLOTS).mapIndexedNotNull { index, slot ->
			val stack = slot.item.takeUnless { it.isEmpty } ?: return@mapIndexedNotNull null
			val lore = stack.get(DataComponents.LORE)?.lines().orEmpty().take(MAX_LORE).map { EspRule.cleanText(it.string, MAX_TEXT) }
			MaddoxTexts.MenuItem(index, EspRule.cleanText(stack.hoverName.string, MAX_TEXT), lore)
		}
		if (items.isNotEmpty() && seenLabels.add("menu $title ${items.size}")) {
			LOGGER.info("Mob Killing: menu {}: {}", title, items.filter { it.name.isNotBlank() }.joinToString(" | ") { "${it.slot} ${it.name}: ${it.lore.filter(String::isNotBlank).joinToString(" / ")}" })
		}
		apply(client, flow.onMenu(title, items, now))
	}

	/** Closes the menu if it is one of Maddox'. */
	private fun close() {
		val client = Minecraft.getInstance()
		if (openMenu(client)?.let(::title) in MaddoxFlow.TITLES) client.player?.closeContainer()
	}

	// ── The T5 boss ───────────────────────────────────────────────────

	/** The keys instead of [keys] while the T5 boss's circle is there: off it, and never onto it. */
	fun steer(player: LocalPlayer, keys: Int): Int {
		if (dangers.markCount == 0) return keys
		val cells = host.cells ?: return keys
		if (dangers.isOnMarks(player.x, player.y, player.z)) {
			for (way in dangers.waysOff(player.x, player.y, player.z, host.tick)) {
				val off = host.footwork.toward(cells, host.body(player), way[0], way[1])
				val push = MobFootwork.direction(off, player.yRot) ?: continue
				if (push[0] * way[0] + push[1] * way[1] >= ALONG) return off
			}
			return keys
		}
		val push = MobFootwork.direction(keys, player.yRot) ?: return keys
		return if (dangers.leadsOnto(player.x, player.y, player.z, push[0], push[1])) MobFootwork.NONE else keys
	}

	/** Out of the reach of the T5 boss's lightning, and there until it has struck; false when none is to come. */
	private fun keepsOffBlast(player: LocalPlayer): Boolean {
		val traveler = host.traveler
		if (!dangers.isBlastPending(host.tick)) {
			if (isFleeing) traveler.hold()
			isFleeing = false
			return false
		}
		host.letGo()
		if (!isFleeing) {
			LOGGER.info("Mob Killing: the T5 boss counts down, {} blocks away", dangers.fromBlast(player.x, player.z).toInt())
			isFleeing = true
			fleeTo = NO_CELL
			traveler.hold()
		}
		doing = "Away from the lightning"
		if (!dangers.isInBlast(player.x, player.z, host.tick) || traveler.isSurveying) return true
		val isUnderWay = traveler.status == Traveler.Status.RUNNING && traveler.phase != Traveler.Phase.HOLDING
		if (!isUnderWay || fleeTo == NO_CELL || fromBlast(fleeTo) < AtonedDangers.BLAST_RADIUS) flee(traveler)
		return true
	}

	private fun fromBlast(cell: Long): Double = dangers.fromBlast(BlockPos.getX(cell) + 0.5, BlockPos.getZ(cell) + 0.5)

	/** To the nearest place out of its reach. */
	private fun flee(traveler: Traveler) {
		var best = NO_CELL
		traveler.survey(FLEE_BLOCKS, FLEE_NODES, look = { search, _ ->
			best = NO_CELL
			var least = Double.MAX_VALUE
			search.forEachSettled { cell, cost ->
				if (cost < least && fromBlast(cell) >= AtonedDangers.SAFE_RADIUS) {
					least = cost
					best = cell
				}
			}
		}) { search ->
			fleeTo = best
			if (isFleeing && search != null && best != NO_CELL) traveler.goTo(TravelGoal.AnyOf(best), "away from the lightning", search)
		}
	}

	fun statusLine(): String {
		val run = run ?: return "off"
		val own = run.ownBoss
		return "quest ${run.quest.describe() ?: "none"}, own boss ${own?.let { "${it.name} #${it.id}" } ?: "-"}${if (run.isMeleeOnly) " (left click only)" else ""}, " +
			"own minibosses ${run.ownMiniCount}, others' ${run.foreignCount}, lost in a row ${run.losses}, circle ${dangers.markCount}, lightning ${dangers.isBlastPending(host.tick)}, " +
			"call ${run.flow.phase.name.lowercase()}${run.flow.detail.ifEmpty { null }?.let { " ($it)" } ?: ""}"
	}

	companion object {
		private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/mobkilling")

		/** Above every priority of the list: the boss, then the minibosses. */
		const val BOSS_PRIORITY = 30
		const val MINIBOSS_PRIORITY = 20

		/** The entries for the boss and the minibosses, each with its weapon. */
		fun rules(config: BridgeConfig): List<MobKillingRule> {
			fun rule(name: String, mode: EspNameMatchMode, priority: Int, slot: Int) = MobKillingRule.named(name, priority).also {
				it.id = ID + name
				it.nameMatchMode = mode
				it.weaponSlot = slot
			}
			return listOf(
				rule(RevenantNames.HORROR, EspNameMatchMode.STARTS_WITH, BOSS_PRIORITY, config.mobKillingBossWeaponSlot),
				rule(RevenantNames.ATONED, EspNameMatchMode.EXACT, BOSS_PRIORITY, config.mobKillingBossWeaponSlot),
			) + RevenantNames.MINIBOSSES.map { rule(it, EspNameMatchMode.EXACT, MINIBOSS_PRIORITY, config.mobKillingMinibossWeaponSlot) }
		}

		/** Whether [rule] is one of [rules]: where such a mob turned up says nothing about where the next one will. */
		fun isOwnRule(rule: MobKillingRule): Boolean = rule.id.startsWith(ID)

		private const val ID = "slayer "
		private const val NO_BOSS = -1
		private const val NO_CELL = Long.MIN_VALUE
		private const val REAL_PLAYER = 4

		/** With another player so near a miniboss may be theirs. */
		private const val OTHERS_BLOCKS = 16.0f
		private const val LABEL_BESIDE = 1.0
		private const val LABEL_ABOVE = 4.5
		private const val SIDEBAR_TICKS = 10L
		private const val STANDING = 0.01
		private const val PLAYER_SLOTS = 36
		private const val MAX_TEXT = 120
		private const val MAX_LORE = 32

		/** A step off the circle goes at least this much (cosine) the way that was chosen. */
		private const val ALONG = 0.7
		private const val FLEE_BLOCKS = 40.0
		private const val FLEE_NODES = 6_000
		private const val MOST_LABELS = 64
		private val NUMBER = Regex("\\d[\\d,.:]*[kKmMbB]?")

		/** Lines worth a look in the log: what of them is known only from others is not certain. */
		private val CALL_LINES = listOf("SLAYER", "MINIBOSS", "slayer", "Slayer", "Maddox", "✆", "phone")

		/** What the T5 boss's circle is made of. */
		private val CIRCLE: Set<Block> = setOf(
			Blocks.QUARTZ_SLAB, Blocks.QUARTZ_STAIRS, Blocks.ACACIA_STAIRS, Blocks.ACACIA_SLAB,
			Blocks.DYED_TERRACOTTA.pick(DyeColor.WHITE), Blocks.DYED_TERRACOTTA.pick(DyeColor.LIGHT_GRAY), Blocks.DYED_TERRACOTTA.pick(DyeColor.RED), Blocks.BEDROCK,
		)
	}
}
