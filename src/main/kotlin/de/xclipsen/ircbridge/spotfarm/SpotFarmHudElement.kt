package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.Tuple
import de.xclipsen.ircbridge.XclipsenHudElement
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent

/**
 * The Spot Farming HUD: plain shadowed text in aligned columns (label, value, per hour), styled like the macro profit
 * HUD: the state, the spot, the current target, bot time, kills in total and per mob. The rows are rebuilt when the
 * state, target or kills change (at most every [MIN_REBUILD_MS]) and otherwise every [REFRESH_MS] for the clock; a
 * frame only draws the cached rows, without allocations. [lootRows] is where the loot layer's rows (coins, drops,
 * prices) go.
 */
object SpotFarmHudElement : XclipsenHudElement(
	id = "spot_farm_stats",
	displayName = "Spot Farming",
) {
	/** One HUD row: label, value and an optional per-hour column. */
	class Row(val label: Component, val value: Component, val extra: Component? = null)

	private class Layout(val title: Component, val rows: List<Row>, val valueX: Int, val extraX: Int, val size: Tuple<Float, Float>)

	private var cached: Layout? = null
	private var cachedExample = false
	private var cachedAtMs = 0L
	// What the cached layout shows; a change rebuilds it before REFRESH_MS is over.
	private var cachedRunning = false
	private var cachedState = SpotFarmBot.State.STOPPED
	private var cachedTarget = ""
	private var cachedKills = 0

	override fun isEnabled(config: BridgeConfig): Boolean = config.spotFarmEnabled && config.spotFarmHudEnabled

	/** Shown while the bot runs and after a run until the session stats are reset (bot time > 0). */
	override fun shouldDraw(config: BridgeConfig): Boolean = isEnabled(config) && (SpotFarmBot.isRunning || SpotFarmStats.hasData())

	override fun defaultX(context: GuiGraphicsExtractor): Float = 4f

	override fun defaultY(context: GuiGraphicsExtractor): Float = 120f

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val font = Minecraft.getInstance().font
		val layout = layout(example, System.currentTimeMillis())
		val lineHeight = font.lineHeight + 1
		context.text(font, layout.title, 0, 0, TEXT_COLOR, true)
		var y = lineHeight + 2
		val rows = layout.rows
		for (i in rows.indices) {
			val row = rows[i]
			context.text(font, row.label, 0, y, TEXT_COLOR, true)
			context.text(font, row.value, layout.valueX, y, TEXT_COLOR, true)
			val extra = row.extra
			if (extra != null) context.text(font, extra, layout.extraX, y, TEXT_COLOR, true)
			y += lineHeight
		}
		return layout.size
	}

	/** The cached layout, rebuilt when what it shows changed or [REFRESH_MS] passed. */
	private fun layout(example: Boolean, now: Long): Layout {
		val running = SpotFarmBot.isRunning
		val state = SpotFarmBot.state
		val target = SpotFarmBot.targetLabel()
		val kills = SpotFarmStats.kills()
		val current = cached
		if (current != null && cachedExample == example) {
			val age = now - cachedAtMs
			val changed = !example && (running != cachedRunning || state != cachedState || target !== cachedTarget || kills != cachedKills)
			if (age < REFRESH_MS && !(changed && age >= MIN_REBUILD_MS)) return current
		}
		return buildLayout(example).also {
			cached = it
			cachedExample = example
			cachedAtMs = now
			cachedRunning = running
			cachedState = state
			cachedTarget = target
			cachedKills = kills
		}
	}

	/**
	 * LOOT ROWS HOOK: the coordinator returns the loot layer's rows here (coins, drops and their prices, per hour).
	 * Empty until then; the farm rows above never count coins or drops themselves.
	 */
	@Suppress("UNUSED_PARAMETER")
	fun lootRows(example: Boolean): List<Row> = emptyList()

	/** The farm rows for [data] (pure apart from text components). */
	internal fun farmRows(data: Data): List<Row> = buildList {
		add(Row(text("Spot", ChatFormatting.GRAY), text(data.spot.ifEmpty { "-" }, ChatFormatting.WHITE)))
		if (data.target.isNotEmpty()) add(Row(text("Target", ChatFormatting.GRAY), text(data.target, ChatFormatting.RED)))
		add(Row(text("Time", ChatFormatting.GRAY), text(SpotFarmSession.duration(data.botTimeMs), ChatFormatting.WHITE)))
		add(Row(text("Kills", ChatFormatting.GRAY), text(data.kills.toString(), ChatFormatting.GREEN), text(SpotFarmSession.rate(data.killsPerHour), ChatFormatting.GREEN)))
		for ((label, kills) in data.killsByLabel.take(MAX_MOB_ROWS)) {
			add(Row(text("  $label", ChatFormatting.DARK_GRAY), text(kills.toString(), ChatFormatting.GREEN)))
		}
	}

	/** What the HUD shows; [EXAMPLE] is the HUD editor's sample. */
	internal class Data(
		val running: Boolean,
		val state: String,
		val spot: String,
		val target: String,
		val botTimeMs: Long,
		val kills: Int,
		val killsPerHour: Double?,
		val killsByLabel: List<Pair<String, Int>>,
	)

	private fun buildLayout(example: Boolean): Layout {
		val data = if (example) EXAMPLE else current()
		val title = Component.empty()
			.append(text("Spot Farming", ChatFormatting.AQUA).withStyle(ChatFormatting.BOLD))
			.append(text("  ", ChatFormatting.WHITE))
			.append(if (data.running) text("● ${data.state}", ChatFormatting.GREEN) else text("■ Stopped", ChatFormatting.RED))
		val rows = farmRows(data) + lootRows(example)
		val font = Minecraft.getInstance().font
		val labelWidth = rows.maxOfOrNull { font.width(it.label) } ?: 0
		val valueX = labelWidth + COLUMN_GAP
		val valueWidth = rows.maxOfOrNull { font.width(it.value) } ?: 0
		val extraX = valueX + valueWidth + COLUMN_GAP
		val extraWidth = rows.maxOfOrNull { it.extra?.let(font::width) ?: 0 } ?: 0
		val width = maxOf(font.width(title), if (extraWidth > 0) extraX + extraWidth else valueX + valueWidth)
		val lineHeight = font.lineHeight + 1
		val height = lineHeight + 2 + rows.size * lineHeight - 1
		return Layout(title, rows, valueX, extraX, width.toFloat() to height.toFloat())
	}

	private fun current(): Data {
		val snapshot = SpotFarmStats.snapshot()
		return Data(
			running = SpotFarmBot.isRunning,
			state = stateText(SpotFarmBot.state),
			spot = snapshot.spotName,
			target = SpotFarmBot.targetLabel(),
			botTimeMs = snapshot.botTimeMs,
			kills = snapshot.kills,
			killsPerHour = snapshot.killsPerHour,
			killsByLabel = snapshot.killsByLabel,
		)
	}

	internal fun stateText(state: SpotFarmBot.State): String = when (state) {
		SpotFarmBot.State.STOPPED -> "Stopped"
		SpotFarmBot.State.START -> "Starting"
		SpotFarmBot.State.WARP -> "Warping"
		SpotFarmBot.State.HOP -> "Changing lobby"
		SpotFarmBot.State.TRAVEL_TO_SPOT -> "Going to spot"
		SpotFarmBot.State.SEARCH -> "Searching"
		SpotFarmBot.State.APPROACH -> "Approaching"
		SpotFarmBot.State.ATTACK -> "Attacking"
		SpotFarmBot.State.PAUSE -> "On a break"
	}

	private fun text(value: String, color: ChatFormatting): MutableComponent = Component.literal(value).withStyle(color)

	/** The clock and rates refresh once a second. */
	private const val REFRESH_MS = 1_000L
	/** Changes (state, target, kills) show at once, but rebuild the rows at most this often. */
	private const val MIN_REBUILD_MS = 100L
	private const val COLUMN_GAP = 6
	private const val MAX_MOB_ROWS = 6
	private const val TEXT_COLOR = 0xFFFFFFFF.toInt()

	private val EXAMPLE = Data(
		running = true,
		state = "Attacking",
		spot = "Hub Crypt",
		target = "Golden Ghoul",
		botTimeMs = 18 * 60_000L + 42_000L,
		kills = 124,
		killsPerHour = 397.0,
		killsByLabel = listOf("Crypt Ghoul" to 112, "Golden Ghoul" to 12),
	)
}
