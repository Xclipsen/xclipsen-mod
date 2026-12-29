package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.IslandTrip
import de.xclipsen.ircbridge.automation.travel.WarpPlace

/** What a [TiaVisit] sees and does in the game. */
internal interface TiaBody : WalkBody {
	/** Sets out for her place. */
	fun goToTia()

	/** Whether she is loaded. */
	val seesTia: Boolean

	/** Sets out for the quickest place to click her from that is not one of [without]; false when there is none. */
	fun goToTiaStand(without: Set<Long>): Boolean

	/** Turns to her and clicks her as soon as she is under the crosshair. */
	fun clickTia(): SoulBody.Click
	val exchange: TiaExchange
}

/**
 * The visit to Tia the Fairy in the Hub: to her place, next to her, a click, then the exchange in her menu until fewer than
 * 5 souls are left ([TiaExchange]). What does not work out ends it with the reason. The rules only: [TiaBody] is the
 * game. Client thread.
 */
internal class TiaVisit(private val body: TiaBody) {
	enum class State { START, GO, STAND, CLICK, MENU, DONE }

	var state = State.START
		private set
	private var stateTick = body.tick
	private var arrivedTick = -1L
	private val badStands = HashSet<Long>()
	private var tries = 0
	private var problem = ""

	val isDone: Boolean get() = state == State.DONE

	fun tick() {
		when (state) {
			State.START -> {
				body.goToTia()
				enter(State.GO)
			}
			State.GO -> go()
			State.STAND -> when (body.trip) {
				SoulBody.Trip.RUNNING -> Unit
				SoulBody.Trip.ARRIVED -> {
					body.hold()
					enter(State.CLICK)
				}
				SoulBody.Trip.FAILED -> end("no way to her (${body.tripProblem})")
			}
			State.CLICK -> click()
			State.MENU -> menu()
			State.DONE -> Unit
		}
	}

	private fun go() {
		if (ticks % LOOK_TICKS == 0L && goToStand()) return
		when (body.trip) {
			SoulBody.Trip.RUNNING -> arrivedTick = -1
			SoulBody.Trip.FAILED -> end("no way to her (${body.tripProblem})")
			SoulBody.Trip.ARRIVED -> {
				if (arrivedTick < 0) arrivedTick = body.tick
				if (body.tick - arrivedTick > SEARCH_TICKS) end(if (body.seesTia) "no place to click her from" else "she is not at ${PLACE.place?.let { "${it.x.toInt()} ${it.y.toInt()} ${it.z.toInt()}" }}")
			}
		}
	}

	private fun goToStand(): Boolean {
		if (!body.seesTia || !body.goToTiaStand(badStands)) return false
		enter(State.STAND)
		return true
	}

	private fun click() {
		when (body.clickTia()) {
			SoulBody.Click.SENT -> {
				body.exchange.open()
				return enter(State.MENU)
			}
			SoulBody.Click.NO_STAND -> if (ticks > SEARCH_TICKS) return end("she is gone")
			// Somebody in front of her moves on.
			SoulBody.Click.NO_SIGHT, SoulBody.Click.NOT_YET -> Unit
		}
		if (ticks <= AIM_TICKS) return
		body.cell?.let(badStands::add)
		if (++tries >= MOST_STANDS || !goToStand()) end("she never came under the crosshair")
	}

	private fun menu() {
		val exchange = body.exchange
		if (body.clickDropped) {
			exchange.cancel()
			return enter(State.CLICK)
		}
		when (exchange.result) {
			TiaExchange.Result.RUNNING -> Unit
			// Another player may have her in the way by now: the same steps again, from where the feet are.
			TiaExchange.Result.AGAIN -> enter(State.CLICK)
			TiaExchange.Result.DONE -> end("")
			TiaExchange.Result.NONE, TiaExchange.Result.FAILED -> end(exchange.problem.ifEmpty { "her menu was interrupted" })
		}
	}

	/** Something took the player elsewhere: once back in the Hub it begins again. */
	fun onAway() {
		if (isDone) return
		if (state == State.MENU) body.exchange.cancel()
		body.hold()
		badStands.clear()
		enter(State.START)
	}

	/** For the chat at the end. */
	val outcome: String
		get() {
			val exchange = body.exchange
			val done = if (exchange.exchanged > 0) "Tia took ${exchange.exchanged} Fairy Souls" else null
			val left = exchange.left?.let { "$it left" }
			return when {
				problem.isNotEmpty() -> "${listOfNotNull(done, left).joinToString(", ").ifEmpty { "nothing exchanged at Tia the Fairy" }}: $problem. Exchange the rest yourself in the Hub."
				done == null -> "nothing to exchange at Tia the Fairy (${left ?: "none left"})."
				else -> "$done, $left."
			}
		}

	private fun end(problem: String) {
		this.problem = problem.trim().trimEnd('.')
		body.hold()
		enter(State.DONE)
	}

	private val ticks: Long get() = body.tick - stateTick

	private fun enter(next: State) {
		state = next
		stateTick = body.tick
		arrivedTick = -1
	}

	companion object {
		/** Where she stands, by the wiki (since January 2026). */
		val PLACE = IslandTrip.Target(IslandType.HUB, WarpPlace(119.5, 65.0, 147.5))
		private const val LOOK_TICKS = 10L
		private const val SEARCH_TICKS = 60L
		private const val AIM_TICKS = 60L
		private const val MOST_STANDS = 3
	}
}
