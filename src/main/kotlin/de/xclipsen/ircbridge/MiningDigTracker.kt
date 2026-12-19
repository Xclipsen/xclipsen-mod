package de.xclipsen.ircbridge

import net.minecraft.core.BlockPos
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/** What the client knew when it started digging a block ([MiningDigTracker.start]); positions are packed [BlockPos] longs. */
internal class DigStart(
	val pos: Long,
	val face: String,
	/** Registry id without `minecraft:`. */
	val block: String,
	val stateId: Int,
	val family: String,
	val strength: Int?,
	val speed: Double?,
	val predictedTicks: Int?,
	/** The client's own destroy progress per tick (vanilla `getDestroyProgress`, after Mining Fatigue and tool rules). */
	val clientPerTick: Float,
	val ping: Int,
	/** Prediction sequence of the START_DESTROY_BLOCK packet. */
	val seq: Int,
	/** The client broke the block in the call that started the dig (progress per tick of at least 1). */
	val instabreak: Boolean,
	val instabreakOk: Boolean,
)

/**
 * Pure bookkeeping of the mining diagnostic ([MiningDiagnostics]): one dig per START_DESTROY_BLOCK the client sends,
 * matched with the client's own break, the server's destruction stages, block updates and block-changed acks for that
 * position, and summarised once nothing happened to it for [SETTLE_TICKS]. Every event writes one line through [emit];
 * every finished dig writes one `SUM` line and goes into [summary]. Ticks are client ticks, `ms` wall-clock
 * milliseconds; both are passed in so the class can be tested without a client.
 *
 * Bounded: at most [MAX_DIGS] digs (finished ones are kept [TRACK_TICKS] for late packets), [MAX_CHANGES] recent server
 * changes for the spread count and [MAX_ABORTED] aborted positions for resume evidence. Client thread only.
 */
internal class MiningDigTracker(private val emit: (String) -> Unit) {
	internal class Dig(val id: Int, val start: DigStart, val startTick: Long, val startMs: Long) {
		/** The client no longer digs it: break, stop, switch, or the server's break was noticed at finish. */
		var ended = false
		var abortTick = -1L
		var abortProgress = Float.NaN
		var switched = false
		/** Client progress reached 1 (STOP_DESTROY_BLOCK sent, or an instabreak). */
		var fullTick = -1L
		var clientBreakTick = -1L
		var clientBreakOk: Boolean? = null
		/** Prediction sequence of the packet that carried the client's break (START for an instabreak, STOP otherwise). */
		var breakSeq = 0
		var firstStage = -1
		var firstStageTick = -1L
		var lastStage = -1
		var lastStageTick = -1L
		var lastStageSeen = Int.MIN_VALUE
		var serverBreakTick = -1L
		var serverBreakMs = -1L
		var serverBlock: String? = null
		var clientProgressAtServerBreak = Float.NaN
		var ackTick = -1L
		var ackMs = -1L
		var mispredict = false
		var resumed: String? = null
		var sincePrevBreak = -1L
		var brokenTick = -1L
		var lastEventTick = startTick
		var finishedTick = -1L
	}

	private class Aborted(val tick: Long, val progress: Float, val stage: Int)

	private class ServerChange(val pos: Long, val tick: Long, val oldFamily: String?)

	private val digs = ArrayDeque<Dig>()
	private var active: Dig? = null
	private var nextId = 1
	private var lastBreakTick = -1L
	private val aborted = LinkedHashMap<Long, Aborted>()
	private val changes = ArrayDeque<ServerChange>()

	val summary = MiningDiagSummary()

	/** Digs started since the client started (not reset by world changes). */
	var digCount = 0
		private set

	val hasTracked: Boolean
		get() = digs.isNotEmpty()

	val pendingDigs: Int
		get() = digs.count { it.finishedTick < 0 }

	/** A tracked dig within [radius] blocks (Chebyshev) of [pos]; cheap pre-check before a packet entry is formatted. */
	fun isNear(pos: Long, radius: Int): Boolean = digs.any { chebyshev(it.start.pos, pos) <= radius }

	fun isTracked(pos: Long): Boolean = digs.any { it.start.pos == pos }

	/** The client is still digging [pos] (its break, if any, belongs to this dig). */
	fun isDigging(pos: Long): Boolean = active?.let { !it.ended && it.start.pos == pos } == true

