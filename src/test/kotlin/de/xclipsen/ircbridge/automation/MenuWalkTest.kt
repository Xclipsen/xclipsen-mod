package de.xclipsen.ircbridge.automation

import de.xclipsen.ircbridge.automation.travel.cross.blank
import net.minecraft.SharedConstants
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponentMap
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.server.Bootstrap
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.EntityEquipment
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemLore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The way /quests, "Find all Fairy Souls", "Fairy Souls Guide", with menus cut down from GUI scans of 2026-12-28. */
class MenuWalkTest {
	private val soulsItem = MenuItem(10, "Find all Fairy Souls", listOf("", "✖ Found: 106/295", "", "Forever ongoing quest...", "", "Click to view details!"))
	private val questLog = listOf(
		MenuItem(0, "", emptyList()),
		MenuItem(4, "Quest Log", listOf("/quests", "", "View your active quests, progress,", "and rewards.")),
		soulsItem,
		MenuItem(11, "Select a Faction", listOf("", "✖ Talk to Elle.", "", "Started:", "Spring 4th, Year 522", "8:33pm")),
		MenuItem(48, "Go Back", listOf("To Quests & Chapters")),
		MenuItem(49, "Close", emptyList()),
		MenuItem(50, "Completed Quests", listOf("Take a peek at the past and", "browse quests you've", "already completed.", "", "Completed: 30", "", "Click to view!")),
	)
	private val guide = listOf(
		MenuItem(10, "Miscellaneous", listOf("Fairy Souls: 4/17", "Dungeons: 8", "Fishing: 5", "Garden: 2", "Placeable: 1", "Glacite Mineshafts: 1")),
		MenuItem(11, "Safari", listOf("Fairy Souls: 4/4")),
		MenuItem(12, "The End", listOf("Fairy Souls: 0/12")),
		MenuItem(23, "Hub", listOf("Fairy Souls: 80/81")),
		MenuItem(48, "Go Back", listOf("To Quest Log")),
		MenuItem(49, "Close", emptyList()),
	)

	/** Exactly the coming bot's way; it finds the quest by its name and lore, whatever slot it is in. */
	private fun soulStep(title: String, items: List<MenuItem>, clicked: Set<String>): MenuStep = when (title) {
		"Quest Log" -> items.firstOrNull { it.name == "Find all Fairy Souls" && "Click to view details!" in it.lore }
			?.let { MenuStep.Click(it, opens = true) } ?: MenuStep.Wait
		"Fairy Souls Guide" -> if (items.any { item -> item.lore.any { it.startsWith("Fairy Souls: ") } }) MenuStep.Done else MenuStep.Wait
		else -> MenuStep.Wait
	}

	private val world = FakeMenuWorld().apply {
		onCommand = { later { show("Quest Log", questLog) } }
		onClick = { if (it.name == soulsItem.name) later { show("Fairy Souls Guide", guide) } }
	}
	private val ends = ArrayList<MenuWalk.Failure?>()

	private fun walk(
		command: String? = "quests",
		options: MenuWalk.Options = MenuWalk.Options(),
		isOwn: (String) -> Boolean = { it == "Quest Log" || it == "Fairy Souls Guide" },
		step: (String, List<MenuItem>, Set<String>) -> MenuStep = ::soulStep,
	) = MenuWalk("the Quest Log", command, isOwn, step, options, world) { ends += it }

	private fun failure(): MenuWalk.Failure = assertNotNull(ends.single(), "the walk succeeded")

	@Test
	fun `the way to the Fairy Souls Guide is one command and one click, then it reads and closes`() {
		val walk = walk()
		world.run(walk)
		assertEquals(listOf<MenuWalk.Failure?>(null), ends)
		assertEquals(listOf("quests"), world.sent)
		assertEquals(listOf("Quest Log" to 10), world.clicks)
		assertEquals(1L, world.closes)
		assertNull(world.open)
		val counts = walk.lastMenu?.items.orEmpty().filter { it.lore.firstOrNull()?.startsWith("Fairy Souls: ") == true }.associate { it.name to it.lore.first() }
		assertEquals(mapOf("Miscellaneous" to "Fairy Souls: 4/17", "Safari" to "Fairy Souls: 4/4", "The End" to "Fairy Souls: 0/12", "Hub" to "Fairy Souls: 80/81"), counts)
		// The end is told once, and nothing is left to close.
		world.runOn(walk, 100)
		assertEquals(1, ends.size)
		assertEquals(1L, world.closes)
	}

