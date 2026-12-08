package de.xclipsen.ircbridge.hideonleaf

import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import net.fabricmc.fabric.api.client.command.v2.ClientCommands as ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import java.util.ArrayDeque
import java.util.Locale

/**
 * Fight recorder of the Hideonleaf bot: while a fight runs and the debug trace is on, [HideonleafBot] fills one
 * [HideonleafFightSample] per fight tick into a ring of the last [CAPACITY] ticks (player, look, shulker peek, every
 * tracked bullet, crosshair, held item, use key, levitation, health, nearest other player). The ring is written as
 * `[HLDBG] REC` lines (one per tick, after a `REC dump` summary) when a rally ends badly: the shulker closed after this
 * engagement handled bullets (re-engage), a bullet hit the player ([HideonleafFightRecord.detect]: health drop or
 * levitation with a bullet within [HideonleafFightRecord.HIT_NEAR]), an own bullet passed the player or vanished next to
 * it without a deflect, a bullet flew through the shulker (used while still at the shell), or the fight was abandoned.
 * Hit dumps and the other dumps have separate budgets ([HideonleafDumpBudget]): at most one of each per rally
 * (engagement), [HideonleafDumpBudget.MAX_PER_FIGHT] per fight and [HideonleafDumpBudget.MAX_PER_MINUTE] per minute, so
 * other triggers never use up the dumps of a hit; `/xclipsen dev hideonleaf record dump` writes it on demand.
 *
 * Client thread only. Nothing runs while the debug trace is off or outside a fight; a sample reuses its preallocated
 * slot and only stores numbers and references, the text is built only for a dump.
 */
internal object HideonleafFightRecorder {
	const val CAPACITY = 80
	/** A detector trigger dumps a few ticks later, so the ring also shows what followed. */
	private const val TRIGGER_DELAY_TICKS = 5

	private val record = HideonleafFightRecord(CAPACITY)
	private var fightStartTick = 0L
	private val budget = HideonleafDumpBudget()
	private var pending: HideonleafFightRecord.Trigger? = null
	private var pendingDueTick = 0L
	private var lastDroppedClickTick = -1L

	/** Fight start or re-entry ([newFight] false): a new rally; a new fight also starts a new ring and dump budget. */
	fun onFightStart(tick: Long, newFight: Boolean) {
		pending?.let { dump(it) }
		pending = null
		budget.newRally()
		record.resetTracks()
		if (newFight) {
			record.clearSamples()
			fightStartTick = tick
			budget.newFight()
		}
	}

	/** The slot to fill for this fight tick, or null while the debug trace is off. */
	fun sample(tick: Long, droppedClickTick: Long): HideonleafFightSample? {
		if (!HideonleafDebug.enabled) return null
		val sample = record.next(tick)
		sample.relativeTick = tick - fightStartTick
		if (droppedClickTick != lastDroppedClickTick) {
			sample.droppedClick = droppedClickTick >= 0
			lastDroppedClickTick = droppedClickTick
		}
		return sample
	}

	/**
	 * After the sample of [tick] is filled: runs the detectors and writes a dump that is due. A hit replaces a pending
	 * trigger of another kind (the hit's ring is the one worth keeping).
	 */
	fun afterSample(tick: Long) {
		val trigger = record.detect()
		val replaces = trigger != null && trigger.hit && pending?.hit == false
		if (trigger != null && (pending == null || replaces) && !budget.rallyDumped(trigger.hit)) {
			pending = trigger
			pendingDueTick = tick + TRIGGER_DELAY_TICKS
			HideonleafDebug.write("REC trigger ${trigger.reason} bullet=${trigger.bulletId}: dump in ${TRIGGER_DELAY_TICKS}t")
		}
		val due = pending ?: return
		if (tick >= pendingDueTick) {
			pending = null
			dump(due)
		}
	}

	/** A bot click ([clicked]) or a use of the held key went out for the sample of [tick]. */
	fun markUse(tick: Long, clicked: Boolean) {
		val sample = record.latest() ?: return
		if (sample.tick != tick) return
		if (clicked) sample.clickQueued = true else sample.heldUse = true
	}