	fun start(start: DigStart, tick: Long, ms: Long) {
		active?.let { previous ->
			if (previous.abortTick == tick) previous.switched = true
			previous.ended = true
		}
		val dig = Dig(nextId++, start, tick, ms)
		digCount++
		aborted.remove(start.pos)?.takeIf { tick - it.tick <= RESUME_TICKS }?.let {
			dig.resumed = "${tick - it.tick}t/stage${it.stage}/p${progress(it.progress)}"
		}
		if (lastBreakTick >= 0 && tick - lastBreakTick <= MAX_GAP_TICKS) dig.sincePrevBreak = tick - lastBreakTick
		if (start.instabreak) {
			dig.fullTick = tick
			dig.clientBreakTick = tick
			dig.clientBreakOk = start.instabreakOk
			dig.breakSeq = start.seq
			dig.ended = true
			if (start.instabreakOk) markBroken(dig, tick)
		}
		digs.addLast(dig)
		active = dig
		capDigs(tick)
		val clientTicks = if (start.clientPerTick > 0f) "${ceil(1.0 / start.clientPerTick).toLong()}t" else "never"
		emit(
			"DIG#${dig.id} start pos=${pos(start.pos)} face=${start.face} block=${start.block} state=${start.stateId} " +
				"family=${start.family} strength=${start.strength ?: "-"} speed=${speed(start.speed)} " +
				"predicted=${start.predictedTicks?.let { "${it}t" } ?: "-"} clientPerTick=${progress(start.clientPerTick)} ($clientTicks) " +
				"instabreak=${if (start.instabreak) if (start.instabreakOk) "ok" else "failed" else "no"} seq=${start.seq} " +
				"ping=${start.ping} sincePrevBreak=${if (dig.sincePrevBreak >= 0) "${dig.sincePrevBreak}t" else "-"} resumed=${dig.resumed ?: "-"}",
		)
	}

	/** The client's `destroyBlock` on the block it is digging (continue path); false when no dig owns it. */
	fun clientBreak(pos: Long, ok: Boolean, tick: Long): Boolean {
		val dig = active?.takeIf { !it.ended && it.start.pos == pos } ?: return false
		dig.clientBreakTick = tick
		dig.clientBreakOk = ok
		dig.lastEventTick = tick
		if (ok) markBroken(dig, tick)
		return true
	}

	/** STOP_DESTROY_BLOCK: the client's progress reached 1 (its break, if any, ran just before). */
	fun stopSent(pos: Long, seq: Int, tick: Long) {
		val dig = active?.takeIf { it.start.pos == pos && it.fullTick < 0 }
		if (dig == null) {
			emit("SEND stop pos=${pos(pos)} seq=$seq dig=-")
			return
		}
		dig.fullTick = tick
		dig.breakSeq = seq
		dig.ended = true
		dig.lastEventTick = tick
		val clientBreak = when (dig.clientBreakOk) {
			true -> "ok"
			false -> "failed"
			null -> "none"
		}
		emit("DIG#${dig.id} full ${rel(dig, tick)} seq=$seq clientBreak=$clientBreak")
	}

	/** ABORT_DESTROY_BLOCK: the client stopped digging [pos] (key released or another block) at [progress]. */
	fun abortSent(pos: Long, progress: Float, tick: Long) {
		val dig = active?.takeIf { it.start.pos == pos && !it.ended }
		if (dig == null) {
			emit("SEND abort pos=${pos(pos)} progress=${progress(progress)} dig=-")
			return
		}
		dig.abortTick = tick
		dig.abortProgress = progress
		dig.ended = true
		dig.lastEventTick = tick
		if (dig.serverBreakTick < 0 && dig.clientBreakOk != true) {
			aborted.remove(pos)
			aborted[pos] = Aborted(tick, progress, dig.lastStage)
			while (aborted.size > MAX_ABORTED) aborted.remove(aborted.keys.first())
		}
		emit("DIG#${dig.id} abort ${rel(dig, tick)} progress=${progress(progress)} stage=${dig.lastStage}")
	}

	/** CHANGE_DESTROY_DIRECTION while digging. */
	fun directionSent(pos: Long, face: String, tick: Long) {
		val dig = active?.takeIf { it.start.pos == pos && !it.ended } ?: return
		dig.lastEventTick = tick
		emit("DIG#${dig.id} face=$face ${rel(dig, tick)}")
	}

