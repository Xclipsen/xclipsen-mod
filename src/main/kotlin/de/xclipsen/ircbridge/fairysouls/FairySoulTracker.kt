package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.DurationText
import de.xclipsen.ircbridge.EspSkins
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.SkyBlockProfile
import de.xclipsen.ircbridge.TabListLines
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.hasRawItem
import de.xclipsen.ircbridge.raw
import net.fabricmc.fabric.api.event.player.AttackEntityCallback
import net.fabricmc.fabric.api.event.player.UseEntityCallback
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import org.slf4j.LoggerFactory
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Writes down which Fairy Souls the SkyBlock profile has found, whoever clicks them and with every module off: the chat's
 * answer to a click, the counts of the open "Fairy Souls Guide" and of the tab list, and once per profile what SkyHanni and
 * Skyblocker know. Only looks on: sends nothing, clicks nothing. Client thread; files on its own one (docs/auto-fairy-souls.md).
 */
internal object FairySoulTracker {
	/** A click on something where a soul hangs; [soul] is null when it cannot be told which. [what] is for the log. */
	private class Click(val soul: FairySoul?, val at: Long, val what: String)

	private class OpenGuide(val containerId: Int, val openedAt: Long) {
		var shown: Map<IslandType, ShownCount> = emptyMap()
		var others: Map<String, ShownCount> = emptyMap()
	}

	/** The guide's sum over every entry for a profile, with what was found since, and its souls without a fixed place. */
	private class Total(val profile: String, var found: Int, val others: Map<String, ShownCount>)

	private val logger = LoggerFactory.getLogger("xclipsen_mod/fairysouls")
	private val executor = ThreadPoolExecutor(
		1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(4),
		{ runnable -> Thread(runnable, "xclipsen-fairy-souls").apply { isDaemon = true } },
		ThreadPoolExecutor.AbortPolicy(),
	)
	private var ticks = 0
	private var click: Click? = null
	private var guide: OpenGuide? = null
	private var tab: ShownCount? = null
	private var total: Total? = null
	private var dirty = false
	private val saver = FairySoulSaver(executor) { account, progress -> XclipsenIrcBridgeClient.instance?.persistFairySouls(account, progress) }

	/** The files looked at since the game started, by account, profile and mod: one that is missing is looked for once. */
	private val tried = HashSet<String>()
	private var lastAnswer = "none"

	/** Told about every answer of the game once it is written down; the soul is null when it cannot be told which one it was. */
	var listener: ((SoulEvidence, FairySoul?) -> Unit)? = null

	fun init() {
		UseEntityCallback.EVENT.register { player, world, hand, entity, _ ->
			if (world.isClientSide && hand == InteractionHand.MAIN_HAND) onClick(player, entity)
			InteractionResult.PASS
		}
		AttackEntityCallback.EVENT.register { player, world, _, entity, _ ->
			if (world.isClientSide) onClick(player, entity)
			InteractionResult.PASS
		}
	}

	private fun onClick(player: Player, entity: Entity) {
		val souls = FairySouls.on(LocationTracker.currentIsland)
		if (souls.isEmpty() || player !== Minecraft.getInstance().player || !SoulLedger.isNear(entity.boundingBox, souls)) return
		val soul = SoulLedger.match(entity.boundingBox, souls)
		val offset = soul?.let { "%.2f %.2f %.2f".format(Locale.ROOT, entity.x - it.at.x, entity.y - it.at.y, entity.z - it.at.z) }
		click = Click(soul, System.currentTimeMillis(), "${BuiltInRegistries.ENTITY_TYPE.getKey(entity.type)} at $offset, texture ${EspSkins.textureOf(entity)}")
	}

	/** A server chat line, also one another mod hides (`GAME_CANCELED`). */
	fun onMessage(line: String) {
		val by = SoulEvidence.ofChat(line) ?: return
		Minecraft.getInstance().execute { onAnswer(by, System.currentTimeMillis()) }
	}

	private fun onAnswer(by: SoulEvidence, now: Long) {
		if (!LocationTracker.isOnHypixelSkyBlock) return
		val click = click?.takeIf { now - it.at <= ANSWER_MS }
		val soul = click?.soul
		lastAnswer = "$by ${soul?.id ?: "which one is not clear"}"
		logger.info("Fairy Soul: {}, {} ms after a click on {}", lastAnswer, click?.let { now - it.at }, click?.what)
		note(by, soul, now)
		listener?.invoke(by, soul)
	}

