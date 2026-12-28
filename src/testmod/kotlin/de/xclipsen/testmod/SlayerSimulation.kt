package de.xclipsen.testmod

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.StringArgumentType
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.numbers.BlankFormat
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.SimpleContainer
import net.minecraft.world.SimpleMenuProvider
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.item.DyeColor
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemLore
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import net.minecraft.world.scores.DisplaySlot
import net.minecraft.world.scores.Objective
import net.minecraft.world.scores.ScoreHolder
import net.minecraft.world.scores.criteria.ObjectiveCriteria
import java.util.Locale
import java.util.UUID
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.random.Random

/**
 * Revenant Horror quests for the mobs of the Hub ([MobSimulation]), with `XCLIPSEN_SIM_SLAYER=4` or `5` for their tier (docs/testing.md):
 * `/call maddox`, his link and menus, the quest on the sidebar, a boss after [KILLS] kills and minibosses before it. The boss of tier 5
 * takes nothing from a Wither Impact, puts its circle of TNT under the player, and calls down lightning. Both are only counted.
 * Texts as Hypixel's where they are known, the rest as in the guides. Server thread.
 */
object SlayerSimulation {
	/** The tier of the quests, 0 for none. */
	val TIER: Int = System.getenv("XCLIPSEN_SIM_SLAYER")?.toIntOrNull()?.takeIf { it in 4..5 } ?: 0

	private enum class Phase { GRINDING, BOSS, SLAIN }

	private class Quest {
		var phase = Phase.GRINDING
		var kills = 0
		var boss: SimMob? = null
		var bossSince = 0
		var nextTnt = 0
		var nextBoom = 0
		var boomEnds = 0
	}

	private class Circle(val old: Map<BlockPos, BlockState>, val center: BlockPos, val ends: Int)

	private class Later(val tick: Int, val action: (ServerPlayer) -> Unit)

	private var quest: Quest? = null
	private var circle: Circle? = null
	private val later = ArrayList<Later>()
	private val links = HashSet<String>()
	private var random = Random(0)
	private var purse = START_PURSE
	private var objective: Objective? = null
	private var shown: List<String> = emptyList()
	private var isOn = false

	/** Per kind of event, for the line at the end. */
	private val counts = LinkedHashMap<String, Int>()

	private fun count(what: String) = counts.merge(what, 1, Int::plus)

	private fun log(text: String) = TestWorld.LOGGER.info("[SlayerSim] {}", text)

	// ── Start and end ───────────────────────────────────────────────────

	fun start(player: ServerPlayer, seed: Long) {
		if (TIER == 0) return
		isOn = true
		random = Random(seed)
		purse = START_PURSE
		counts.clear()
		val scoreboard = player.level().server.scoreboard
		objective = scoreboard.addObjective(
			BOARD, ObjectiveCriteria.DUMMY, Component.literal("§e§lSKYBLOCK"), ObjectiveCriteria.RenderType.INTEGER, false, BlankFormat.INSTANCE,
		).also { scoreboard.setDisplayObjective(DisplaySlot.SIDEBAR, it) }
		log("RUN tier=$TIER")
	}

	fun stop(server: MinecraftServer) {
		if (!isOn) return
		isOn = false
		restoreCircle(server)
		objective?.let(server.scoreboard::removeObjective)
		objective = null
		for (index in shown.indices) server.scoreboard.getPlayerTeam(BOARD + index)?.let(server.scoreboard::removePlayerTeam)
		shown = emptyList()
		quest = null
		later.clear()
		links.clear()
		log("END ${counts.entries.joinToString { "${it.key}=${it.value}" }} spent=${START_PURSE - purse}")
	}

	// ── Each tick ───────────────────────────────────────────────────────