	/** A block destruction stage for [pos]; written when it changes for a tracked position. */
	fun serverStage(pos: Long, stage: Int, breakerId: Int, self: Boolean, tick: Long, ms: Long) {
		val dig = digAt(pos) ?: return
		if (stage == dig.lastStageSeen) return
		dig.lastStageSeen = stage
		dig.lastEventTick = tick
		if (stage in 0..9) {
			if (dig.firstStageTick < 0) {
				dig.firstStage = stage
				dig.firstStageTick = tick
			}
			dig.lastStage = stage
			dig.lastStageTick = tick
		}
		emit("SRV stage dig=#${dig.id} pos=${pos(pos)} stage=$stage id=$breakerId self=${yesNo(self)} ${rel(dig, tick, ms)}")
	}

	/**
	 * A block update from the server (single or section packet), before the client applies it: [oldBlock] is what the
	 * client shows (possibly its own prediction). Written for tracked positions and their six neighbours; changes near a
	 * dig are kept for its spread count.
	 */
	fun serverBlock(pos: Long, oldBlock: String, oldFamily: String?, newBlock: String, source: String, tick: Long, ms: Long, clientProgress: Float) {
		if (oldBlock != newBlock && digs.any { val d = chebyshev(it.start.pos, pos); d in 1..SPREAD_RADIUS }) {
			changes.addLast(ServerChange(pos, tick, oldFamily))
			while (changes.size > MAX_CHANGES) changes.removeFirst()
		}
		val self = digAt(pos)
		if (self != null) {
			self.lastEventTick = tick
			if (newBlock == self.start.block) {
				// The server puts the dug block back without having broken it: the client's break did not count.
				if (self.clientBreakOk == true && self.serverBreakTick < 0) self.mispredict = true
			} else if (self.serverBreakTick < 0) {
				self.serverBreakTick = tick
				self.serverBreakMs = ms
				self.serverBlock = newBlock
				self.clientProgressAtServerBreak = clientProgress
				markBroken(self, tick)
			}
			emit("SRV block dig=#${self.id} rel=self pos=${pos(pos)} old=$oldBlock new=$newBlock src=$source ${rel(self, tick, ms)}")
			return
		}
		var neighbour: Dig? = null
		var relation: String? = null
		for (dig in digs) {
			val name = neighbourName(dig.start.pos, pos) ?: continue
			neighbour = dig
			relation = name
		}
		if (neighbour == null || relation == null) return
		emit("SRV block dig=#${neighbour.id} rel=$relation pos=${pos(pos)} old=$oldBlock new=$newBlock src=$source ${rel(neighbour, tick, ms)}")
	}

	/** A block-changed ack: every tracked break with a sequence up to [seq] is now settled by the server. */
	fun ack(seq: Int, tick: Long, ms: Long) {
		for (dig in digs) {
			if (dig.breakSeq <= 0 || dig.ackTick >= 0 || dig.breakSeq > seq) continue
			dig.ackTick = tick
			dig.ackMs = ms
			dig.lastEventTick = tick
			emit("SRV ack dig=#${dig.id} seq=$seq breakSeq=${dig.breakSeq} ${rel(dig, tick, ms)}")
		}
	}

	/** The prediction handler sets [pos] back to the server's state [serverBlock] after an ack ([clientBlock] was shown). */
	fun restore(pos: Long, clientBlock: String, serverBlock: String, tick: Long) {
		val dig = digAt(pos) ?: return
		dig.lastEventTick = tick
		if (serverBlock == dig.start.block && dig.clientBreakOk == true && dig.serverBreakTick < 0) dig.mispredict = true
		emit("SRV restore dig=#${dig.id} pos=${pos(pos)} client=$clientBlock server=$serverBlock ${rel(dig, tick)}")
	}

	/** Every client tick while recording: finishes settled digs and drops old state. */
	fun tick(now: Long) {
		for (dig in digs) {
			if (dig.finishedTick >= 0) continue
			val quiet = now - dig.lastEventTick >= SETTLE_TICKS
			if ((dig.ended || dig.serverBreakTick >= 0) && quiet || now - dig.startTick >= MAX_DIG_TICKS) finish(dig, now)
		}
		digs.removeAll { it.finishedTick >= 0 && now - it.finishedTick > TRACK_TICKS }
		while (changes.isNotEmpty() && now - changes.first().tick > CHANGE_TTL_TICKS) changes.removeFirst()
		while (aborted.isNotEmpty() && now - aborted.values.first().tick > RESUME_TICKS) aborted.remove(aborted.keys.first())
	}

