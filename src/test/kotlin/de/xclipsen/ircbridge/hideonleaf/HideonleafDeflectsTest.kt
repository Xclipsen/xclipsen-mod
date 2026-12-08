package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.hideonleaf.HideonleafDeflects.Kind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HideonleafDeflectsTest {
	/** One tick of bullet [id]: eye distance, flying back to the shulker, clicked by the bot. */
	private data class Step(val eye: Double, val back: Boolean = false, val click: Boolean = false, val health: Float = 40f, val levitating: Boolean = false)

	private fun HideonleafDeflects.run(steps: List<Step>, id: Int = 7, startTick: Long = 0L): List<HideonleafDeflects.Event> {
		val events = ArrayList<HideonleafDeflects.Event>()
		for ((index, step) in steps.withIndex()) {
			val tick = startTick + index
			observe(tick, id, step.eye, step.back)
			if (step.click) onClick(id)
			events += observeTick(tick, step.health, step.levitating)
		}
		return events
	}

	/** A clean deflect from the live log (t=1791): approach with clicks, a jitter tick, the turn at 0.67, the overshoot past the shell, the next throw. */
	private fun deflect(clicks: Boolean = true): List<Step> =
		listOf(2.99, 2.80, 2.60, 2.21, 2.02, 1.82, 1.63, 1.66, 1.47, 1.16, 0.99, 0.82, 0.67).mapIndexed { index, eye ->
			Step(eye, click = clicks && index in setOf(0, 4, 6, 9, 12))
		} +
			listOf(2.06, 2.24, 2.62, 2.81, 3.00).map { Step(it, back = true) } +
			listOf(3.21, 3.39, 3.59, 3.78).map { Step(it) } +
			listOf(3.00, 2.81, 2.41, 2.22).map { Step(it) }

	@Test
	fun `a bullet turning back after our click with no hit is one clean deflect`() {
		val counter = HideonleafDeflects()
		val events = counter.run(deflect())
		assertEquals(listOf(Kind.DEFLECT), events.map { it.kind })
		val event = events.single()
		assertEquals(14L, event.tick, "second tick flying back")
		assertEquals(0.67, event.eyeFrom)
		assertEquals(2.06, event.eyeTo)
		assertEquals(0.67, event.closest)
		assertEquals(1, counter.deflects)
		assertEquals(0, counter.hits)
	}

	@Test
	fun `the deflect waits for a late hit before it counts`() {
		val counter = HideonleafDeflects()
		val steps = deflect().take(15) // turn confirmed at tick 14, not yet resolved
		assertTrue(counter.run(steps).isEmpty())
		assertEquals(0, counter.deflects)
		// Damage shows at tick 15, the bullet already on its way home: its closest approach (0.67) was the hit.
		val late = counter.run(listOf(Step(2.81, back = true, health = 36.45f)), startTick = 15)
		assertEquals(listOf(Kind.HIT, Kind.HIT_RETURN), late.map { it.kind })
		assertEquals(0, counter.deflects)
		assertEquals(1, counter.hits)
	}

	@Test
	fun `a bullet that hit the player and flies back is a hit, not a deflect`() {
		// Live log t=1494: clicked at 1.32 and 0.86, hit at 0.72 (health 40 -> 36.45, levitation), home from 0.60.
		val steps = listOf(2.63, 2.44, 2.24, 1.87, 1.68, 1.49, 1.32, 1.14, 0.97, 0.86).mapIndexed { index, eye -> Step(eye, click = index == 6 || index == 9) } +
			listOf(Step(0.72, health = 36.45f, levitating = true), Step(0.60, health = 36.45f, levitating = true)) +
			listOf(1.32, 1.49, 1.68, 1.89, 2.10).map { Step(it, back = true, health = 36.45f, levitating = true) }
		val counter = HideonleafDeflects()
		val events = counter.run(steps)
		assertEquals(listOf(Kind.HIT, Kind.HIT_RETURN), events.map { it.kind })
		val hit = events.first()
		assertEquals(10L, hit.tick)
		assertEquals(40f, hit.healthFrom)
		assertEquals(36.45f, hit.healthTo)
		assertEquals(0, counter.deflects)
		assertEquals(1, counter.hits)
	}

	@Test
	fun `damage with no bullet near is no hit`() {
		val counter = HideonleafDeflects()
		val events = counter.run(listOf(Step(6.0), Step(5.8), Step(5.6, health = 30f)))
		assertTrue(events.isEmpty())
		assertEquals(0, counter.hits)
	}

	@Test
	fun `a turn without a click of ours is logged but not counted`() {
		val counter = HideonleafDeflects()
		val events = counter.run(deflect(clicks = false))
		assertEquals(listOf(Kind.UNCLICKED), events.map { it.kind })
		assertEquals(0, counter.deflects)
	}

	@Test
	fun `one tick flying back is no turn, a bullet that passed the player is no deflect`() {
		val jitter = HideonleafDeflects()
		val steps = listOf(Step(3.0, click = true), Step(2.5), Step(2.6, back = true), Step(2.0), Step(1.5), Step(1.0))
		assertTrue(jitter.run(steps).isEmpty())
		assertEquals(0, jitter.deflects)

		// Passed at 0.8 and receded more than the pass margin, then flies home from far away: no deflect.
		val pass = HideonleafDeflects()
		val passed = listOf(Step(3.0), Step(2.0, click = true), Step(0.8, click = true), Step(1.5), Step(2.2), Step(3.0)) +
			listOf(2.8, 2.6, 2.4, 2.2, 2.0).map { Step(it, back = true) }
		assertTrue(pass.run(passed).isEmpty())
		assertEquals(0, pass.deflects)
	}

	@Test
	fun `a win right after the turn flushes it as a deflect, a new fight starts the counts over`() {
		val counter = HideonleafDeflects()
		assertTrue(counter.run(deflect().take(15)).isEmpty())
		assertEquals(listOf(Kind.DEFLECT), counter.flush().map { it.kind })
		assertEquals(1, counter.deflects)
		assertTrue(counter.flush().isEmpty())
		counter.resetTracks()
		assertEquals(1, counter.deflects, "a re-engage keeps the counts")
		counter.resetFight()
		assertEquals(0, counter.deflects)
		assertEquals(0, counter.hits)
	}

	@Test
	fun `every return of a reused bullet is counted again`() {
		val counter = HideonleafDeflects()
		val twice = deflect().dropLast(4) + deflect()
		val events = counter.run(twice)
		assertEquals(listOf(Kind.DEFLECT, Kind.DEFLECT), events.map { it.kind })
		assertEquals(2, counter.deflects)
	}
}