	fun tick(player: ServerPlayer, now: Int) {
		if (!isOn) return
		val server = player.level().server
		later.filter { it.tick <= now }.forEach {
			later.remove(it)
			it.action(player)
		}
		if (now % BOARD_TICKS == 0) showBoard(server)
		circle?.takeIf { now >= it.ends }?.let { explode(player, it) }
		val quest = quest ?: return
		val boss = quest.boss ?: return
		if (now - quest.bossSince > BOSS_TICKS) return fail(player, "the time ran out")
		if (TIER == 5) tickAtoned(player, quest, boss, now)
	}

	private fun later(player: ServerPlayer, ticks: Int, action: (ServerPlayer) -> Unit) {
		later += Later(player.level().server.tickCount + ticks, action)
	}

	private fun tickAtoned(player: ServerPlayer, quest: Quest, boss: SimMob, now: Int) {
		if (circle == null && now >= quest.nextTnt) {
			quest.nextTnt = now + TNT_EVERY
			placeCircle(player, now)
		}
		if (quest.boomEnds == 0) {
			if (now < quest.nextBoom) return
			quest.boomEnds = now + BOOM_TICKS
			boss.isHeld = true
			count("booms")
			log("BOOM begins, the player ${blocks(boss, player)} blocks away")
		} else if (now >= quest.boomEnds) {
			quest.boomEnds = 0
			quest.nextBoom = now + BOOM_EVERY
			boss.isHeld = false
			val isHit = hypot(boss.x - player.x, boss.z - player.z) <= BOOM_RADIUS
			count(if (isHit) "boomHits" else "boomsMissed")
			log("BOOM ${if (isHit) "HIT" else "missed"}, the player ${blocks(boss, player)} blocks away")
		}
	}

	private fun blocks(boss: SimMob, player: ServerPlayer): String = "%.1f".format(Locale.ROOT, hypot(boss.x - player.x, boss.z - player.z))

	private fun placeCircle(player: ServerPlayer, now: Int) {
		val level = player.level()
		val center = player.blockPosition().below()
		val old = LinkedHashMap<BlockPos, BlockState>()
		for (dx in -TNT_RADIUS..TNT_RADIUS) for (dz in -TNT_RADIUS..TNT_RADIUS) {
			val away = hypot(dx.toDouble(), dz.toDouble())
			val at = center.offset(dx, 0, dz)
			val state = level.getBlockState(at)
			if (away > TNT_RADIUS + 0.3 || !state.isCollisionShapeFullBlock(level, at) || !level.getBlockState(at.above()).getCollisionShape(level, at.above()).isEmpty) continue
			old[at] = state
			val color = if (away == 0.0) DyeColor.RED else if (away > TNT_RADIUS - 1) DyeColor.LIGHT_GRAY else DyeColor.WHITE
			level.setBlock(at, Blocks.DYED_TERRACOTTA.pick(color).defaultBlockState(), 3)
		}
		if (old.isEmpty()) return
		circle = Circle(old, center, now + TNT_TICKS)
		count("tnt")
	}

	private fun explode(player: ServerPlayer, circle: Circle) {
		val columns = circle.old.keys.mapTo(HashSet()) { it.x to it.z }
		val isHit = player.y - circle.center.y in 0.5..3.5 &&
			CORNERS.any { dx -> CORNERS.any { dz -> (floor(player.x + dx).toInt() to floor(player.z + dz).toInt()) in columns } }
		count(if (isHit) "tntHits" else "tntMissed")
		log("TNT ${if (isHit) "HIT" else "missed"} at ${circle.center.toShortString()}, the player at ${player.blockPosition().toShortString()}")
		restoreCircle(player.level().server)
	}

	private fun restoreCircle(server: MinecraftServer) {
		val level = server.overworld()
		circle?.old?.forEach { (at, state) -> level.setBlock(at, state, 3) }
		circle = null
	}

	// ── The quest ───────────────────────────────────────────────────────

