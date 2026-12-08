package de.xclipsen.ircbridge.hideonleaf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HideonleafFightRecordTest {
	private fun HideonleafFightRecord.tick(tick: Long, health: Float = 20f, vararg bullets: Triple<Int, Double, Int>): HideonleafFightRecord.Trigger? {
		val sample = next(tick)
		sample.relativeTick = tick
		sample.health = health
		for ((id, eye, flags) in bullets) sample.addBullet(id, 0.0, 70.0, eye, 0.0, 0.0, -0.3, eye, 5.0, 0.3, 4.0, flags)
		return detect()
	}

	private fun bullet(eye: Double, flags: Int = 0) = Triple(7, eye, flags)

	@Test
	fun `the ring keeps the newest samples in order once it wraps`() {
		val record = HideonleafFightRecord(5)
		for (tick in 1L..7L) record.next(tick)
		assertEquals(5, record.size)
		assertEquals(listOf(3L, 4L, 5L, 6L, 7L), (0 until record.size).map { record[it].tick })
		assertEquals(7L, record.latest()?.tick)
		record.clearSamples()
		assertEquals(0, record.size)
		assertNull(record.latest())
	}

	@Test
	fun `a bullet that passes the player without a deflect triggers once`() {
		val record = HideonleafFightRecord(80)
		val triggers = listOf(6.0, 4.0, 2.0, 1.2, 1.6, 2.0, 2.6, 3.2).mapIndexed { index, eye -> record.tick(index.toLong(), 20f, bullet(eye)) }
		assertEquals(listOf(5), triggers.indices.filter { triggers[it] != null }, "second receding tick past the margin, then never again")
		val trigger = assertNotNull(triggers[5])
		assertEquals(7, trigger.bulletId)
		assertTrue(trigger.reason.startsWith("bullet passed the player undeflected (closest 1.20)"), trigger.reason)
	}

	@Test
	fun `a deflected bullet flying back is no pass, its next throw is watched again`() {
		val record = HideonleafFightRecord(80)
		var tick = 0L
		for (eye in listOf(6.0, 4.0, 2.0, 1.4)) assertNull(record.tick(tick++, 20f, bullet(eye)))
		for (eye in listOf(1.8, 2.6, 4.0, 5.5)) assertNull(record.tick(tick++, 20f, bullet(eye, HideonleafFightSample.RETURNING)), "deflected")
		// Thrown again: approaches and this time flies past.
		val second = listOf(5.0, 3.5, 2.0, 1.0, 1.5, 2.1).map { record.tick(tick++, 20f, bullet(it)) }
		assertNotNull(second.last())
		// A bullet flying at another player is never ours.
		val other = HideonleafFightRecord(80)
		for ((index, eye) in listOf(6.0, 3.0, 1.0, 2.0, 3.0).withIndex()) {
			assertNull(other.tick(index.toLong(), 20f, bullet(eye, HideonleafFightSample.AT_OTHER)))
		}
	}

	@Test
	fun `a bullet vanishing next to the player and a hit are detected`() {
		val record = HideonleafFightRecord(80)
		for ((index, eye) in listOf(5.0, 3.0, 1.0).withIndex()) assertNull(record.tick(index.toLong(), 20f, bullet(eye)))
		val vanished = assertNotNull(record.tick(3, 20f))
		assertTrue(vanished.reason.startsWith("bullet vanished at the player"), vanished.reason)
		assertEquals(7, vanished.bulletId)

		val hit = HideonleafFightRecord(80)
		assertNull(hit.tick(0, 20f, Triple(9, 3.0, HideonleafFightSample.RETURNING)))
		assertNull(hit.tick(1, 20f, Triple(9, 1.1, HideonleafFightSample.RETURNING)))
		val trigger = assertNotNull(hit.tick(2, 17f, Triple(9, 1.3, HideonleafFightSample.RETURNING)))
		assertEquals(9, trigger.bulletId)
		assertTrue(trigger.reason.startsWith("bullet hit the player (health 20.00->17.00, bullet 1.10"), trigger.reason)

		// Damage with no bullet near (fall, another mob) is not a bullet hit.
		val fall = HideonleafFightRecord(80)
		assertNull(fall.tick(0, 20f, Triple(9, 8.0, 0)))
		assertNull(fall.tick(1, 15f, Triple(9, 8.0, 0)))
	}

	@Test
	fun `dump lines carry a summary and one compact line per tick`() {
		val record = HideonleafFightRecord(80)
		val first = record.next(100)
		first.relativeTick = 40
		first.x = 1.0
		first.y = 70.0
		first.z = -2.5
		first.onGround = true
		first.eyeX = 1.0
		first.eyeY = 71.62
		first.eyeZ = -2.5
		first.yaw = 12.345f
		first.pitch = -4.5f
		first.peek = 0.5f
		first.open = true
		first.health = 20f
		first.slot = 0
		first.item = "minecraft:diamond_sword"
		first.holding = true
		first.heldUse = true
		first.crosshair = 2
		first.crosshairEntityId = 55
		first.crosshairType = "minecraft:shulker_bullet"
		first.nearestOther = 6.0
		first.addBullet(55, 1.5, 71.5, -1.0, 0.0, 0.0, -0.25, 1.23, 3.4, 0.25, 8.0, 0)
		val second = record.next(101)
		second.relativeTick = 41
		second.health = 20f
		second.levitation = true
		second.levitationTicks = 80
		second.clickQueued = true

		val lines = record.lines(HideonleafFightRecord.Trigger("test", 55), "fight=+41t")
		assertEquals(3, lines.size)
		assertEquals("REC dump reason=test bullet=55 ticks=2 span=+40..+41t lastUse=-0t minEye=1.23 fight=+41t", lines[0])
		assertEquals(
			"REC +40t feet=1.00,70.00,-2.50 ground=1 water=0 eye=1.00,71.62,-2.50 rot=12.35/-4.50 peek=0.50 open=1 hp=20.00 lev=0 " +
				"slot=1 item=minecraft:diamond_sword use=hold,fire aim=entity:55:minecraft:shulker_bullet other=6.00 | b=55 " +
				"pos=1.50,71.50,-1.00 v=0.00,0.00,-0.25 eye=1.23 sh=3.40 close=0.25 off=8.00 to=us",
			lines[1],
		)
		assertTrue(lines[2].startsWith("REC +41t "), lines[2])
		assertTrue(lines[2].contains(" lev=80t ") && lines[2].contains(" use=click ") && lines[2].endsWith(" bullets=-"), lines[2])
	}

	@Test
	fun `a bullet flying back to the shulker without a usable velocity is no pass`() {
		// The sim (and a stale client interpolation) reports no motion: eye 3.64 -> 2.44 -> 4.44 while the shulker
		// distance grows on the way in and shrinks on the way back, as in a deflected throw.
		val record = HideonleafFightRecord(80)
		val path = listOf(4.24 to 1.2, 3.64 to 1.8, 3.04 to 2.4, 2.44 to 3.0, 2.64 to 2.8, 3.24 to 2.2, 3.84 to 1.6, 4.44 to 1.0)
		for ((index, distances) in path.withIndex()) {
			val sample = record.next(index.toLong())
			sample.health = 20f
			sample.addBullet(9, 0.0, 70.0, 0.0, 0.0, 0.0, 0.0, distances.first, distances.second, 0.0, 1.0, 0)
			assertNull(record.detect(), "tick $index")
		}
	}

	@Test
	fun `a bullet used at the shell flying on through the shulker triggers, a normal throw does not`() {
		// eye/shulker distances: a throw from the shell towards the player (eye shrinks) is fine.
		val throwOut = HideonleafFightRecord(80)
		for ((index, distances) in listOf(5.3 to 0.0, 5.1 to 0.2, 4.9 to 0.4, 4.7 to 0.6, 4.5 to 0.8, 4.3 to 1.0).withIndex()) {
			val sample = throwOut.next(index.toLong())
			sample.health = 20f
			sample.addBullet(4, 0.0, 70.0, 0.0, 0.0, 0.0, 0.0, distances.first, distances.second, 0.0, 1.0, 0)
			assertNull(throwOut.detect(), "throw tick $index")
		}
		// Deflected at 0.6 from the shulker: back through the centre and on, away from the player.
		val through = HideonleafFightRecord(80)
		val path = listOf(4.7 to 0.6, 4.9 to 0.4, 5.1 to 0.2, 5.3 to 0.0, 5.5 to 0.2, 5.7 to 0.4, 5.9 to 0.6)
		val triggers = path.mapIndexed { index, distances ->
			val sample = through.next(index.toLong())
			sample.health = 20f
			sample.addBullet(4, 0.0, 70.0, 0.0, 0.0, 0.0, 0.0, distances.first, distances.second, 0.0, 1.0, 0)
			through.detect()
		}
		assertEquals(listOf(5), triggers.indices.filter { triggers[it] != null })
		assertTrue(triggers[5]!!.reason.startsWith("bullet flew through the shulker"), triggers[5]!!.reason)
	}
}