	/** Re-engage: the shulker closed. [reason] is set when this engagement handled bullets (the rally failed). */
	fun onRallyEnd(reason: String?) {
		val due = pending
		pending = null
		val trigger = when {
			due != null && reason != null -> due.copy(reason = "${due.reason}; then $reason")
			due != null -> due
			reason != null -> HideonleafFightRecord.Trigger(reason, -1)
			else -> return
		}
		dump(trigger)
	}

	/** The fight ended; a lost or abandoned one is dumped (or the pending trigger, also after a win). */
	fun onFightEnd(won: Boolean, reason: String) {
		val due = pending
		pending = null
		when {
			due != null -> dump(if (won) due else due.copy(reason = "${due.reason}; then fight abandoned ($reason)"))
			!won -> dump(HideonleafFightRecord.Trigger("fight abandoned ($reason)", -1))
		}
	}

	fun reset() {
		record.clearSamples()
		record.resetTracks()
		pending = null
		budget.newRally()
		budget.newFight()
		lastDroppedClickTick = -1L
	}

	private fun dump(trigger: HideonleafFightRecord.Trigger, manual: Boolean = false): Boolean {
		if (record.size == 0) return false
		if (!manual) {
			when (budget.take(trigger.hit, System.currentTimeMillis())) {
				HideonleafDumpBudget.Result.TAKEN -> Unit
				HideonleafDumpBudget.Result.RALLY_DONE -> return false
				HideonleafDumpBudget.Result.CAPPED -> {
					HideonleafDebug.write(
						"REC dump skipped (${trigger.reason}): at most ${HideonleafDumpBudget.MAX_PER_FIGHT} ${if (trigger.hit) "hit" else "other"} dumps " +
							"per fight and ${HideonleafDumpBudget.MAX_PER_MINUTE} per minute",
					)
					return false
				}
				HideonleafDumpBudget.Result.CAPPED_QUIET -> return false
			}
		}
		val context = try {
			HideonleafBot.recordContext()
		} catch (_: RuntimeException) {
			"context=n/a"
		}
		for (line in record.lines(trigger, context)) HideonleafDebug.write(line)
		record.clearSamples()
		return true
	}

	/** `/xclipsen dev hideonleaf record dump`; merged with [HideonleafScanner]'s `record` literal by Brigadier. */
	fun devCommand(requireDevMode: (CommandContext<FabricClientCommandSource>) -> Boolean): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("hideonleaf").then(
			ClientCommandManager.literal("record").then(
				ClientCommandManager.literal("dump").executes { context ->
					if (!requireDevMode(context)) return@executes 0
					val ticks = record.size
					if (dump(HideonleafFightRecord.Trigger("command", -1), manual = true)) {
						context.source.sendFeedback(Component.literal("§b[Hideonleaf Recorder] §fwrote $ticks fight ticks to latest.log ([HLDBG] REC)."))
						1
					} else {
						context.source.sendError(Component.literal("Hideonleaf recorder: nothing recorded (no fight with the debug trace on since the last dump)."))
						0
					}
				},
			),
		)
}

/**
 * Dump budget of [HideonleafFightRecorder] (pure, unit-tested): hit dumps and the other dumps (pass, vanish, flew
 * through, rally failed, fight abandoned) are counted apart, each at most once per rally, [MAX_PER_FIGHT] per fight and
 * [MAX_PER_MINUTE] per rolling minute, so a burst of other triggers never costs a hit its dump.
 */
internal class HideonleafDumpBudget {
	enum class Result {
		TAKEN,
		/** This rally already has a dump of this kind. */
		RALLY_DONE,
		/** Over the fight or minute cap, first time this fight for the kind: worth a log line. */
		CAPPED,
		/** Over the cap again. */
		CAPPED_QUIET,
	}

	private class Kind {
		var rallyDumped = false
		var thisFight = 0
		var capWarned = false
		val timesMs = ArrayDeque<Long>()
	}

	private val hit = Kind()
	private val other = Kind()

	fun newRally() {
		hit.rallyDumped = false
		other.rallyDumped = false
	}

	fun newFight() {
		for (kind in arrayOf(hit, other)) {
			kind.thisFight = 0
			kind.capWarned = false
		}
	}

	fun rallyDumped(hit: Boolean): Boolean = kind(hit).rallyDumped