	private fun note(by: SoulEvidence, soul: FairySoul?, now: Long) {
		if (by == SoulEvidence.CLICK) total?.takeIf { it.profile == SkyBlockProfile.id }?.let { it.found++ }
		val profile = SkyBlockProfile.id?.let(::profile) ?: return
		val island = LocationTracker.currentIsland
		if (soul != null) {
			if (SoulLedger.found(profile, soul, by, now)) dirty = true
			return
		}
		val islands = when (island) {
			in FairySouls.islands -> listOf(island)
			IslandType.NONE, IslandType.UNKNOWN -> FairySouls.islands
			// Fishing, the Garden and the like give souls that no island's count has.
			else -> return
		}
		SoulLedger.stray(profile, islands, now)
		dirty = true
	}

	fun onTick(client: Minecraft) {
		if (++ticks % READ_TICKS != 0 || client.player == null || !LocationTracker.isOnHypixelSkyBlock) return
		val now = System.currentTimeMillis()
		if (ticks % TAB_TICKS == 0) readTab(client, now)
		val id = SkyBlockProfile.id ?: return
		readGuide(client, id, now)
		importOnce(client, id)
		if (dirty) save()
	}

	private fun readGuide(client: Minecraft, id: String, now: Long) {
		val screen = (client.gui.screen() as? AbstractContainerScreen<*>)?.takeIf { FairySoulMenu.isGuide(it.title.string) }
		if (screen == null) {
			guide = null
			return
		}
		val open = guide?.takeIf { it.containerId == screen.menu.containerId } ?: OpenGuide(screen.menu.containerId, now).also { guide = it }
		val items = screen.menu.slots.filter { it.container !is Inventory && it.hasRawItem() }.map { slot ->
			SoulMenuItem(slot.raw.hoverName.string, slot.raw.get(DataComponents.LORE)?.lines().orEmpty().map { it.string })
		}
		val shown = FairySoulMenu.counts(items)
		val others = FairySoulMenu.others(items)
		// The items arrive one by one: only what two looks in a row show counts. It says what was so when the menu opened.
		if (shown == open.shown) {
			for ((island, count) in shown) onCount(id, island, count, open.openedAt)
			if (others == open.others) FairySoulMenu.total(shown, others)?.let { total = Total(id, it, others) }
		}
		open.shown = shown
		open.others = others
	}

	private fun readTab(client: Minecraft, now: Long) {
		val lines = TabListLines.read(client)
		val island = LocationTracker.currentIsland
		// The Rift writes the profile's name backwards.
		if (island != IslandType.THE_RIFT) SkyBlockProfile.onTab(lines, now)
		val shown = FairySoulMenu.tabCount(lines)
		val settled = shown != null && shown == tab
		tab = shown
		val id = SkyBlockProfile.id ?: return
		// The line does not say what it counts: only a total that is this island's own is taken, and only once the tab list has arrived here.
		if (shown == null || !settled || LocationTracker.islandFromArea(LocationTracker.currentArea) != island) return
		val size = FairySouls.on(island).size
		if (size > 0 && (shown.total == size || shown.total == progress()?.get(id)?.counts?.get(island.name)?.total)) onCount(id, island, shown, now)
	}

	private fun onCount(id: String, island: IslandType, count: ShownCount, at: Long) {
		if (SoulLedger.count(profile(id) ?: return, FairySouls.on(island), count.found, count.total, at)) dirty = true
	}

	/** Takes over what other mods wrote down for profile [id]; the files are read in the background. */
	private fun importOnce(client: Minecraft, id: String) {
		val account = XclipsenIrcBridgeClient.instance?.activePlayerProfileId() ?: return
		val name = SkyBlockProfile.name
		for (source in SoulImport.Source.entries) {
			if (source.byName && name == null || progress()?.get(id)?.imported?.contains(source.id) == true) continue
			val key = "$account/$id/${source.id}"
			if (key in tried) continue
			try {
				executor.execute {
					val places = SoulImport.read(source, FabricLoader.getInstance().configDir, account, id, name) ?: return@execute
					client.execute {
						if (XclipsenIrcBridgeClient.instance?.activePlayerProfileId() != account) return@execute
						val profile = profile(id) ?: return@execute
						val news = SoulImport.take(profile, places, FairySouls::on, System.currentTimeMillis())
						profile.imported += source.id
						dirty = true
						logger.info("Took over {} found Fairy Souls from {}", news, source.id)
					}
				}
				tried += key
			} catch (_: RejectedExecutionException) {
				// Busy: the next look tries again.
			}
		}
	}

