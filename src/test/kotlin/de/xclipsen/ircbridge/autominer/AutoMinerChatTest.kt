package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.autominer.AutoMinerChat.Event
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AutoMinerChatTest {
	@Test
	fun `the Mithril Gourmand lines are found with colour codes and centring spaces`() {
		assertEquals(Event.GourmandStarted, AutoMinerChat.parse("                       §6§lMITHRIL GOURMAND STARTED!"))
		assertEquals(Event.GourmandEnded, AutoMinerChat.parse("§6§lMITHRIL GOURMAND ENDED!"))
		assertEquals(Event.GourmandEnded, AutoMinerChat.parse("MITHRIL GOURMAND ENDED"))
	}

	@Test
	fun `Don Expresso's warnings are read in seconds`() {
		assertEquals(Event.DonLeaving(60), AutoMinerChat.parse("§eDon Expresso is leaving in 1 minute!"))
		assertEquals(Event.DonLeaving(20), AutoMinerChat.parse("Don Expresso is leaving in 20 seconds!"))
		assertEquals(Event.DonLeaving(120), AutoMinerChat.parse("Don Expresso is leaving in 2 minutes"))
	}

	@Test
	fun `the portal line is found`() {
		assertEquals(Event.Portal, AutoMinerChat.parse("§5§lWOW! §r§aYou found a §bGlacite Mineshaft §aportal!"))
	}

	@Test
	fun `Tasty Mithril counts only in lines that read like a drop`() {
		assertEquals(Event.TastyMithril(1), AutoMinerChat.parse("§9§lRARE DROP! §aTasty Mithril"))
		assertEquals(Event.TastyMithril(3), AutoMinerChat.parse("+3 Tasty Mithril"))
		assertEquals(Event.TastyMithril(2), AutoMinerChat.parse("You found Tasty Mithril x2!"))
		assertNull(AutoMinerChat.parse("Bring your Tasty Mithril to Don Expresso!"))
	}

	@Test
	fun `Hypixel's Pickobulus count is read`() {
		assertEquals(Event.PickobulusDestroyed(57), AutoMinerChat.parse("§7Your §6Pickobulus §7destroyed §e57 §7blocks!"))
		assertEquals(Event.PickobulusDestroyed(1), AutoMinerChat.parse("Your Pickobulus destroyed 1 block!"))
		assertNull(AutoMinerChat.parse("[250] Someone: Your Pickobulus destroyed 80 blocks!"))
	}

	@Test
	fun `other players cannot trigger the events`() {
		assertNull(AutoMinerChat.parse("[312] [MVP+] Someone: MITHRIL GOURMAND STARTED!"))
		assertNull(AutoMinerChat.parse("Party > [MVP+] Someone: WOW! You found a Glacite Mineshaft portal!"))
		assertNull(AutoMinerChat.parse("[250] Someone: +5 Tasty Mithril"))
	}

	@Test
	fun `unrelated lines are ignored`() {
		assertNull(AutoMinerChat.parse(""))
		assertNull(AutoMinerChat.parse("You used your Pickobulus Pickaxe Ability!"))
		assertNull(AutoMinerChat.parse("MITHRIL GOURMAND"))
	}
}

class TastyMithrilCounterTest {
	@Test
	fun `inventory gains count and the first sample is only the base`() {
		val counter = TastyMithrilCounter()
		counter.onInventory(5, 0)
		assertEquals(0, counter.count)
		counter.onInventory(7, 10)
		assertEquals(2, counter.count)
		// Handing them in or a sack taking them is no drop.
		counter.onInventory(0, 20)
		counter.onInventory(1, 30)
		assertEquals(3, counter.count)
	}

	@Test
	fun `a chat drop and the matching inventory gain are one drop`() {
		val counter = TastyMithrilCounter()
		counter.onInventory(0, 0)
		counter.onChat(1, 5)
		assertEquals(1, counter.count)
		counter.onInventory(1, 10)
		assertEquals(1, counter.count)
		// The other order: the item first, the line after it.
		counter.onInventory(2, 20)
		counter.onChat(1, 22)
		assertEquals(2, counter.count)
	}

	@Test
	fun `a chat drop without an item (a sack) still counts`() {
		val counter = TastyMithrilCounter()
		counter.onInventory(0, 0)
		counter.onChat(2, 5)
		counter.onInventory(0, 5 + TastyMithrilCounter.WINDOW_TICKS + 1)
		assertEquals(2, counter.count)
		// A gain long after the line is a new drop.
		counter.onInventory(1, 500)
		assertEquals(3, counter.count)
	}

	@Test
	fun `reset starts over`() {
		val counter = TastyMithrilCounter()
		counter.onInventory(0, 0)
		counter.onInventory(4, 1)
		counter.reset()
		assertEquals(0, counter.count)
		counter.onInventory(4, 2)
		assertEquals(0, counter.count)
	}
}
