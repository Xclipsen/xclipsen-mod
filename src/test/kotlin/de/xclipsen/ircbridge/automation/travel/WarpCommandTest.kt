package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.WarpCommand.Cause
import de.xclipsen.ircbridge.automation.travel.WarpCommand.Result
import de.xclipsen.ircbridge.automation.travel.WarpCommand.Rules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A module's own warp ([Rules.MODULE], the Commission Macro's `/warp camp`) and what a trip does differently. */
class WarpCommandTest {
	private val world = FakeWarpWorld()
	private var there = false

	private fun command(rules: Rules = Rules.MODULE) =
		WarpCommand(rules, world).apply { begin("camp", "Dwarven Base Camp", world.now) { there } }

	private fun WarpCommand.run(ms: Long): Result {
		var result: Result = Result.Running
		val end = world.now + ms
		while (world.now < end && result is Result.Running) {
			result = tick(world.now)
			world.now += FakeWarpWorld.TICK_MS
		}
		return result
	}

	@Test
	fun `it is there after a second at the destination without a screen`() {
		val command = command()
		command.run(500)
		assertEquals(listOf("warp camp"), world.commands)
		command.onMessage("Warping...", world.now)
		there = true
		world.screenOpen = true
		assertIs<Result.Running>(command.run(5_000))
		world.screenOpen = false
		assertIs<Result.Running>(command.run(950))
		assertIs<Result.Arrived>(command.run(50))
		assertEquals(1, world.commands.size)
	}

	@Test
	fun `a module tries three times, then gives up`() {
		val failed = assertIs<Result.Failed>(command().run(60_000))
		assertEquals(Cause.NO_ANSWER, failed.cause)
		assertEquals("no arrival at the Dwarven Base Camp after 3 × /warp camp", failed.reason)
		assertEquals(3, world.commands.size)
	}

	@Test
	fun `the cooldown is waited for and costs no try`() {
		val command = command()
		command.run(100)
		command.onMessage("Please wait 4 seconds between SkyBlock warps!", world.now)
		command.run(4_450)
		assertEquals(1, world.commands.size)
		command.run(200)
		assertEquals(2, world.commands.size)
		assertEquals(1, command.sends)
	}

	@Test
	fun `a locked destination ends it at once`() {
		val command = command()
		command.run(100)
		command.onMessage("§cYou haven't unlocked this fast travel destination!", world.now)
		assertEquals("you haven't unlocked the Dwarven Base Camp warp (/warp camp)", assertIs<Result.Failed>(command.run(50)).reason)
	}

	@Test
	fun `a Warping line after the answer timeout stops the second command`() {
		for (rules in listOf(Rules.MODULE, Rules.TRIP)) {
			world.commands.clear()
			var open = true
			val command = WarpCommand(rules, world, { _, _ -> if (open) null else "a fight" }).apply { begin("camp", "camp", world.now) { false } }
			command.run(100)
			open = false
			command.run(rules.answerMs + 500)
			assertFalse(command.isSent)
			command.onMessage("Warping...", world.now)
			open = true
			assertTrue(command.isSent)
			assertIs<Result.Running>(command.run(rules.acceptedMs - 100))
			assertEquals(1, world.commands.size)
		}
	}

	@Test
	fun `only a trip gives up on a refusal`() {
		for ((line, cause) in listOf("Couldn't warp you! Try again later." to Cause.REFUSED, "You can't fast travel while in combat!" to Cause.REFUSED)) {
			val module = command()
			module.run(100)
			module.onMessage(line, world.now)
			assertIs<Result.Running>(module.run(1_000))

			val trip = command(Rules.TRIP)
			trip.run(100)
			trip.onMessage(line, world.now)
			assertEquals(cause, assertIs<Result.Failed>(trip.run(50)).cause)
		}
	}

	@Test
	fun `a You can't line long after the command is about something else`() {
		val trip = command(Rules.TRIP)
		trip.run(2_200)
		trip.onMessage("You can't use this ability here!", world.now)
		assertIs<Result.Running>(trip.run(100))
	}

	@Test
	fun `nothing goes out with a screen open or while the gate is shut`() {
		world.screenOpen = true
		val command = command()
		assertIs<Result.Running>(command.run(5_000))
		assertTrue(world.commands.isEmpty())
		world.screenOpen = false
		val gated = WarpCommand(Rules.TRIP, world, { _, _ -> "a fight" }).apply { begin("camp", "camp", world.now) { false } }
		assertIs<Result.Running>(gated.run(5_000))
		assertEquals("a fight", gated.waitingFor)
		assertTrue(world.commands.isEmpty())
	}
}