	/** Takes one dump of the kind at [nowMs] when the budget allows it. */
	fun take(hit: Boolean, nowMs: Long): Result {
		val kind = kind(hit)
		if (kind.rallyDumped) return Result.RALLY_DONE
		while (kind.timesMs.isNotEmpty() && nowMs - kind.timesMs.first() > MINUTE_MS) kind.timesMs.removeFirst()
		if (kind.thisFight >= MAX_PER_FIGHT || kind.timesMs.size >= MAX_PER_MINUTE) {
			if (kind.capWarned) return Result.CAPPED_QUIET
			kind.capWarned = true
			return Result.CAPPED
		}
		kind.timesMs.addLast(nowMs)
		kind.thisFight++
		kind.rallyDumped = true
		return Result.TAKEN
	}

	private fun kind(hit: Boolean): Kind = if (hit) this.hit else other

	companion object {
		const val MAX_PER_FIGHT = 3
		const val MAX_PER_MINUTE = 4
		private const val MINUTE_MS = 60_000L
	}
}

/** One fight tick; reused in the ring ([reset]), numbers only plus registry ids (formatted at dump time). */
internal class HideonleafFightSample {
	var tick = 0L
	var relativeTick = 0L
	var x = 0.0
	var y = 0.0
	var z = 0.0
	var onGround = false
	var inWater = false
	var eyeX = 0.0
	var eyeY = 0.0
	var eyeZ = 0.0
	var yaw = 0f
	var pitch = 0f
	var peek = 0f
	var open = false
	var health = 0f
	var levitation = false
	var levitationTicks = 0
	var slot = 0
	var item: Any? = null
	/** The use key is held (no longer used by the fight: bullets are left-clicked). */
	var holding = false
	/** The held key made vanilla use the item this tick. */
	var heldUse = false
	/** A bot click was queued this tick. */
	var clickQueued = false
	/** A click from before still waits for vanilla's key handling. */
	var clickPending = false
	/** A queued click was dropped (an entity under the fresh crosshair). */
	var droppedClick = false
	/** 0 nothing/miss, 1 block, 2 entity. */
	var crosshair = 0
	var crosshairEntityId = -1
	var crosshairType: Any? = null
	var crosshairBlock = 0L
	var nearestOther = Double.NaN
	var bulletCount = 0
	val bulletId = IntArray(MAX_BULLETS)
	val bulletX = DoubleArray(MAX_BULLETS)
	val bulletY = DoubleArray(MAX_BULLETS)
	val bulletZ = DoubleArray(MAX_BULLETS)
	val bulletVx = DoubleArray(MAX_BULLETS)
	val bulletVy = DoubleArray(MAX_BULLETS)
	val bulletVz = DoubleArray(MAX_BULLETS)
	val bulletEye = DoubleArray(MAX_BULLETS)
	val bulletShulker = DoubleArray(MAX_BULLETS)
	val bulletClosing = DoubleArray(MAX_BULLETS)
	val bulletAngle = DoubleArray(MAX_BULLETS)
	val bulletFlags = IntArray(MAX_BULLETS)

	fun reset(tick: Long) {
		this.tick = tick
		relativeTick = 0L
		heldUse = false
		clickQueued = false
		clickPending = false
		droppedClick = false
		holding = false
		levitation = false
		levitationTicks = 0
		crosshair = 0
		crosshairEntityId = -1
		crosshairType = null
		crosshairBlock = 0L
		item = null
		nearestOther = Double.NaN
		bulletCount = 0
	}

	/** Adds a tracked bullet (at most [MAX_BULLETS]; the caller passes the nearest first when it matters). */
	fun addBullet(
		id: Int, x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double,
		eye: Double, shulker: Double, closing: Double, angle: Double, flags: Int,
	) {
		val index = bulletCount
		if (index >= MAX_BULLETS) return
		bulletId[index] = id
		bulletX[index] = x
		bulletY[index] = y
		bulletZ[index] = z
		bulletVx[index] = vx
		bulletVy[index] = vy
		bulletVz[index] = vz
		bulletEye[index] = eye
		bulletShulker[index] = shulker
		bulletClosing[index] = closing
		bulletAngle[index] = angle
		bulletFlags[index] = flags
		bulletCount = index + 1
	}