	@Test
	fun `a quest in another slot is found by its name`() {
		world.onCommand = { world.later { world.show("Quest Log", questLog.map { if (it == soulsItem) it.copy(index = 13) else it }) } }
		world.run(walk())
		assertEquals(listOf("Quest Log" to 13), world.clicks)
		assertNull(ends.single())
	}

	@Test
	fun `every menu, its late content and every click get a pause`() {
		// The title comes first, the items three ticks later.
		world.onCommand = {
			world.later(4) { world.show("Quest Log", emptyList()) }
			world.later(7) { world.open = world.open?.copy(items = questLog) }
		}
		world.run(walk(options = MenuWalk.Options(menuPause = 6..6, clickPause = 8..8)))
		// Command at 1. The empty menu is seen at 5 and its content after a pause at 12: click at 19, after one more. The guide
		// comes at 23, is seen after the click's pause at 28 and closed at 35, after its own.
		assertEquals(listOf(1, 19, 35), world.actedAt)
		assertNull(ends.single())
	}

	@Test
	fun `the command waits for its gap and for an open screen to close`() {
		val walk = walk()
		world.commandAllowed = false
		world.run(walk, 20)
		world.commandAllowed = true
		world.otherScreen = true
		world.run(walk, 20)
		assertTrue(world.sent.isEmpty())
		world.otherScreen = false
		world.run(walk)
		assertEquals(listOf("quests"), world.sent)
		assertNull(ends.single())
	}

	@Test
	fun `a screen that never closes ends the walk without a command`() {
		world.otherScreen = true
		world.run(walk())
		assertEquals(MenuWalk.Cause.NOT_ASKED, failure().cause)
		assertEquals("close the open menu first", failure().reason)
		assertTrue(world.sent.isEmpty())
	}

	@Test
	fun `an item that is not in the open menu is never clicked`() {
		// The step answers with what another menu showed, a wrong name in that slot, and a slot of the player's inventory.
		for (item in listOf(MenuItem(23, "Hub", emptyList()), soulsItem.copy(name = "Relic Hunting"), MenuItem(60, "Find all Fairy Souls", soulsItem.lore))) {
			ends.clear()
			world.run(walk(step = { _, _, _ -> MenuStep.Click(item, opens = true) }))
			assertEquals(MenuWalk.Cause.TOO_LONG, failure().cause)
		}
		assertTrue(world.clicks.isEmpty())
	}

	@Test
	fun `a lost click is repeated, but not endlessly`() {
		var lost = 1
		world.onClick = { if (lost-- <= 0) world.later { world.show("Fairy Souls Guide", guide) } }
		world.run(walk())
		assertNull(ends.single())
		assertEquals(2, world.clicks.size)
		assertTrue(world.actedAt[2] - world.actedAt[1] >= 20, "clicks at ${world.actedAt}")

		ends.clear()
		world.clicks.clear()
		world.onClick = {}
		world.run(walk())
		assertEquals(MenuWalk.Cause.NOT_ANSWERED, failure().cause)
		assertEquals("the click on \"Find all Fairy Souls\" opened nothing", failure().reason)
		assertEquals(4, world.clicks.size)
		assertNull(world.open)
	}

	@Test
	fun `a click that opens nothing goes out again only once the item has changed`() {
		fun offer(left: Int) = MenuItem(22, "Exchange Fairy Souls", listOf("Souls: $left", "Click to exchange!"))
		world.onClick = { item ->
			val left = item.lore.first().substringAfter(": ").toInt() - 5
			// The answer takes longer than the pause after a click.
			world.later(15) { world.open = world.open?.copy(items = listOf(offer(left))) }
		}
		val walk = walk(command = null, isOwn = { it == "Fairy" }, step = { _, items, _ ->
			val item = items.single()
			if (item.lore.first() == "Souls: 0") MenuStep.Done else MenuStep.Click(item, opens = false)
		})
		world.later { world.show("Fairy", listOf(offer(10))) }
		world.run(walk)
		assertNull(ends.single())
		assertEquals(2, world.clicks.size)
		assertEquals(setOf("Exchange Fairy Souls"), walk.clicked)
	}

