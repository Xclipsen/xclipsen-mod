package de.xclipsen.ircbridge.automation.safety

import de.xclipsen.ircbridge.automation.AutomationDebug
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.damagesource.DamageSource
import org.slf4j.helpers.NOPLogger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BotFailsafeTest {
	private class Trace : AutomationDebug.Sink {
		val lines = ArrayList<String>()
		override val enabled = true

		override fun write(message: String) {
			lines += message
		}

		override fun writeThrottled(key: String, interval: Int, text: String) {
			lines += text
		}
	}

	private object OwnHits : BotFailsafe.ExpectedDamage {
		override val label = "the Hideonleaf"

		override fun isExpected(player: LocalPlayer, source: DamageSource, tick: Long): Boolean = false
	}

	private val inventoryWarning = BotFailsafe.ChatTrigger.inventoryFull(
		stops = false, message = "your inventory is full; item drops may be lost (the bot keeps running)",
	)

	/** The guards the Hideonleaf bot passes. */
	private val hideonleafOptions = BotFailsafe.Options(
		requireAotv = true,
		watchedSlots = intArrayOf(0),
		weaponSlot = 0,
		weaponProblem = { null },
		damage = OwnHits,
		chatTriggers = listOf(inventoryWarning),
	)

	@Test
	fun `a chat warning fires once per run and is recorded`() {
		val trace = Trace()
		val failsafe = BotFailsafe("Test", NOPLogger.NOP_LOGGER, trace, BotFailsafe.Options(chatTriggers = listOf(inventoryWarning)))
		assertNull(failsafe.onChat("You picked up a Shard"))
		val result = assertNotNull(failsafe.onChat("Your inventory is full!"))
		assertFalse(result.stops)
		assertEquals("your inventory is full; item drops may be lost (the bot keeps running)", result.message)
		assertNull(failsafe.onChat("Your inventory is full!"), "a warning fires once per run")
		assertEquals(listOf("FAILSAFE inventory triggered (warned): full-inventory message: Your inventory is full!"), trace.lines)
		assertTrue("inventory-full warning=sent" in failsafe.statusLine(true, false, emptyList()))
	}

	@Test
	fun `a stopping chat trigger returns its stop reason`() {
		val trace = Trace()
		val stop = BotFailsafe.ChatTrigger.inventoryFull(stops = true, message = "your inventory is full")
		val failsafe = BotFailsafe("Test", NOPLogger.NOP_LOGGER, trace, BotFailsafe.Options(chatTriggers = listOf(stop)))
		val result = assertNotNull(failsafe.onChat("§cYOUR INVENTORY IS FULL"))
		assertTrue(result.stops)
		assertEquals("your inventory is full", result.message)
		assertEquals(listOf("FAILSAFE inventory triggered (stop): full-inventory message: §cYOUR INVENTORY IS FULL"), trace.lines)
		assertTrue("inventory-full stop=fired" in failsafe.statusLine(false, false, emptyList()))
	}

	@Test
	fun `the Hideonleaf status line keeps its format`() {
		val failsafe = BotFailsafe("Hideonleaf", NOPLogger.NOP_LOGGER, Trace(), hideonleafOptions)
		assertEquals(
			"running=false, guards: teleport>6 blocks without a bot AOTV click in 40t=off, hotbar(aotv slot 0, slot 1 'empty')=off, " +
				"health<35% for 10t=off, foreign damage 3x in 10 s=off, inventory-full warning=off, spots=0; " +
				"bot guards: death, jump boost; triggers=0, last=none",
			failsafe.statusLine(false, false, listOf("death", "jump boost"), "spots=0"),
		)
		assertTrue(
			"hotbar(aotv slot 0, slot 1 'empty')=on, health<35% for 10t=off, foreign damage 3x in 10 s=off, inventory-full warning=on" in
				failsafe.statusLine(running = true, hopping = true, botGuards = emptyList()),
			"hopping rests the health and damage guards, not the hotbar",
		)
	}

	@Test
	fun `a recorded trigger is traced, counted and shown as the last one`() {
		val trace = Trace()
		val failsafe = BotFailsafe("Hideonleaf", NOPLogger.NOP_LOGGER, trace, hideonleafOptions)
		failsafe.record("player", "Steve at (1.00,2.00,3.00) next to shulker:4", "skip target")
		failsafe.record("server", "server mini1A -> mini2B for 41t without a bot hop", "stop")
		assertEquals(
			listOf(
				"FAILSAFE player triggered (skip target): Steve at (1.00,2.00,3.00) next to shulker:4",
				"FAILSAFE server triggered (stop): server mini1A -> mini2B for 41t without a bot hop",
			),
			trace.lines,
		)
		assertTrue(failsafe.statusLine(false, false, emptyList()).endsWith("triggers=2, last=server: server mini1A -> mini2B for 41t without a bot hop -> stop (0 s ago)"))
	}

	@Test
	fun `guards a bot leaves out are not listed`() {
		val failsafe = BotFailsafe(
			"Farm", NOPLogger.NOP_LOGGER, Trace(),
			BotFailsafe.Options(
				watchedSlots = intArrayOf(0, 3), watchEmptySlots = false, lowHealthFraction = 0.0,
				forcedRotationDegrees = BotFailsafe.DEFAULT_FORCED_ROTATION_DEGREES,
			),
		)
		assertEquals(
			"running=true, guards: teleport>6 blocks without a bot AOTV click in 40t=off, rotation>25° without the bot=off, " +
				"hotbar(slot 1 'empty', slot 4 'empty')=on; bot guards: player nearby; triggers=0, last=none",
			failsafe.statusLine(true, false, listOf("player nearby")),
		)
	}
}