	companion object {
		const val MAX_BULLETS = 4
		/** The bullet flies back to the shulker (deflected). */
		const val RETURNING = 1
		/** The bullet's motion flies at another player. */
		const val AT_OTHER = 2
	}
}

/** Ring of [HideonleafFightSample]s, the bad-rally detectors and the dump text (pure, unit-tested). */
internal class HideonleafFightRecord(val capacity: Int) {
	/** [hit]: a bullet hit the player (its own dump budget, [HideonleafDumpBudget]). */
	data class Trigger(val reason: String, val bulletId: Int, val hit: Boolean = false)

	private class Track(var lastEye: Double, var lastShulker: Double) {
		var minEye = lastEye
		var approached = false
		var approaching = false
		var deflected = false
		var reported = false
		var receding = 0
		var seenTick = 0L
		/** Shulker distance where the bullet last turned back to the shulker ([deflected]). */
		var turnShulker = 0.0
		/** Came within [THROUGH_NEAR] of the shulker centre since it was last beyond [THROUGH_MAX] (at the shell). */
		var atShell = false
		var throughTicks = 0
		var throughReported = false
	}

	private val ring = Array(capacity) { HideonleafFightSample() }
	private var head = 0
	var size = 0
		private set
	private val tracks = HashMap<Int, Track>()

	/** The slot for [tick] (the oldest one once full), reset. */
	fun next(tick: Long): HideonleafFightSample {
		val sample = ring[head]
		sample.reset(tick)
		head = (head + 1) % capacity
		if (size < capacity) size++
		return sample
	}

	/** The [index]th oldest sample (0 = oldest). */
	operator fun get(index: Int): HideonleafFightSample {
		require(index in 0 until size)
		return ring[(head - size + index + capacity) % capacity]
	}

	fun latest(): HideonleafFightSample? = if (size == 0) null else get(size - 1)

	fun clearSamples() {
		head = 0
		size = 0
	}

	fun resetTracks() {
		tracks.clear()
	}