	/** World change, disconnect or diagnostic off: summarises every open dig, then forgets all positions. */
	fun finishAll(now: Long) {
		for (dig in digs) if (dig.finishedTick < 0) finish(dig, now)
		digs.clear()
		changes.clear()
		aborted.clear()
		active = null
		lastBreakTick = -1L
	}

	private fun finish(dig: Dig, now: Long) {
		dig.finishedTick = now
		dig.ended = true
		val breakTick = if (dig.serverBreakTick >= 0) dig.serverBreakTick else dig.clientBreakTick.takeIf { dig.clientBreakOk == true } ?: -1L
		val spread = if (breakTick < 0) emptyList() else changes.filter { change ->
			change.pos != dig.start.pos && change.oldFamily == dig.start.family &&
				chebyshev(change.pos, dig.start.pos) <= SPREAD_RADIUS && abs(change.tick - breakTick) <= SPREAD_WINDOW_TICKS
		}.map { it.pos }.distinct()
		val clientBroke = dig.clientBreakOk == true
		val pingless = clientBroke && !dig.mispredict && (dig.serverBreakTick < 0 || dig.clientBreakTick <= dig.serverBreakTick)
		val end = when {
			dig.mispredict -> "mispredict"
			pingless -> "client"
			dig.serverBreakTick >= 0 -> "server"
			dig.abortTick >= 0 -> if (dig.switched) "switch" else "stop"
			else -> "open"
		}
		val start = dig.start
		val stages = if (dig.firstStageTick < 0) "-" else
			"${rel(dig, dig.firstStageTick)}(${dig.firstStage})..${rel(dig, dig.lastStageTick)}(${dig.lastStage})"
		emit(
			"SUM #${dig.id} pos=${pos(start.pos)} block=${start.block} family=${start.family} strength=${start.strength ?: "-"} " +
				"speed=${speed(start.speed)} predicted=${start.predictedTicks?.let { "${it}t" } ?: "-"} end=$end " +
				"clientPerTick=${progress(start.clientPerTick)} full=${relOrDash(dig, dig.fullTick)} " +
				"clientBreak=${relOrDash(dig, dig.clientBreakTick)}${dig.clientBreakOk?.let { if (it) "(ok)" else "(failed)" } ?: ""} " +
				"stages=$stages srvBreak=${if (dig.serverBreakTick < 0) "-" else "${rel(dig, dig.serverBreakTick)}/${dig.serverBreakMs - dig.startMs}ms(${dig.serverBlock})"} " +
				"clientProgressAtSrv=${if (dig.clientProgressAtServerBreak.isNaN()) "-" else progress(dig.clientProgressAtServerBreak)} " +
				"ack=${if (dig.ackTick < 0) "-" else "${rel(dig, dig.ackTick)}/${dig.ackMs - dig.startMs}ms"} seq=${if (dig.breakSeq > 0) dig.breakSeq else "-"} " +
				"abort=${if (dig.abortTick < 0) "-" else "${rel(dig, dig.abortTick)}(p${progress(dig.abortProgress)})"} ping=${start.ping} " +
				"sincePrevBreak=${if (dig.sincePrevBreak >= 0) "${dig.sincePrevBreak}t" else "-"} resumed=${dig.resumed ?: "-"} " +
				"mispredict=${yesNo(dig.mispredict)} spread=${spread.size}${if (spread.isEmpty()) "" else spread.joinToString(";", "[", "]") { offset(start.pos, it) }}",
		)
		val observedServer = if (dig.serverBreakTick >= 0) dig.serverBreakTick - dig.startTick else null
		val observedClient = if (clientBroke) dig.clientBreakTick - dig.startTick else null
		summary.add(
			MiningDiagSummary.Record(
				family = start.family,
				predicted = start.predictedTicks,
				serverBreak = observedServer,
				clientBreak = observedClient,
				pingless = pingless,
				mispredict = dig.mispredict,
				broken = breakTick >= 0 && !dig.mispredict,
				aborted = end == "switch" || end == "stop",
				gap = dig.sincePrevBreak.takeIf { it >= 0 },
				resumed = dig.resumed != null,
			),
		)
	}

	private fun markBroken(dig: Dig, tick: Long) {
		if (dig.brokenTick >= 0) return
		dig.brokenTick = tick
		lastBreakTick = max(lastBreakTick, tick)
	}

