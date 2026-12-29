package de.xclipsen.ircbridge

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SkyBlockProfileTest {
	private val first = "11111111-2222-4333-8444-555555555555"
	private val second = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"

	@BeforeTest
	@AfterTest
	fun reset() = SkyBlockProfile.reset()

	private fun chat(line: String, now: Long, alpha: Boolean = false) = SkyBlockProfile.onMessage(line, alpha, now)

	@Test
	fun `the id and the name come from Hypixel's lines at the join`() {
		chat("§aYou are playing on profile: §ePear§b (Co-op)", 1_000)
		chat("§8Profile ID: $first", 1_100)
		assertEquals(first, SkyBlockProfile.id)
		assertEquals("pear", SkyBlockProfile.name)

		// The next server says it again, in the other order.
		chat("Profile ID: ${first.uppercase()}", 60_000)
		chat("You are playing on profile: Pear", 60_100)
		assertEquals(first, SkyBlockProfile.id)
	}

	@Test
	fun `a switch drops the id until the next id line`() {
		chat("You are playing on profile: Pear", 0)
		chat("Profile ID: $first", 0)
		chat("Your profile was changed to: Kiwi (Co-op)", 5_000)
		assertNull(SkyBlockProfile.id)
		assertEquals("kiwi", SkyBlockProfile.name)
		// The tab list still shows the old profile.
		SkyBlockProfile.onTab(listOf("Profile: Pear"), 6_000)
		assertEquals("kiwi", SkyBlockProfile.name)
		chat("Profile ID: $second", 9_000)
		SkyBlockProfile.onTab(listOf("Profile: Pear"), 12_000)
		assertEquals(second, SkyBlockProfile.id)
		assertEquals("kiwi", SkyBlockProfile.name)
	}

	@Test
	fun `a switch without its line shows in the next lines or in the tab list`() {
		chat("You are playing on profile: Pear", 0)
		chat("Profile ID: $first", 0)
		SkyBlockProfile.onTab(listOf("Area: Hub", " Profile: Pear ♲"), 20_000)
		assertEquals(first, SkyBlockProfile.id)
		SkyBlockProfile.onTab(listOf("Profile: Kiwi"), 30_000)
		assertNull(SkyBlockProfile.id)
		assertEquals("kiwi", SkyBlockProfile.name)

		chat("Profile ID: $second", 31_000)
		chat("You are playing on profile: Pear", 60_000)
		assertNull(SkyBlockProfile.id, "the id was the old profile's")
		chat("Profile ID: $first", 60_100)
		assertEquals("pear", SkyBlockProfile.name)

		chat("Profile ID: $second", 90_000)
		assertNull(SkyBlockProfile.name, "the name was the old profile's")
		SkyBlockProfile.onTab(listOf("Profile: Kiwi"), 101_000)
		assertEquals("kiwi", SkyBlockProfile.name)
		assertEquals(second, SkyBlockProfile.id)
	}

	@Test
	fun `the alpha server has its own profiles`() {
		chat("Profile ID: $first", 0, alpha = true)
		assertEquals("$first-alpha", SkyBlockProfile.id)
		assertTrue(SkyBlockProfile.ID.matches("$first-alpha"))
		assertTrue(SkyBlockProfile.isAlpha("alpha.hypixel.net"))
		assertFalse(SkyBlockProfile.isAlpha("mc.hypixel.net"))
		assertFalse(SkyBlockProfile.isAlpha(null))
	}

	@Test
	fun `other lines say nothing`() {
		chat("Party > [MVP+] Someone: Profile ID: $first", 0)
		chat("Profile ID: 1234", 0)
		chat("Profile ID: $first and more", 0)
		chat("Click here to view the profile", 0)
		SkyBlockProfile.onTab(listOf("Profile Viewer: Pear", "Profiles"), 0)
		assertNull(SkyBlockProfile.id)
		assertNull(SkyBlockProfile.name)
	}
}
