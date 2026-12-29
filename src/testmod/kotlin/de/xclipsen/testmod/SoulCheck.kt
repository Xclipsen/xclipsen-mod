package de.xclipsen.testmod

import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.TabListLines
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.MenuItem
import de.xclipsen.ircbridge.automation.MenuStep
import de.xclipsen.ircbridge.automation.MenuWalk
import de.xclipsen.ircbridge.fairysouls.FairySoulMenu
import de.xclipsen.ircbridge.fairysouls.FairySoulProfile
import de.xclipsen.ircbridge.fairysouls.FairySoulTracker
import de.xclipsen.ircbridge.fairysouls.FairySouls
import de.xclipsen.ircbridge.fairysouls.ShownCount
import de.xclipsen.ircbridge.fairysouls.SoulEvidence
import de.xclipsen.ircbridge.fairysouls.SoulLedger
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

/**
 * The way through [SimFairySouls] without a bot (`XCLIPSEN_SIM_BOT=check`): both ways to the guide by [MenuWalk], the tab list, a right
 * and a left click on missing souls and one on a soul that is found without the mod's knowledge, then the guide again. After each step the
 * mod's own tracker must have read what the server knows; where that is to come from the guide, the tab list does not have it. Client thread.
 */
internal object SoulCheck {
	private class Step(val name: String, val limit: Int, val begin: (Minecraft) -> Unit = {}, val done: (Minecraft) -> Boolean)

	private const val MENU_TICKS = 300
	private const val READ_TICKS = 200
	private const val SOUL_TICKS = 600
	/** Without an answer the click is made again. */
	private const val CLICK_AGAIN = 30
	private const val MAX_CLICKS = 3
	/** The tracker looks four times a second and wants the same twice. */
	private const val GUIDE_TICKS = 20

	private var steps: List<Step> = emptyList()
	private var at = 0
	private var ticks = 0
	private var walk: MenuWalk? = null
	private var walkEnd: String? = null
	private var guideTicks = 0

	/** The soul the server put the player beside: null while it looks for one, "" when none has a floor near it. */
	private var target: String? = null
	private var clicks = 0
	private var clickedAt = 0
	/** Souls found on the server by now. */
	private var found = 0

	fun start() {
		val before = SimFairySouls.before ?: return SoulRun.log("RUN CHECK FAILED: no souls hang here")
		val ids = FairySouls.on(LocationTracker.currentIsland).map { it.id }
		val missing = ids.filter { it !in before.found }
		found = before.found.size
		AutomationInput.activate()
		steps = buildList {
			add(menu("/quests to the guide", "quests"))
			add(count("the guide's count"))
			add(menu("/sbmenu to the guide", "sbmenu"))
			add(Step("the tab list's count", READ_TICKS, begin = { countInTab(it, true) }) { game ->
				FairySoulMenu.tabCount(TabListLines.read(game)) == shown() && "tab=$found/${ids.size}" in FairySoulTracker.statusLine()
			})
			add(Step("the tab list without a count", READ_TICKS, begin = { countInTab(it, false) }) { "tab=none" in FairySoulTracker.statusLine() })
			if (before.unknown.isNotEmpty()) addAll(soul("a soul found without the mod's knowledge", before.unknown.toList(), left = false, SoulEvidence.ALREADY_FOUND))
			if (missing.isNotEmpty()) addAll(soul("a missing soul, right click", missing, left = false, SoulEvidence.CLICK))
			if (missing.size > 1) addAll(soul("a missing soul, left click", missing.reversed(), left = true, SoulEvidence.CLICK))
			add(menu("/quests again", "quests"))
			add(count("the new count"))
		}
	}

	/** At the end of the run, whatever came of it. */
	fun stop() = AutomationInput.deactivate()

	/** True once every step is through, or one failed. */
	fun tick(client: Minecraft): Boolean {
		walk?.tick()
		val step = steps.getOrNull(at) ?: return true
		if (ticks == 0) step.begin(client)
		ticks++
		if (step.done(client)) {
			SoulRun.log("RUN CHECK ok: ${step.name}, $ticks ticks")
			at++
			ticks = 0
			if (at < steps.size) return false
			SoulRun.log("RUN CHECK all ${steps.size} steps ok")
			return true
		}
		if (ticks < step.limit) return false
		SoulRun.log("RUN CHECK FAILED: ${step.name}${walkEnd?.takeIf(String::isNotEmpty)?.let { " ($it)" } ?: ""}; the mod: ${FairySoulTracker.statusLine()}")
		return true
	}