	/** [mob] died of a hit with [weapon], or of a Wither Impact ([isAbility]). */
	fun onKill(player: ServerPlayer, mob: SimMob, weapon: String, isAbility: Boolean) {
		if (!isOn) return
		val quest = quest
		when {
			mob.kind.isSlayerBoss -> {
				count("bossKills")
				log("BOSS KILL ${mob.kind.label} after ${(player.level().server.tickCount - mob.spawnedAt) / 20} s by ${if (isAbility) "ability" else weapon}")
				restoreCircle(player.level().server)
				quest?.boss = null
				quest?.phase = Phase.SLAIN
				MobSimulation.dismiss()
				say(player, "  §6§lNICE! SLAYER BOSS SLAIN!", "   §5§l» §7Talk to Maddox to claim your Zombie Slayer XP!")
			}
			mob.kind.isSlayer -> {
				count("miniKills")
				count(if (isAbility) "miniKillsByAbility" else "miniKillsBy$weapon")
				if (quest?.phase == Phase.GRINDING) quest.kills += MINI_WORTH
			}
			quest?.phase == Phase.GRINDING -> {
				quest.kills++
				if (random.nextDouble() < MINI_CHANCE) spawnMini(player)
			}
		}
		if (quest?.phase == Phase.GRINDING && quest.kills >= KILLS) spawnBoss(player, quest)
	}

	private fun spawnMini(player: ServerPlayer) {
		val kind = MobKind.entries.filter { it.isSlayer && !it.isSlayerBoss && (it.level >= ATONED_LEVEL) == (TIER == 5) }.random(random)
		MobSimulation.summon(kind, player.position()) ?: return
		count("minis")
		say(player, "§c§lMINIBOSS! §7A §c${kind.label} §7spawned!")
	}

	private fun spawnBoss(player: ServerPlayer, quest: Quest) {
		val now = player.level().server.tickCount
		quest.bossSince = now
		val kind = if (TIER == 5) MobKind.ATONED_HORROR else MobKind.REVENANT_HORROR
		quest.boss = MobSimulation.summon(
			kind, player.position(),
			{ (((quest.bossSince + BOSS_TICKS - player.level().server.tickCount) / 20).coerceAtLeast(0)).let { "§c%02d:%02d".format(Locale.ROOT, it / 60, it % 60) } },
			{ "§b${player.plainTextName}'s §e§lSLAYER BOSS" },
			{ if (quest.boomEnds > 0) "§c§lBoom!" else null },
		) ?: return
		quest.phase = Phase.BOSS
		quest.nextTnt = now + TNT_EVERY
		quest.nextBoom = now + BOOM_EVERY
		count("bosses")
		log("BOSS ${kind.label}")
		say(player, "§4§lSLAYER BOSS! §7The §c${kind.label} §7spawned!")
	}

	private fun fail(player: ServerPlayer, why: String) {
		log("QUEST FAILED: $why")
		count("failed")
		quest = null
		restoreCircle(player.level().server)
		MobSimulation.dismiss()
		say(player, "  §c§lSLAYER QUEST FAILED!")
	}

	/** The player died: so did the quest. */
	fun onDeath(player: ServerPlayer) {
		if (isOn && quest != null) fail(player, "the player died")
	}

	private fun begin(player: ServerPlayer) {
		quest = Quest()
		count("quests")
		log("QUEST tier $TIER")
		say(player, "  §5§lSLAYER QUEST STARTED!", "   §5§l» §7Slay §c${XP_TEXT} Combat XP §7worth of Zombies§7.")
	}

	private fun say(player: ServerPlayer, vararg lines: String) = lines.forEach { player.sendSystemMessage(Component.literal(it)) }

	// ── Maddox ──────────────────────────────────────────────────────────

	fun register(dispatcher: CommandDispatcher<CommandSourceStack>) {
		dispatcher.register(
			Commands.literal("call").then(
				Commands.argument("contact", StringArgumentType.greedyString()).executes { context ->
					context.source.player?.takeIf { isOn }?.let { call(it, StringArgumentType.getString(context, "contact")) }
					1
				},
			),
		)
		dispatcher.register(
			Commands.literal("cb").then(
				Commands.argument("id", StringArgumentType.word()).executes { context ->
					context.source.player?.takeIf { isOn }?.let { openLink(it, StringArgumentType.getString(context, "id")) }
					1
				},
			),
		)
	}

