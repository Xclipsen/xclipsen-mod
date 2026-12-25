package de.xclipsen.ircbridge.automation.safety

import de.xclipsen.ircbridge.automation.AutomationDebug
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.damagesource.DamageSource
import org.slf4j.helpers.NOPLogger
import java.util.UUID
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

	/** The guards the Hideonleaf bot passes: none of the new ones. */
	private val hideonleafOptions = BotFailsafe.Options(
		requireAotv = true,
		watchedSlots = intArrayOf(0),
		weaponSlot = 0,
		weaponProblem = { null },
		healthFraction = { -1.0 },
		damage = OwnHits,
		expectedMove = { false },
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
	fun `the Hideonleaf options leave the new guards off`() {
		val failsafe = BotFailsafe("Hideonleaf", NOPLogger.NOP_LOGGER, Trace(), hideonleafOptions)
		assertNull(failsafe.onChat("[ADMIN] Simon: hello"), "no staff guard")
		assertNull(failsafe.onChat("From [MVP+] Stranger: hi"), "no name guard")
		assertEquals(
			"running=false, guards: teleport>6 blocks without a bot move in 40t=off, hotbar(aotv slot 0, slot 1 'empty')=off, " +
				"health<35% for 10t=off, foreign damage 3x in 10 s=off, inventory-full warning=off, spots=0; " +
				"bot guards: death, jump boost; triggers=0, last=none",
			failsafe.statusLine(false, false, listOf("death", "jump boost"), "spots=0"),
		)
	}

	@Test
	fun `the staff and word guards stop through onChat`() {
		val trace = Trace()
		val failsafe = BotFailsafe(
			"Miner", NOPLogger.NOP_LOGGER, trace,
			BotFailsafe.Options(chatStaff = true, chatWords = listOf("macro", " "), chatTriggers = listOf(inventoryWarning)),
		)
		val staff = assertNotNull(failsafe.onChat("[ADMIN] Simon: hello"))
		assertTrue(staff.stops)
		assertEquals("a staff member wrote in all chat ([ADMIN] Simon)", staff.message)
		val word = assertNotNull(failsafe.onChat("Party > [MVP+] Leader: are you a macro"))
		assertTrue(word.stops)
		assertEquals("Leader wrote 'macro' in party chat", word.message)
		assertNull(failsafe.onChat("[302] [MVP+] Notch: hello"))
		assertEquals(
			listOf(
				"FAILSAFE staff triggered (stop): chat: [ADMIN] Simon: hello",
				"FAILSAFE chat word triggered (stop): chat: Party > [MVP+] Leader: are you a macro",
			),
			trace.lines,
		)
		val status = failsafe.statusLine(true, false, emptyList())
		assertTrue("staff chat=on" in status, status)
		assertTrue("chat words(1)=on" in status, status)
		assertTrue("last=chat word: chat: Party > [MVP+] Leader: are you a macro -> stop" in status, status)
	}

	@Test
	fun `the status line lists the new guards a bot switches on`() {
		val failsafe = BotFailsafe(
			"Miner", NOPLogger.NOP_LOGGER, Trace(),
			BotFailsafe.Options(
				lowHealthFraction = 0.0,
				damage = BotFailsafe.ExpectedDamage.NONE,
				forcedRotationDegrees = BotFailsafe.DEFAULT_FORCED_ROTATION_DEGREES,
				heldSlot = true,
				stopOnDeath = true,
				stayOnIsland = true,
				stayOnServer = true,
				stopOnWorldChange = true,
				nearbyPlayerRadius = BotFailsafe.DEFAULT_NEARBY_PLAYER_RADIUS,
				chatNameMention = true,
			),
		)
		val status = failsafe.statusLine(true, false, emptyList())
		for (guard in listOf(
			"death=on", "server rotation>25°=on", "held slot without a bot swap=off", "foreign damage 3x in 10 s=on",
			"island NONE (80t)=on", "server unknown (40t)=on", "world change without a bot move=on",
			"player within 16 blocks for 10 s=on (0 near)", "name in chat=on",
		)) {
			assertTrue(guard in status, "$guard in $status")
		}
		assertFalse("health<" in status)
	}

	@Test
	fun `a held-slot change is the bot's own only while its swap is pending or just requested`() {
		assertTrue(BotFailsafe.isOwnSlotChange(tick = 100, lastRequestTick = -1, pending = true))
		assertTrue(BotFailsafe.isOwnSlotChange(tick = 100, lastRequestTick = 99, pending = false))
		assertTrue(BotFailsafe.isOwnSlotChange(tick = 100, lastRequestTick = 100 - BotFailsafe.OWN_SLOT_CHANGE_TICKS, pending = false))
		assertFalse(BotFailsafe.isOwnSlotChange(tick = 100, lastRequestTick = 99 - BotFailsafe.OWN_SLOT_CHANGE_TICKS, pending = false))
		assertFalse(BotFailsafe.isOwnSlotChange(tick = 100, lastRequestTick = -1, pending = false), "the bot never swapped")
	}

	@Test
	fun `an NPC or a mob that is a player entity is no real player`() {
		assertTrue(BotFailsafe.isRealPlayer(UUID.fromString("00000000-0000-4000-8000-000000000001")))
		assertFalse(BotFailsafe.isRealPlayer(UUID.fromString("00000000-0000-2000-8000-000000000001")))
	}
}
