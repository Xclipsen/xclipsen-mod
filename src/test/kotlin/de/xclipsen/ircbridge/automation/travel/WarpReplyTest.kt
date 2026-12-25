package de.xclipsen.ircbridge.automation.travel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Hypixel's answers to a `/warp` ([WarpReply]). */
class WarpReplyTest {
	private val answers = listOf(
		"Warping..." to WarpReply.Accepted,
		"Please wait 5 seconds between SkyBlock warps!" to WarpReply.Cooldown(5),
		"Please wait 1 second between SkyBlock warps!" to WarpReply.Cooldown(1),
		"Please wait 900 seconds between SkyBlock warps!" to WarpReply.Cooldown(60),
		"You haven't unlocked this fast travel destination!" to WarpReply.Locked,
		"Unknown destination! Check the Fast Travel menu to view options!" to WarpReply.Unknown,
		"Couldn't warp you! Try again later." to WarpReply.TryLater,
		"You can't fast travel while in combat!" to WarpReply.Refused("You can't fast travel while in combat!"),
		"You cannot do that right now" to WarpReply.Refused("You cannot do that right now"),
	)

	@Test
	fun `every answer is recognised, with and without colours`() {
		for ((line, reply) in answers) {
			assertEquals(reply, WarpReply.of(line), line)
			assertEquals(reply, WarpReply.of("§r§c${line.take(4)}§e${line.drop(4)}§r"), line)
		}
	}

	@Test
	fun `the same words of another player mean nothing`() {
		for ((line, _) in answers) {
			for (sender in listOf("[MVP+] Someone: ", "Party > [VIP] Someone: ", "Guild > Someone [Member]: ", "From Someone: ", "[210] Someone: ", "§a[VIP] Someone§f: ")) {
				assertNull(WarpReply.of(sender + line), sender + line)
			}
		}
	}

	@Test
	fun `other lines are no answer`() {
		for (line in listOf("", "Your Pickobulus destroyed 40 blocks!", "This is not a warp", "Someone warped the party to a SkyBlock dungeon!")) {
			assertNull(WarpReply.of(line), line)
		}
	}
}