	private fun call(player: ServerPlayer, contact: String) {
		count("calls")
		log("CALL $contact with ${quest?.phase ?: "no quest"}")
		if (!contact.equals("maddox", ignoreCase = true)) return
		later(player, 10) { say(it, "§e✆ RING... ") }
		later(player, 25) { say(it, "§e✆ RING... RING... ") }
		later(player, 40) {
			val id = UUID.randomUUID().toString()
			links += id
			val link = Component.literal("§2§l[OPEN MENU]").withStyle { style -> style.withClickEvent(ClickEvent.RunCommand("/cb $id")) }
			it.sendSystemMessage(Component.literal("§e✆ Hey what do you need? ").append(link))
		}
	}

	private fun openLink(player: ServerPlayer, id: String) {
		if (!links.remove(id)) return unexpected("link $id")
		if (quest?.phase == Phase.SLAIN) {
			quest = null
			count("claims")
			say(player, "  §a§lSLAYER QUEST COMPLETE!")
		}
		later(player, MENU_TICKS, ::openSlayer)
	}

	private fun openSlayer(player: ServerPlayer) = open(
		player, "Slayer", 4,
		mapOf(
			10 to item(Items.ROTTEN_FLESH, "§c☠ §cRevenant Horror", "§7Abhorrent Zombie stuck between", "§7life and death for all eternity.", "", "§eClick to view boss!"),
			11 to item(Items.COBWEB, "§c☠ §cTarantula Broodfather", "§7Monstrous Spider", "", "§eClick to view boss!"),
			28 to item(Items.HOPPER, "§aAuto-Slayer", "§7Upon defeating a boss, automatically", "§7starts another quest.", "", "§eClick to toggle!"),
			31 to item(Items.BARRIER, "§cClose"),
		),
		10, ::openTiers,
	)

	private fun openTiers(player: ServerPlayer) = open(
		player, "Revenant Horror", 6,
		(1..5).associate { tier ->
			10 + tier to item(Items.ZOMBIE_HEAD, "§aRevenant Horror ${NUMERALS[tier - 1]}", "", "§7Cost to start: §6${"%,d".format(Locale.ROOT, COSTS[tier - 1])} coins", "", "§eClick to slay!")
		} + (49 to item(Items.BARRIER, "§cClose")),
		10 + TIER, ::openConfirm,
	)

	private fun openConfirm(player: ServerPlayer) = open(
		player, "Confirm", 3,
		mapOf(
			11 to item(Items.EMERALD_BLOCK, "§aConfirm", "§7Kill Zombies to spawn the boss!", "", "§eClick to start quest!"),
			15 to item(Items.REDSTONE_BLOCK, "§cCancel"),
		),
		11,
	) { clicker ->
		clicker.closeContainer()
		if (quest != null) unexpected("quest while one runs") else {
			purse -= COSTS[TIER - 1]
			begin(clicker)
		}
	}

	private fun unexpected(what: String) {
		count("unexpected")
		TestWorld.LOGGER.warn("[SlayerSim] UNEXPECTED {}", what)
	}

	private fun item(item: Item, name: String, vararg lore: String): ItemStack = ItemStack(item).apply {
		set(DataComponents.CUSTOM_NAME, Component.literal(name))
		if (lore.isNotEmpty()) set(DataComponents.LORE, ItemLore(lore.map { Component.literal(it) }))
	}