	/** Read anew each time: a save or an account switch replaces the live config. */
	private fun progress(): MutableMap<String, FairySoulProfile>? = XclipsenIrcBridgeClient.instance?.config()?.fairySoulProgress

	/** What is known of [island]'s souls on the profile that is played. */
	fun souls(island: IslandType): IslandSouls = SoulLedger.status(SkyBlockProfile.id?.let { progress()?.get(it) } ?: FairySoulProfile(), FairySouls.on(island))

	/** When the game last said how many souls of [island] are found (epoch ms); null: never, or it has to be asked again. */
	fun countedAt(island: IslandType): Long? {
		val profile = SkyBlockProfile.id?.let { progress()?.get(it) } ?: return null
		return if (island.name in profile.strays) null else profile.counts[island.name]?.at
	}

	/** All souls found by the last open guide and the clicks since, also those without a fixed place; null before one was open. */
	val foundInAll: Int? get() = total?.takeIf { it.profile == SkyBlockProfile.id }?.found

	/** The guide's counts of the souls without a fixed place ([FairySoulMenu.others]); empty before one was open. */
	val others: Map<String, ShownCount> get() = total?.takeIf { it.profile == SkyBlockProfile.id }?.others.orEmpty()

	private fun profile(id: String): FairySoulProfile? = progress()?.getOrPut(id) { FairySoulProfile() }

	private fun save() {
		val bridge = XclipsenIrcBridgeClient.instance ?: return
		val account = bridge.activePlayerProfileId() ?: return
		saver.save(account, bridge.config().fairySoulProgress)
		dirty = false
	}

	/** Everything found is on the disk when this returns, for a reload and for the end of the game; false when that failed. */
	fun flush(): Boolean {
		if (dirty) save()
		return saver.flush()
	}

	fun onWorldChange() {
		if (dirty) save() else saver.retry()
		click = null
		guide = null
		tab = null
	}

	fun shutdown() {
		// Not left to the executor's daemon thread, which ends with the game.
		flush()
		executor.shutdown()
	}

	fun statusLine(): String {
		val id = SkyBlockProfile.id
		val profile = id?.let { progress()?.get(it) } ?: FairySoulProfile()
		val now = System.currentTimeMillis()
		val general = "profile=${id ?: "unknown"}, name=${SkyBlockProfile.name ?: "unknown"}, found=${profile.found.size}/${FairySouls.all.size}, " +
			"toRead=${FairySouls.islands.count { SoulLedger.status(profile, FairySouls.on(it)).left == null }} islands, imported=${profile.imported.joinToString("+").ifEmpty { "none" }}, " +
			"inAll=${foundInAll ?: "unknown"}, tab=${tab?.let { "${it.found}/${it.total}" } ?: "none"}, lastAnswer=$lastAnswer"
		return general + FairySouls.islands.joinToString("") { ", $it=${islandStatus(profile, FairySouls.on(it), now)}" }
	}

	/** One island for the status: the game's count and its age, then what the list makes of it. */
	internal fun islandStatus(profile: FairySoulProfile, souls: List<FairySoul>, now: Long): String {
		val count = profile.counts[souls.first().island.name]
		val status = SoulLedger.status(profile, souls)
		val menu = count?.let { "menu ${it.found}/${it.total} ${DurationText.format(now - it.at)} ago${if (status.left == null) " (read again)" else ""}" } ?: "menu not read"
		return "$menu; known ${status.found.size}, missing ${status.missing.size}, unsure ${status.unsure.size}${if (status.outdated) "; the list has ${souls.size}" else ""}"
	}

	/** Four looks a second; the tab list, which is sorted anew each time, every three seconds. */
	private const val READ_TICKS = 5
	private const val TAB_TICKS = 60

	/** How long after a click its answer may come. */
	private const val ANSWER_MS = 3_000L
}