	@Test
	fun `a menu an NPC opens needs no command`() {
		val walk = walk(command = null)
		assertTrue(walk.expects("Quest Log"))
		world.later(10) { world.show("Quest Log", questLog) }
		world.run(walk)
		assertTrue(world.sent.isEmpty())
		assertNull(ends.single())
	}

	@Test
	fun `a menu that does not open ends the walk, and is closed when it comes after all`() {
		world.lag = 60
		val walk = walk(options = MenuWalk.Options(openTicks = 40))
		world.run(walk)
		assertEquals(MenuWalk.Cause.NOT_OPENED, failure().cause)
		assertEquals("the Quest Log did not open", failure().reason)
		assertTrue(walk.expects("Quest Log"), "a bot must not stop on it")
		world.runOn(walk, 100)
		assertEquals(1L, world.closes)
		assertNull(world.open)
		assertFalse(walk.expects("Quest Log"))
	}

	@Test
	fun `a menu that comes long after the end is the player's`() {
		world.onCommand = {}
		val walk = walk(options = MenuWalk.Options(openTicks = 40))
		world.run(walk)
		world.runOn(walk, 60)
		world.show("Quest Log", questLog)
		assertFalse(walk.expects("Quest Log"))
		world.runOn(walk, 20)
		assertNotNull(world.open)
	}

	@Test
	fun `a menu the server closes may be gone for a moment before its next one`() {
		world.onClick = {
			world.serverClose()
			world.later(10) { world.show("Fairy Souls Guide", guide) }
		}
		world.run(walk(options = MenuWalk.Options(clickPause = 0..0)))
		assertNull(ends.single())

		ends.clear()
		world.onClick = { world.serverClose() }
		world.run(walk(options = MenuWalk.Options(clickPause = 0..0)))
		assertEquals(MenuWalk.Cause.CLOSED, failure().cause)
	}

	@Test
	fun `Escape ends the walk at once, also right after the click that opens the next menu`() {
		// Two ticks after the click: in its pause, and two ticks before the guide comes.
		val walk = walk()
		var clickedAt = 0
		world.run(walk) {
			if (world.clicks.isNotEmpty() && clickedAt == 0) clickedAt = world.tick - 1
			if (clickedAt > 0 && world.tick == clickedAt + 2) world.escape()
		}
		assertEquals(MenuWalk.Cause.CLOSED, failure().cause)
		assertEquals("the Quest Log was closed", failure().reason)
		assertEquals(clickedAt + 2, world.tick)
		assertTrue(walk.expects("Fairy Souls Guide"), "a bot must not stop on it")
		world.runOn(walk, 20)
		assertNull(world.open, "the guide still came and was closed")
		assertEquals(1, world.clicks.size)
	}

	@Test
	fun `Escape ends the walk also when the next menu opens in the same tick`() {
		val walk = walk()
		world.onClick = { world.later { world.escape(); world.show("Fairy Souls Guide", guide) } }
		world.run(walk)
		assertEquals(MenuWalk.Cause.CLOSED, failure().cause)
		assertNull(world.open)
	}

	@Test
	fun `a screen of the player ends the walk at once, also between two menus`() {
		world.onClick = {
			world.serverClose()
			world.later(3) { world.otherScreen = true }
			world.later(8) { world.show("Fairy Souls Guide", guide) }
		}
		val walk = walk(options = MenuWalk.Options(clickPause = 0..0))
		world.run(walk)
		assertEquals(MenuWalk.Cause.CLOSED, failure().cause)
		assertEquals(world.actedAt.last() + 3, world.tick)
	}