	/** A menu of buttons, of which only the one at [right] is to be clicked: that leads to [next]. */
	private fun open(player: ServerPlayer, title: String, rows: Int, items: Map<Int, ItemStack>, right: Int, next: (ServerPlayer) -> Unit) {
		val container = SimpleContainer(rows * 9)
		for (slot in 0 until rows * 9) container.setItem(slot, items[slot] ?: item(Items.STAINED_GLASS_PANE.pick(DyeColor.BLACK), " "))
		val type = if (rows == 3) MenuType.GENERIC_9x3 else if (rows == 4) MenuType.GENERIC_9x4 else MenuType.GENERIC_9x6
		player.openMenu(SimpleMenuProvider({ id, inventory, _ ->
			Buttons(type, id, inventory, container, rows) { clicker, slot ->
				if (slot == right) later(clicker, MENU_TICKS, next) else unexpected("click on slot $slot of $title")
			}
		}, Component.literal(title)))
	}

	private class Buttons(type: MenuType<ChestMenu>, id: Int, inventory: Inventory, container: SimpleContainer, private val rows: Int, private val onClick: (ServerPlayer, Int) -> Unit) :
		ChestMenu(type, id, inventory, container, rows) {
		override fun clicked(slotId: Int, button: Int, input: ContainerInput, player: Player) {
			if (player is ServerPlayer && slotId in 0 until rows * 9 && input == ContainerInput.PICKUP) onClick(player, slotId)
			// The client has predicted that the item moves.
			sendAllDataToRemote()
		}

		override fun quickMoveStack(player: Player, index: Int): ItemStack = ItemStack.EMPTY

		override fun stillValid(player: Player): Boolean = true
	}

	// ── The sidebar ─────────────────────────────────────────────────────

	private fun showBoard(server: MinecraftServer) {
		val board = objective ?: return
		val progress = when (quest?.phase) {
			null -> null
			Phase.GRINDING -> " §7(§e${quest!!.kills * XP / KILLS}§7/§c$XP_TEXT§7) Combat XP"
			Phase.BOSS -> " §eSlay the boss!"
			Phase.SLAIN -> " §aBoss slain!"
		}
		val lines = listOf("Purse: §6${"%,d".format(Locale.ROOT, purse)}", "") +
			(progress?.let { listOf("Slayer Quest", "§4Revenant Horror ${NUMERALS[TIER - 1]}", it, "") } ?: emptyList()) + "§ewww.hypixel.net"
		if (lines == shown) return
		val scoreboard = server.scoreboard
		for ((index, text) in lines.withIndex()) {
			val team = scoreboard.getPlayerTeam(BOARD + index) ?: scoreboard.addPlayerTeam(BOARD + index).also { scoreboard.addPlayerToTeam(holder(index), it) }
			team.setPlayerPrefix(Component.literal(text))
			scoreboard.getOrCreatePlayerScore(ScoreHolder.forNameOnly(holder(index)), board).set(lines.size - index)
		}
		for (index in lines.size until shown.size) scoreboard.resetSinglePlayerScore(ScoreHolder.forNameOnly(holder(index)), board)
		shown = lines
	}

	/** Unseen and different for each line, like Hypixel's. */
	private fun holder(index: Int): String = "§${"0123456789abcdef"[index]}§r"

	private const val BOARD = "xclipsen_slayer"
	private const val BOARD_TICKS = 10
	private const val START_PURSE = 5_000_000L
	private val NUMERALS = listOf("I", "II", "III", "IV", "V")
	private val COSTS = longArrayOf(2_000, 7_500, 20_000, 50_000, 100_000)
	private const val XP = 4_800
	private const val XP_TEXT = "4.8k"

	/** Kills until the boss comes, what a miniboss counts for, and how often a kill brings one. */
	private const val KILLS = 25
	private const val MINI_WORTH = 3
	private const val MINI_CHANCE = 0.2
	private const val ATONED_LEVEL = 600
	private const val MENU_TICKS = 4
	private const val BOSS_TICKS = 3_600

	/** Every 6 s, and it goes off after 1.5; the lightning after 5 s every 20. */
	private const val TNT_EVERY = 120
	private const val TNT_TICKS = 30
	private const val TNT_RADIUS = 3
	private const val BOOM_EVERY = 400
	private const val BOOM_TICKS = 100
	private const val BOOM_RADIUS = 7.0
	private val CORNERS = doubleArrayOf(-0.3, 0.3)
}
