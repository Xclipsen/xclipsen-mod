package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.FakeMenuWorld
import de.xclipsen.ircbridge.automation.MenuItem
import de.xclipsen.ircbridge.automation.run
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The whole way through /boostercookie, with the menus of [HideonleafJumpBoostOffTest]. */
class HideonleafJumpBoostMenusTest {
	private val enabled = linkedSetOf("Speed", "Jump Boost", "Rabbit")
	private val cookieMenu = listOf(MenuItem(32, "Toggle Potion Effects", emptyList()), MenuItem(48, "Go Back", emptyList()))
	private val pageOne get() = listOf(effect(10, "Speed"), MenuItem(50, "Toggle All Effects", emptyList()), MenuItem(53, "Next Page", emptyList()))
	private val pageTwo get() = listOf(effect(10, "Jump Boost"), effect(22, "Rabbit"), MenuItem(45, "Previous Page", emptyList()))

	private fun effect(index: Int, name: String) = MenuItem(index, name, listOf("Currently: ${if (name in enabled) "ENABLED" else "DISABLED"}"))

	private val world = FakeMenuWorld().apply {
		onCommand = { later { show("Booster Cookie", cookieMenu) } }
		onClick = { item ->
			later {
				when (item.name) {
					"Toggle Potion Effects" -> show("(1/2) Toggle Potion Effects", pageOne)
					"Next Page" -> show("(2/2) Toggle Potion Effects", pageTwo)
					else -> {
						enabled -= item.name
						open = open?.copy(items = pageTwo)
					}
				}
			}
		}
	}
	private val ends = ArrayList<String?>()
	private val walk = HideonleafJumpBoostOff.menuWalk(world) { ends += it }

	@Test
	fun `it switches off Jump Boost and Rabbit once each and closes the menu`() {
		world.run(walk)
		assertEquals(listOf<String?>(null), ends)
		assertEquals(listOf("boostercookie"), world.sent)
		assertEquals(listOf(32, 53, 10, 22), world.clicks.map { it.second })
		assertEquals(listOf("Jump Boost", "Rabbit"), walk.clicked.toList())
		assertEquals(setOf("Speed"), enabled)
		assertNull(world.open)
	}

	@Test
	fun `its reasons name the menu that failed`() {
		world.onClick = {}
		world.run(walk)
		assertEquals("Toggle Potion Effects did not open", ends.single())
	}

	@Test
	fun `a toggle Hypixel does not switch off is named and never clicked again`() {
		val open = world.onClick
		world.onClick = { if (it.name != "Jump Boost") open(it) }
		world.run(walk)
		assertEquals("Hypixel did not switch off Jump Boost in time", ends.single())
		assertEquals(1, world.clicks.count { it.second == 10 })
	}

	@Test
	fun `no menu at all takes the whole step`() {
		world.onCommand = {}
		world.run(walk)
		assertEquals("the Booster Cookie menu did not open", ends.single())
		assertEquals(201, world.tick)
	}
}