	/**
	 * Runs the detectors on the latest sample (call once per sample): a hit on the player (health drop or levitation
	 * starting while a bullet was within [HIT_NEAR] of the eyes in the last [HIT_WINDOW] samples), an own bullet that
	 * came within [PASS_NEAR] and now recedes from the eyes for two samples without flying back to the shulker (passed
	 * the player undeflected), one that vanished within [VANISH_NEAR] while still approaching, or one that went from within
	 * [THROUGH_NEAR] of the shulker centre away from both the shulker and the eyes for [THROUGH_TICKS] samples (flew
	 * through the shulker: a use reached it while it was still at the shell; not when it came back from farther than
	 * [THROUGH_TURN_MAX], the overshoot of a returned bullet before its next throw). A hit wins over the other triggers.
	 */
	fun detect(): Trigger? {
		val current = latest() ?: return null
		var trigger: Trigger? = null
		for (index in 0 until current.bulletCount) {
			val id = current.bulletId[index]
			val eye = current.bulletEye[index]
			val flags = current.bulletFlags[index]
			val shulker = current.bulletShulker[index]
			val track = tracks.getOrPut(id) { Track(eye, shulker) }
			track.seenTick = current.tick
			// Through the shulker: a use while the bullet was still at the shell (Hypixel sends it on through the shell,
			// it no longer counts): from the shell it moves away from the shulker and from the eyes at once, unlike a throw
			// (towards the eyes) or a pass at the player (far from the shell).
			if (shulker > THROUGH_MAX) {
				track.atShell = false
				track.throughTicks = 0
				track.throughReported = false
			} else if (shulker <= THROUGH_NEAR) {
				track.atShell = true
			}
			// A bullet returned from farther than THROUGH_TURN_MAX (a deflect or a hit at the player) overshoots the shell the
			// same way before the shulker throws it again (Hypixel reuses it): no use at the shell, not this trigger.
			val homeFromFar = track.deflected && track.turnShulker > THROUGH_TURN_MAX
			if (track.atShell && !homeFromFar && eye > track.lastEye + MOTION_EPSILON && shulker > track.lastShulker + MOTION_EPSILON) {
				track.throughTicks++
				if (track.throughTicks >= THROUGH_TICKS && !track.throughReported) {
					track.throughReported = true
					if (trigger == null) trigger = Trigger("bullet flew through the shulker (used while it was at the shell)", id)
				}
			} else if (eye < track.lastEye - MOTION_EPSILON) {
				track.throughTicks = 0
			}
			// Back to the shulker: by its motion, or (a stale or missing velocity) away from the eyes and closer to the shulker.
			val homing = eye > track.lastEye + MOTION_EPSILON && shulker < track.lastShulker - MOTION_EPSILON
			if (flags and HideonleafFightSample.RETURNING != 0 || homing) {
				if (!track.deflected) track.turnShulker = track.lastShulker
				track.deflected = true
				track.approaching = false
				track.receding = 0
			} else if (flags and HideonleafFightSample.AT_OTHER != 0) {
				track.approaching = false
				track.receding = 0
			} else if (eye < track.lastEye - MOTION_EPSILON) {
				if (track.deflected) {
					// Thrown again after a return (Hypixel reuses the bullet): a new approach.
					track.deflected = false
					track.reported = false
					track.minEye = eye
				}
				track.minEye = minOf(track.minEye, eye)
				track.approached = true
				track.approaching = true
				track.receding = 0
			} else if (eye > track.lastEye + MOTION_EPSILON) {
				track.approaching = false
				if (track.approached && !track.deflected && !track.reported && track.minEye <= PASS_NEAR && eye > track.minEye + PASS_MARGIN) {
					track.receding++
					if (track.receding >= PASS_TICKS) {
						track.reported = true
						if (trigger == null) trigger = Trigger("bullet passed the player undeflected (closest ${f2(track.minEye)})", id)
					}
				}
			}
			track.lastEye = eye
			track.lastShulker = shulker
		}
		val iterator = tracks.entries.iterator()
		while (iterator.hasNext()) {
			val (id, track) = iterator.next()
			if (track.seenTick == current.tick) continue
			if (trigger == null && track.approaching && !track.deflected && !track.reported && track.lastEye <= VANISH_NEAR) {
				trigger = Trigger("bullet vanished at the player undeflected (last ${f2(track.lastEye)})", id)
			}
			iterator.remove()
		}
		// A hit wins over any other trigger of the same tick.
		if (size >= 2) {
			val previous = get(size - 2)
			val damaged = current.health < previous.health - 0.01f
			val levitated = current.levitation && !previous.levitation
			if (damaged || levitated) {
				var nearestId = -1
				var nearest = Double.MAX_VALUE
				for (back in 0 until minOf(HIT_WINDOW, size)) {
					val sample = get(size - 1 - back)
					for (index in 0 until sample.bulletCount) {
						if (sample.bulletEye[index] < nearest) {
							nearest = sample.bulletEye[index]
							nearestId = sample.bulletId[index]
						}
					}
				}
				if (nearest <= HIT_NEAR) {
					val what = if (damaged) "health ${f2(previous.health.toDouble())}->${f2(current.health.toDouble())}" else "levitation"
					trigger = Trigger("bullet hit the player ($what, bullet ${f2(nearest)} from the eyes)", nearestId, hit = true)
				}
			}
		}
		return trigger
	}

	/** The `REC dump` summary and one `REC` line per sample, oldest first; [context] is the bot's fight state. */
	fun lines(trigger: Trigger, context: String): List<String> {
		val result = ArrayList<String>(size + 1)
		val last = latest()
		var lastUse = -1L
		var minEye = Double.MAX_VALUE
		for (index in 0 until size) {
			val sample = get(index)
			if (sample.heldUse || sample.clickQueued) lastUse = sample.tick
			for (bullet in 0 until sample.bulletCount) {
				if (trigger.bulletId >= 0 && sample.bulletId[bullet] != trigger.bulletId) continue
				minEye = minOf(minEye, sample.bulletEye[bullet])
			}
		}
		val first = if (size > 0) get(0) else null
		result += "REC dump reason=${trigger.reason} bullet=${if (trigger.bulletId >= 0) trigger.bulletId else "-"} ticks=$size " +
			"span=+${first?.relativeTick ?: 0}..+${last?.relativeTick ?: 0}t " +
			"lastUse=${if (lastUse >= 0 && last != null) "-${last.tick - lastUse}t" else "none"} " +
			"minEye=${if (minEye == Double.MAX_VALUE) "n/a" else f2(minEye)} $context"
		for (index in 0 until size) result += format(get(index))
		return result
	}