	@Test
	fun `another screen ends the walk, unless it waits for screens`() {
		world.lag = 30
		val chat: () -> Unit = { if (world.tick == 5) world.otherScreen = true }
		val walk = walk()
		world.run(walk, each = chat)
		assertEquals(MenuWalk.Cause.CLOSED, failure().cause)
		assertEquals("another screen opened before the Quest Log", failure().reason)
		assertEquals(5, world.tick)
		world.runOn(walk, 60)
		assertNull(world.open, "its menu still came and was closed")

		val patient = FakeMenuWorld(lag = 30).apply {
			onCommand = { later { show("Quest Log", questLog) } }
			onClick = { later { show("Fairy Souls Guide", guide) } }
		}
		ends.clear()
		patient.run(MenuWalk("the Quest Log", "quests", { it == "Quest Log" || it == "Fairy Souls Guide" }, ::soulStep, MenuWalk.Options(waitsForScreens = true), patient) { ends += it }) {
			if (patient.tick == 5) patient.otherScreen = true
		}
		assertNull(ends.single())
	}

	@Test
	fun `a foreign menu is neither clicked nor closed nor expected`() {
		world.onCommand = { world.later { world.show("SkyBlock Menu", questLog) } }
		val walk = walk()
		world.run(walk)
		assertEquals(MenuWalk.Cause.CLOSED, failure().cause)
		assertFalse(walk.expects("SkyBlock Menu"))
		world.runOn(walk, 60)
		assertTrue(world.clicks.isEmpty())
		assertEquals("SkyBlock Menu", world.open?.title)
	}

	@Test
	fun `cancel tells nothing and closes the menu, also the next one on its way`() {
		val early = walk()
		world.run(early, 2)
		early.cancel()
		world.runOn(early, 20)
		assertEquals(1L, world.closes)

		val clicking = walk()
		world.run(clicking) { if (world.clicks.isNotEmpty()) clicking.cancel() }
		assertNull(world.open)
		assertTrue(clicking.expects("Fairy Souls Guide"))
		world.runOn(clicking, 20)
		assertNull(world.open)
		assertEquals(3L, world.closes)
		assertTrue(ends.isEmpty())
	}

	@Test
	fun `a menu of an earlier walk that comes before the command is closed`() {
		world.commandAllowed = false
		val walk = walk()
		world.later { world.show("Quest Log", questLog) }
		world.run(walk, 10) { if (world.open != null) assertTrue(walk.expects("Quest Log"), "a bot must not stop on it") }
		assertEquals(1L, world.closes)
		world.commandAllowed = true
		world.run(walk)
		assertNull(ends.single())
	}

	@Test
	fun `a step that gives up closes the menu and names its reason`() {
		world.run(walk(step = { _, _, _ -> MenuStep.Fail("the quest is not in the Quest Log") }))
		assertEquals(MenuWalk.Cause.STEP, failure().cause)
		assertEquals("the quest is not in the Quest Log", failure().reason)
		assertNull(world.open)
	}

	@Test
	fun `only the chest's own slots are read, without formatting`() {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
		// A server's data gives items their components; this one needs none.
		@Suppress("DEPRECATION")
		Items.PAPER.builtInRegistryHolder().let { if (!it.areComponentsBound()) it.bindComponents(DataComponentMap.EMPTY) }
		fun stack(name: String) = ItemStack(Items.PAPER).apply {
			set(DataComponents.CUSTOM_NAME, Component.literal(name))
			set(DataComponents.LORE, ItemLore(listOf(Component.literal("§7 Found: §e106§6/§e295"))))
		}
		val chest = SimpleContainer(9).apply { setItem(3, stack("§aFind all Fairy Souls")) }
		val inventory = Inventory(blank<LocalPlayer>(), EntityEquipment()).apply { setItem(9, stack("§aFind all Fairy Souls")) }
		val slots = List(9) { Slot(chest, it, 0, 0) } + List(27) { Slot(inventory, 9 + it, 0, 0) }
		slots.forEachIndexed { index, slot -> slot.index = index }
		assertEquals(listOf(MenuItem(3, "Find all Fairy Souls", listOf("Found: 106/295"))), ClientMenuWorld.itemsOf(slots))
	}
}