	private fun capDigs(now: Long) {
		while (digs.size > MAX_DIGS) {
			val victim = digs.firstOrNull { it.finishedTick >= 0 } ?: digs.first().also { finish(it, now) }
			digs.remove(victim)
			if (active === victim) active = null
		}
	}

	/** The newest dig at [pos]. */
	private fun digAt(pos: Long): Dig? = digs.lastOrNull { it.start.pos == pos }

	private fun rel(dig: Dig, tick: Long): String = "+${tick - dig.startTick}t"

	private fun rel(dig: Dig, tick: Long, ms: Long): String = "+${tick - dig.startTick}t/${ms - dig.startMs}ms"

	private fun relOrDash(dig: Dig, tick: Long): String = if (tick < 0) "-" else rel(dig, tick)

	companion object {
		/** A dig is summarised once nothing happened to it for this long after it ended (or the server broke it). */
		const val SETTLE_TICKS = 20L
		/** Digs still open after this long are summarised anyway. */
		const val MAX_DIG_TICKS = 1200L
		/** Finished digs stay tracked this long for late packets (regenerating ores, late acks). */
		const val TRACK_TICKS = 100L
		const val MAX_DIGS = 24
		/** Aborted progress older than this is no longer matched as a resume. */
		const val RESUME_TICKS = 1200L
		const val MAX_ABORTED = 64
		/** Longest gap since the previous break that still counts as "since previous break". */
		const val MAX_GAP_TICKS = 200L
		const val SPREAD_RADIUS = 2
		const val SPREAD_WINDOW_TICKS = 3L
		const val CHANGE_TTL_TICKS = 140L
		const val MAX_CHANGES = 512

		fun pos(pos: Long): String = "${BlockPos.getX(pos)},${BlockPos.getY(pos)},${BlockPos.getZ(pos)}"

		fun chebyshev(a: Long, b: Long): Int = max(
			max(abs(BlockPos.getX(a) - BlockPos.getX(b)), abs(BlockPos.getY(a) - BlockPos.getY(b))),
			abs(BlockPos.getZ(a) - BlockPos.getZ(b)),
		)

		/** `up`, `down`, `north` (-z), `south` (+z), `west` (-x) or `east` (+x) for a face neighbour of [center], else null. */
		fun neighbourName(center: Long, pos: Long): String? {
			val dx = BlockPos.getX(pos) - BlockPos.getX(center)
			val dy = BlockPos.getY(pos) - BlockPos.getY(center)
			val dz = BlockPos.getZ(pos) - BlockPos.getZ(center)
			if (abs(dx) + abs(dy) + abs(dz) != 1) return null
			return when {
				dy == 1 -> "up"
				dy == -1 -> "down"
				dz == -1 -> "north"
				dz == 1 -> "south"
				dx == -1 -> "west"
				else -> "east"
			}
		}

		private fun offset(center: Long, pos: Long): String =
			"${BlockPos.getX(pos) - BlockPos.getX(center)},${BlockPos.getY(pos) - BlockPos.getY(center)},${BlockPos.getZ(pos) - BlockPos.getZ(center)}"

		fun progress(value: Float): String = if (value.isNaN()) "-" else String.format(Locale.ROOT, "%.4f", value)

		private fun speed(value: Double?): String = value?.let { Math.round(it).toString() } ?: "-"

		private fun yesNo(value: Boolean): String = if (value) "yes" else "no"
	}
}

/** Per-family aggregation of finished digs for `/xclipsen dev miner diag summary` (pure, unit-tested). */
internal class MiningDiagSummary {
	class Record(
		val family: String,
		val predicted: Int?,
		/** Ticks from the dig's start to the server's block change, when there was one. */
		val serverBreak: Long?,
		/** Ticks from the dig's start to the client's own (successful) break. */
		val clientBreak: Long?,
		val pingless: Boolean,
		val mispredict: Boolean,
		val broken: Boolean,
		val aborted: Boolean,
		/** Ticks since the previous break when the dig started. */
		val gap: Long?,
		val resumed: Boolean,
	)

	private class Mean {
		var sum = 0.0
		var count = 0

		fun add(value: Double) {
			sum += value
			count++
		}