	private fun countInTab(client: Minecraft, shown: Boolean) {
		client.singleplayerServer?.execute { SimFairySouls.countInTab(shown) }
	}

	private fun shown() = ShownCount(found, FairySouls.on(LocationTracker.currentIsland).size)

	private fun progress(): FairySoulProfile? = SoulRun.config()?.fairySoulProgress?.get(SimFairySouls.profile)

	private fun count(name: String) = Step(name, READ_TICKS) {
		val count = progress()?.counts?.get(LocationTracker.currentIsland.name)
		count != null && ShownCount(count.found, count.total) == shown()
	}

	// ── Menus ───────────────────────────────────────────────────────────

	private fun menu(name: String, command: String) = Step(
		name, MENU_TICKS,
		begin = {
			guideTicks = 0
			walkEnd = null
			walk = MenuWalk(
				"the Quest Log", command, { title -> SoulPage.entries.any { it.title == title } }, { title, items, _ -> step(title, items) },
				MenuWalk.Options(totalTicks = MENU_TICKS - 20), previous = walk,
			) { failure -> walkEnd = failure?.let { "${it.cause}: ${it.reason}" }.orEmpty() }
		},
		done = { walkEnd?.isEmpty() == true && it.gui.screen() == null },
	)

	private fun step(title: String, items: List<MenuItem>): MenuStep {
		val next = when (title) {
			SoulPage.SKYBLOCK_MENU.title -> "Quests & Chapters"
			SoulPage.CHAPTERS.title -> "Quest Log"
			SoulPage.QUEST_LOG.title -> "Find all Fairy Souls"
			else -> return if (++guideTicks < GUIDE_TICKS) MenuStep.Wait else MenuStep.Done
		}
		return items.firstOrNull { it.name == next && it.lore.any { line -> line.startsWith("Click to view") } }?.let { MenuStep.Click(it, opens = true) } ?: MenuStep.Wait
	}

	// ── Souls ───────────────────────────────────────────────────────────

	private fun soul(name: String, ids: List<String>, left: Boolean, by: SoulEvidence): List<Step> = listOf(
		Step("a place beside $name", SOUL_TICKS, begin = { goTo(it, ids) }, done = { target?.isNotEmpty() == true && stand(it) != null && it.player?.onGround() == true }),
		Step(name, SOUL_TICKS) { client ->
			val known = target?.let { progress()?.found?.get(it) }?.by == by
			if (known) {
				if (by == SoulEvidence.CLICK) found++
			} else if (clicks < MAX_CLICKS && (clicks == 0 || ticks - clickedAt >= CLICK_AGAIN)) {
				click(client, left)
			}
			known
		},
	)

	private fun goTo(client: Minecraft, ids: List<String>) {
		target = null
		clicks = 0
		val server = client.singleplayerServer ?: return
		val player = client.player?.uuid ?: return
		// Not one that an earlier step found.
		val open = ids.filter { progress()?.found?.containsKey(it) != true }
		server.execute {
			val id = server.playerList.getPlayer(player)?.let { SimFairySouls.goBeside(it, open) }.orEmpty()
			client.execute { target = id }
		}
	}

	private fun stand(client: Minecraft): ArmorStand? {
		val souls = FairySouls.on(LocationTracker.currentIsland)
		return client.level?.entitiesForRendering()?.filterIsInstance<ArmorStand>()?.firstOrNull { SoulLedger.match(it.boundingBox, souls)?.id == target }
	}

	private fun click(client: Minecraft, left: Boolean) {
		val player = client.player ?: return
		val stand = stand(client) ?: return
		val soul = FairySouls.on(LocationTracker.currentIsland).firstOrNull { it.id == target } ?: return
		// As a player does it: only the key, on what is under the crosshair, tells the mod which soul it was.
		val at = Vec3.atCenterOf(soul.at)
		val rotation = EtherwarpRays.rotationTo(player.x, player.eyeY, player.z, at.x, at.y, at.z)
		player.yRot = rotation[0]
		player.xRot = rotation[1]
		// Not with the AOTV, whose right click goes past the soul.
		val slot = (0 until 9).firstOrNull { !AotvItems.transmits(player.inventory.getItem(it)) } ?: return
		val onSoul = { hit: HitResult? -> if ((hit as? EntityHitResult)?.entity === stand) null else "not on the soul" }
		if (!AutomationInput.selectHotbar(player, slot) || onSoul(client.hitResult) != null) return
		if (!if (left) AutomationInput.clickAttack(client, onSoul) else AutomationInput.clickUse(client, onSoul)) return
		clicks++
		clickedAt = ticks
	}
}