	companion object {
		const val PASS_NEAR = 2.5
		const val PASS_MARGIN = 0.3
		const val PASS_TICKS = 2
		const val VANISH_NEAR = 2.0
		const val THROUGH_NEAR = 0.8
		const val THROUGH_MAX = 2.5
		const val THROUGH_TICKS = 2
		/** A bullet that turned back farther than this from the shulker was returned at the player, not used at the shell. */
		const val THROUGH_TURN_MAX = 1.5
		const val HIT_NEAR = 1.5
		const val HIT_WINDOW = 3
		private const val MOTION_EPSILON = 0.005

		fun f2(value: Double): String = String.format(Locale.ROOT, "%.2f", value)

		private fun xyz(x: Double, y: Double, z: Double): String = "${f2(x)},${f2(y)},${f2(z)}"

		/** One `REC` line: `key=value`, two decimals; `use=` lists hold (key down), fire (held use), click, pend, drop. */
		fun format(sample: HideonleafFightSample): String {
			val builder = StringBuilder(256)
			builder.append("REC +").append(sample.relativeTick).append('t')
				.append(" feet=").append(xyz(sample.x, sample.y, sample.z))
				.append(" ground=").append(if (sample.onGround) 1 else 0)
				.append(" water=").append(if (sample.inWater) 1 else 0)
				.append(" eye=").append(xyz(sample.eyeX, sample.eyeY, sample.eyeZ))
				.append(" rot=").append(f2(sample.yaw.toDouble())).append('/').append(f2(sample.pitch.toDouble()))
				.append(" peek=").append(f2(sample.peek.toDouble())).append(" open=").append(if (sample.open) 1 else 0)
				.append(" hp=").append(f2(sample.health.toDouble()))
				.append(" lev=").append(if (sample.levitation) "${sample.levitationTicks}t" else "0")
				.append(" slot=").append(sample.slot + 1).append(" item=").append(sample.item ?: "-")
			val use = ArrayList<String>(5)
			if (sample.holding) use += "hold"
			if (sample.heldUse) use += "fire"
			if (sample.clickQueued) use += "click"
			if (sample.clickPending) use += "pend"
			if (sample.droppedClick) use += "drop"
			builder.append(" use=").append(if (use.isEmpty()) "-" else use.joinToString(","))
			builder.append(" aim=").append(
				when (sample.crosshair) {
					2 -> "entity:${sample.crosshairEntityId}:${sample.crosshairType ?: "?"}"
					1 -> "block:${blockText(sample.crosshairBlock)}"
					else -> "-"
				},
			)
			builder.append(" other=").append(if (sample.nearestOther.isNaN()) "-" else f2(sample.nearestOther))
			if (sample.bulletCount == 0) builder.append(" bullets=-")
			for (index in 0 until sample.bulletCount) {
				val flags = sample.bulletFlags[index]
				builder.append(" | b=").append(sample.bulletId[index])
					.append(" pos=").append(xyz(sample.bulletX[index], sample.bulletY[index], sample.bulletZ[index]))
					.append(" v=").append(xyz(sample.bulletVx[index], sample.bulletVy[index], sample.bulletVz[index]))
					.append(" eye=").append(f2(sample.bulletEye[index]))
					.append(" sh=").append(f2(sample.bulletShulker[index]))
					.append(" close=").append(f2(sample.bulletClosing[index]))
					.append(" off=").append(f2(sample.bulletAngle[index]))
					.append(" to=").append(
						when {
							flags and HideonleafFightSample.RETURNING != 0 -> "shulker"
							flags and HideonleafFightSample.AT_OTHER != 0 -> "other"
							else -> "us"
						},
					)
			}
			return builder.toString()
		}

		private fun blockText(packed: Long): String = "${BlockPos.getX(packed)},${BlockPos.getY(packed)},${BlockPos.getZ(packed)}"
	}
}