		fun text(signed: Boolean = false): String {
			if (count == 0) return "- (n=0)"
			val mean = sum / count
			return String.format(Locale.ROOT, if (signed) "%+.1ft (n=%d)" else "%.1ft (n=%d)", mean, count)
		}
	}

	private class Stats {
		var digs = 0
		var broken = 0
		var aborted = 0
		var pingless = 0
		var mispredicts = 0
		var resumed = 0
		val predicted = Mean()
		val serverBreak = Mean()
		val clientBreak = Mean()
		val gap = Mean()
		val deltaChained = Mean()
		val deltaCold = Mean()
	}

	private val families = LinkedHashMap<String, Stats>()

	val total: Int
		get() = families.values.sumOf { it.digs }

	fun add(record: Record) {
		val stats = families[record.family] ?: run {
			if (families.size >= MAX_FAMILIES) return
			Stats().also { families[record.family] = it }
		}
		stats.digs++
		if (record.broken) stats.broken++
		if (record.aborted) stats.aborted++
		if (record.pingless) stats.pingless++
		if (record.mispredict) stats.mispredicts++
		if (record.resumed) stats.resumed++
		record.predicted?.let { stats.predicted.add(it.toDouble()) }
		record.serverBreak?.let { stats.serverBreak.add(it.toDouble()) }
		record.clientBreak?.let { stats.clientBreak.add(it.toDouble()) }
		val gap = record.gap
		val chained = gap != null && gap <= CHAINED_GAP_TICKS
		if (gap != null && chained) stats.gap.add(gap.toDouble())
		// Observed minus predicted: the client's own break when it was pingless (the server only confirms it), otherwise
		// the server's. Resumed digs would hide carry-over behind earlier progress, so they are left out.
		val observed = if (record.pingless) record.clientBreak else record.serverBreak
		if (record.predicted != null && observed != null && !record.resumed && !record.mispredict) {
			(if (chained) stats.deltaChained else stats.deltaCold).add((observed - record.predicted).toDouble())
		}
	}

	fun lines(): List<String> = families.entries.sortedByDescending { it.value.digs }.map { (family, s) ->
		"$family: ${s.digs} digs (${s.broken} broken, ${s.aborted} aborted, ${s.resumed} resumed), predicted ${s.predicted.text()}, " +
			"server break ${s.serverBreak.text()}, client break ${s.clientBreak.text()}, pingless ${s.pingless}, " +
			"mispredicts ${s.mispredicts}, gap ${s.gap.text()}, observed-predicted chained ${s.deltaChained.text(signed = true)} " +
			"cold ${s.deltaCold.text(signed = true)}"
	}

	fun clear() = families.clear()

	companion object {
		/** A dig that starts within this many ticks of the previous break counts as chained mining (carry-over). */
		const val CHAINED_GAP_TICKS = 20L
		private const val MAX_FAMILIES = 64
	}
}

/** Text helpers of the mining diagnostic (pure, unit-tested). */
internal object MiningDiagText {
	private const val MAX_CHAT_LENGTH = 200
	private const val MAX_QUOTED_LENGTH = 64
	private val FORMATTING = Regex("§.")

	/**
	 * The kind of a mining-related server line, or null: Mithril Gourmand, the mineshaft portal, pickaxe abilities
	 * (used, ready, expired, cooldown) and a full inventory. Player chat that happens to match is redacted by the upload.
	 */
	fun chatKind(text: String): String? {
		val lower = text.lowercase()
		return when {
			"gourmand" in lower -> "gourmand"
			"mineshaft" in lower -> "mineshaft"
			"pickaxe ability" in lower || lower.endsWith(" is now available!") || lower.endsWith(" has expired!") ||
				"ability is on cooldown" in lower -> "ability"
			"inventory is full" in lower || "inventory full" in lower -> "inventory"
			else -> null
		}
	}

	/** `CHAT kind=<kind> chat="<text>"`: the quoted `chat="` field is what the shared upload format redacts. */
	fun chatLine(kind: String, text: String): String =
		"CHAT kind=$kind chat=\"${plain(text).take(MAX_CHAT_LENGTH).replace('"', '\'')}\""

	/** A display text as one quoted field: formatting removed, quotes replaced, at most [MAX_QUOTED_LENGTH] characters. */
	fun quote(text: String): String = "\"${plain(text).take(MAX_QUOTED_LENGTH).replace('"', '\'')}\""

	private fun plain(text: String): String = FORMATTING.replace(text, "").replace('\n', ' ').trim()
}
