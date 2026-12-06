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
	fun aRematchThePlayerLeftIsAnnouncedButNeverOpened() {
		// In a world, over a minigame screen and on the title screen the player hears of it at once ...
		assertEquals(Action.ANNOUNCE, MatchStartPolicy.decide(ScreenKind.NONE, inWorld = true, userStarted = false, afterLeave = true))
		assertEquals(Action.ANNOUNCE, MatchStartPolicy.decide(ScreenKind.MINIGAME, inWorld = true, userStarted = false, afterLeave = true))
		assertEquals(Action.ANNOUNCE, MatchStartPolicy.decide(ScreenKind.MINIGAME, inWorld = false, userStarted = false, afterLeave = true))
		assertEquals(Action.ANNOUNCE, MatchStartPolicy.decide(ScreenKind.IDLE_MENU, inWorld = false, userStarted = false, afterLeave = true), "not deferred forever on the title screen")
		// ... and only a busy screen without a world (connecting, loading) waits for the world.
		assertEquals(Action.DEFER, MatchStartPolicy.decide(ScreenKind.OTHER, inWorld = false, userStarted = false, afterLeave = true))
		assertEquals(Action.DEFER, MatchStartPolicy.decide(ScreenKind.NONE, inWorld = false, userStarted = false, afterLeave = true))
	}

	@Test
	fun noticesWaitForTheNextWorldInOrder() {
		val notices = PendingNotices<String>(capacity = 8, maxAgeMillis = 300_000L)
		notices.add(1_000L) { "first" }
		notices.add(2_000L) { "second" }
		assertEquals(2, notices.size)
		assertEquals(listOf("first", "second"), notices.drain(nowMillis = 60_000L))
		assertEquals(0, notices.size, "delivered once")
		assertEquals(emptyList<String>(), notices.drain(nowMillis = 61_000L))
	}

	@Test
	fun noticesAreBoundedAndDropStaleOrIrrelevantLines() {
		val notices = PendingNotices<String>(capacity = 3, maxAgeMillis = 300_000L)
		for (index in 1..5) notices.add(index * 1_000L) { "line $index" }
		assertEquals(3, notices.size, "only the newest lines are kept")
		assertEquals(listOf("line 3", "line 4", "line 5"), notices.drain(nowMillis = 10_000L))

		var inviteStillPending = true
		notices.add(0L) { "too old" }
		notices.add(200_000L) { "invite".takeIf { inviteStillPending } }
		notices.add(250_000L) { "result" }
		inviteStillPending = false
		// The producer runs at delivery: an invite answered meanwhile is no news any more.
		assertEquals(listOf("result"), notices.drain(nowMillis = 300_001L))
	}

	@Test
	fun noticesBuildTheirTextAtDelivery() {
		val notices = PendingNotices<String>()
		var turn = "your turn"
		notices.add(0L) { "Round 2 started, $turn" }
		turn = "their turn"
		assertEquals(listOf("Round 2 started, their turn"), notices.drain(nowMillis = 1_000L))
		notices.add(0L) { "dropped with the old account" }
		notices.clear()
		assertTrue(notices.drain(nowMillis = 1_000L).isEmpty())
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
