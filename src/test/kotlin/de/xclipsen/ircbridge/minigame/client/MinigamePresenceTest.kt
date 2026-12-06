package de.xclipsen.ircbridge.minigame.client

import de.xclipsen.ircbridge.minigame.client.MatchStartPolicy.Action
import de.xclipsen.ircbridge.minigame.client.MatchStartPolicy.ScreenKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MinigamePresenceTest {
	@Test
	fun clientStartsAwayAndComesOnlineInAWorld() {
		val tracker = AwayTracker(delayMillis = 10_000L)
		assertTrue(tracker.away, "no connection on the title screen at start")
		assertFalse(tracker.update(inWorld = false, busy = false, nowMillis = 0L))
		assertTrue(tracker.update(inWorld = true, busy = false, nowMillis = 1_000L))
		assertFalse(tracker.away)
	}

	@Test
	fun shortGapsWithoutAWorldDoNotGoAway() {
		val tracker = AwayTracker(delayMillis = 10_000L)
		tracker.update(inWorld = true, busy = false, nowMillis = 0L)
		// A server switch or reconfiguration: the world is gone for a few seconds only.
		assertFalse(tracker.update(inWorld = false, busy = false, nowMillis = 1_000L))
		assertFalse(tracker.update(inWorld = false, busy = false, nowMillis = 9_000L))
		assertFalse(tracker.update(inWorld = true, busy = false, nowMillis = 9_500L))
		// The gap starts again from zero.
		assertFalse(tracker.update(inWorld = false, busy = false, nowMillis = 10_000L))
		assertFalse(tracker.update(inWorld = false, busy = false, nowMillis = 19_999L))
		assertTrue(tracker.update(inWorld = false, busy = false, nowMillis = 20_000L))
		assertTrue(tracker.away)
		assertFalse(tracker.update(inWorld = false, busy = false, nowMillis = 30_000L), "reported once")
	}

	@Test
	fun aRunningMatchOrAnOpenMinigameScreenKeepsThePlayerOnline() {
		val tracker = AwayTracker(delayMillis = 10_000L)
		tracker.update(inWorld = true, busy = false, nowMillis = 0L)
		assertFalse(tracker.update(inWorld = false, busy = true, nowMillis = 1_000L))
		assertFalse(tracker.update(inWorld = false, busy = true, nowMillis = 60_000L))
		assertFalse(tracker.away)
		// Once the match is over the delay starts.
		assertFalse(tracker.update(inWorld = false, busy = false, nowMillis = 61_000L))
		assertTrue(tracker.update(inWorld = false, busy = false, nowMillis = 71_000L))
		// Back in a world (or busy again): online at once.
		assertTrue(tracker.update(inWorld = false, busy = true, nowMillis = 72_000L))
		assertFalse(tracker.away)
	}

	@Test
	fun matchStartsNeverTakeTheControlsDuringGameplay() {
		assertEquals(Action.ANNOUNCE, MatchStartPolicy.decide(ScreenKind.NONE, inWorld = true, userStarted = false))
		assertEquals(Action.ANNOUNCE, MatchStartPolicy.decide(ScreenKind.OTHER, inWorld = true, userStarted = false))
		assertEquals(Action.ANNOUNCE, MatchStartPolicy.decide(ScreenKind.OTHER, inWorld = true, userStarted = true), "an open inventory stays open")
	}

	@Test
	fun matchesThePlayerWaitsForOpenAtOnce() {
		assertEquals(Action.OPEN, MatchStartPolicy.decide(ScreenKind.MINIGAME, inWorld = true, userStarted = false))
		// `/xclipsen game join <code>` or `accept`: the chat screen closed before the answer arrived.
		assertEquals(Action.OPEN, MatchStartPolicy.decide(ScreenKind.NONE, inWorld = true, userStarted = true))
	}

	@Test
	fun withoutAWorldTheMatchOpensOnIdleMenusAndWaitsElsewhere() {
		assertEquals(Action.OPEN, MatchStartPolicy.decide(ScreenKind.IDLE_MENU, inWorld = false, userStarted = false))
		assertEquals(Action.OPEN, MatchStartPolicy.decide(ScreenKind.MINIGAME, inWorld = false, userStarted = false))
		assertEquals(Action.DEFER, MatchStartPolicy.decide(ScreenKind.OTHER, inWorld = false, userStarted = false), "connecting or loading")
		assertEquals(Action.DEFER, MatchStartPolicy.decide(ScreenKind.NONE, inWorld = false, userStarted = true))
	}

	@Test
	fun outgoingInvitesWaitForTheBackendsAnswerBeforeTheLocalSweep() {
		val expiresAt = 100_000L
		assertFalse(InviteExpiry.isExpired(expiresAt, outgoing = false, nowMillis = expiresAt - 1))
		assertTrue(InviteExpiry.isExpired(expiresAt, outgoing = false, nowMillis = expiresAt), "incoming ones cannot be accepted any more")
		assertFalse(InviteExpiry.isExpired(expiresAt, outgoing = true, nowMillis = expiresAt + 1_000L), "the backend expires in a 1 s tick")
		assertFalse(InviteExpiry.isExpired(expiresAt, outgoing = true, nowMillis = expiresAt + InviteExpiry.OUTGOING_GRACE_MILLIS - 1))
		assertTrue(InviteExpiry.isExpired(expiresAt, outgoing = true, nowMillis = expiresAt + InviteExpiry.OUTGOING_GRACE_MILLIS))
	}
}
