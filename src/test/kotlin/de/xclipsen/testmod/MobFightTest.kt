package de.xclipsen.testmod

import de.xclipsen.testmod.MobLife.Hit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MobFightTest {
	@Test
	fun `names look like Hypixel's`() {
		assertEquals("[Lv5] Thrall 190/190❤", MobKind.THRALL.nametag(190).replace(Regex("§."), ""))
		assertEquals("[Lv33] ༕ Crypt Ghoul 2,000/2,000❤", MobKind.CRYPT_GHOUL.nametag(2000).replace(Regex("§."), ""))
		assertTrue("§e10,000§f/" in MobKind.GOLDEN_GHOUL.nametag(10_000))
		assertTrue("§c17§f/" in MobKind.SHY.nametag(17))
	}

	@Test
	fun `a run takes the kinds asked for that live on its island`() {
		assertEquals(listOf(MobKind.CRYPT_GHOUL, MobKind.GOLDEN_GHOUL), MobKind.select("hub", ""))
		assertEquals(listOf(MobKind.THRALL, MobKind.SHY), MobKind.select("rift", "shy, Thrall,golden_ghoul"))
		assertTrue(MobKind.select("rift", "zombie").isEmpty())
	}

	@Test
	fun `a mob takes one hit per cooldown until it is dead`() {
		val life = MobLife(MobKind.THRALL)
		assertEquals(Hit.HURT, life.hit(100, 0, 10, 60))
		assertEquals(Hit.TOO_SOON, life.hit(100, 9, 10, 60))
		assertEquals(90, life.health)
		assertEquals(Hit.KILLED, life.hit(100, 10, 10, 60))
		assertEquals(Hit.TOO_SOON, life.hit(100, 30, 10, 60))
		assertEquals(2, life.hits)
	}

	@Test
	fun `a Shy is out of reach once, from half its health on`() {
		val shy = MobLife(MobKind.SHY)
		assertEquals(listOf(Hit.HURT, Hit.HURT, Hit.HURT), listOf(0, 10, 20).map { shy.hit(23, it, 10, 60) })
		assertTrue(shy.isShielded(79))
		assertEquals(Hit.SHIELDED, shy.hit(23, 79, 10, 60))
		assertFalse(shy.isShielded(80))
		assertEquals(listOf(Hit.HURT, Hit.KILLED), listOf(80, 90).map { shy.hit(23, it, 10, 60) })
	}

	@Test
	fun `Rift Time runs down, and mobs never take its last ten seconds`() {
		val time = RiftTime(480)
		assertEquals("8m00s", time.text())
		repeat(20) { time.tick() }
		time.lose(8)
		assertEquals("7m51s", time.text())
		time.lose(470)
		assertEquals("10s", time.text())
		repeat(40) { time.tick() }
		time.lose(8)
		assertEquals("8s", time.text())
		assertTrue((1..159).all { time.tick() })
		assertFalse(time.tick())
	}

	@Test
	fun `each spot stepped on gives its hearts back, and all come back in the end`() {
		val hearts = SplatteredHearts(listOf(SplatteredHearts.Spot(2.5, 70.0, 0.5), SplatteredHearts.Spot(-1.5, 70.0, 0.5), SplatteredHearts.Spot(0.5, 70.0, 3.5)), 200)
		assertEquals(12, hearts.lost)
		assertEquals(0, hearts.step(0.5, 70.0, 0.5))
		assertEquals(0, hearts.step(2.5, 74.0, 0.5))
		assertEquals(1, hearts.step(2.0, 70.5, 0.9))
		assertEquals(8, hearts.lost)
		assertFalse(hearts.isOver(199))
		assertTrue(hearts.isOver(200))
	}
}
