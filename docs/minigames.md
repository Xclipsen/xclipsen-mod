# Xclipsen Minigames v2 — Design and Contracts

Shared design of the minigames in the mod (`Xclipsen/xclipsen-mod`) and the backend
(`Xclipsen/xclipsen-mod-backend`). The same file lives in both repositories as `docs/minigames.md`;
change both copies together.

## 0. Goals

- Rebuild the minigames from scratch as a real product: a custom **Minigame Hub** screen, a shared
  **match screen**, many games, play against the computer (3 difficulties) or online against players.
- The backend is the single authority for online matches. **Later, web players must be able to play
  against in-game players**: the protocol is client-agnostic (no Minecraft-specific fields required for a
  match), identities are abstract players (`kind: "minecraft" | "web"`), the rules exist as pure JS
  engines that a browser can reuse.
- Every rule set exists twice: JS (backend, authoritative) and Kotlin (mod, offline vs-computer play,
  instant UI). Parity is enforced by **conformance fixtures** generated from the JS engine and replayed
  by Kotlin tests.

## 1. Repositories and scope

- Mod: Kotlin under `de.xclipsen.ircbridge.minigame` (rules in `core/` and `games/*/logic/` are pure
  Kotlin without Minecraft imports). Backend: `src/services/minigames/` (service, routes, engines).
- The mod's `AGENTS.md` rules apply (shared UI tokens, `/xclipsen` subcommands only, no server packets,
  no blocking work on the client thread).
- Minigames work everywhere (any server, singleplayer): they are local screens plus HTTP to the backend.

## 2. Game catalogue (ids are permanent)

Versus games (2 players; vs computer + online):

| id | Name | Board | Notes |
|---|---|---|---|
| `tictactoe` | Tic-Tac-Toe | 3×3 | reference implementation (written by orchestrator) |
| `connectfour` | Connect Four | 7 columns × 6 rows | gravity |
| `ultimatettt` | Ultimate Tic-Tac-Toe | 9 boards of 3×3 | send-to-board rule |
| `reversi` | Reversi | 8×8 | auto-pass |
| `checkers` | Checkers | 8×8 English draughts | forced capture, multi-jump, kings |
| `battleship` | Battleship | 2 × 10×10 | hidden info, simultaneous setup phase |
| `dotsandboxes` | Dots and Boxes | 4×4 boxes default | extra turn on box |
| `rps` | Rock Paper Scissors | first to 3 | simultaneous, hidden choices |
| `memory` | Memory | 4×6 cards default | hidden deck, Minecraft items as faces |

Solo games (local only, best scores per account): `minesweeper`, `2048` (Kotlin package `game2048`), `snake`.

## 3. Shared engine contract

Seats are `0` and `1`. Seat `startingSeat` moves first (backend alternates it every rematch).
States are immutable values (JS: plain JSON objects, never mutate the input; Kotlin: data classes).

### 3.1 JS engine module — `src/services/minigames/games/<id>.js`

Pure: no `require` of Node built-ins, no `Date.now()`, no `Math.random()` (use the injected `rng`).
End the file with `module.exports = engine;`. Shared helpers may be required from `../canonical.js`.

```js
const engine = {
  id: 'connectfour',            // equals file name
  displayName: 'Connect Four',
  seats: 2,
  defaultTurnMs: 60_000,        // per-move clock used by the backend
  turnTimeoutMs(state) {},      // optional: per-phase override, returns ms
  normalizeOptions(raw) {},     // raw may be undefined/null → defaults. Returns {ok:true, options} | {ok:false, error}
  createState({ options, startingSeat, rng }) {},  // rng(): float in [0,1)
  actors(state) {},             // seats allowed to act now, ascending array. [] when finished.
  legalActions(state, seat) {}, // array of action objects, or null when not enumerable (then randomAction is required)
  randomAction(state, seat, rng) {}, // optional: a random VALID action (needed when legalActions may return null)
  validateAction(state, seat, action) {}, // null if valid, else error code string (see 3.4)
  applyAction(state, seat, action) {},    // new state; only called after validateAction returned null
  outcome(state) {},            // null while running, else {winnerSeat: 0|1|null, draw: bool, reason: 'win'|'draw', highlight?: any}
  view(state, seat) {},         // JSON for seat 0|1, or seat null = spectator. MUST hide information that seat may not know.
  encode(state) {},             // deterministic, lossless string of the FULL state (incl. hidden info). Identical in Kotlin.
};
```

### 3.2 Kotlin rules — `de.xclipsen.ircbridge.minigame.core` (pure, no `net.minecraft` / `com.mojang` / fabric imports; Gson allowed)

Files already written by the orchestrator: `core/GameRules.kt` (interfaces below), `core/CanonicalJson.kt`,
`core/GameSearch.kt` (alpha-beta helper). Do not change existing signatures; additions are fine.

```kotlin
interface GameRules<S : Any, A : Any> {
    val id: String
    fun normalizeOptions(raw: JsonObject?): JsonObject?          // null = invalid
    fun initialState(options: JsonObject, startingSeat: Int, random: Random): S
    fun actors(state: S): List<Int>
    fun legalActions(state: S, seat: Int): List<A>?              // null = not enumerable
    fun randomAction(state: S, seat: Int, random: Random): A? = legalActions(state, seat)?.randomOrNull(random)
    fun validate(state: S, seat: Int, action: A): String?        // null = ok, else error code
    fun apply(state: S, seat: Int, action: A): S
    fun outcome(state: S): GameOutcome?
    fun view(state: S, seat: Int?): JsonObject                   // byte-for-byte same JSON semantics as JS view()
    fun encode(state: S): String
    fun decode(encoded: String): S
    fun actionToJson(action: A): JsonObject
    fun actionFromJson(json: JsonObject): A?                     // null = malformed
}
interface GameAi<S : Any, A : Any> {
    /** Must return a legal action. Runs on the AI worker thread; respect [budget]. Must only use information visible to [seat]. */
    fun chooseAction(state: S, seat: Int, difficulty: Difficulty, random: Random, budget: AiBudget): A
}
enum class Difficulty { EASY, NORMAL, HARD }
```

`GameOutcome(winnerSeat: Int?, draw: Boolean, reason: String, highlight: JsonElement?)`.

### 3.3 Actions and views

- Actions are small JSON objects. Keys exactly as specified per game in §5. Unknown keys → invalid.
- Views are JSON objects. Common keys every view must contain: `"turn"` (seat whose turn it is, or null when
  simultaneous/finished), plus game keys from §5. Views must be cheap to parse.
- Canonical JSON (`canonicalJson` / `CanonicalJson.stringify`): object keys sorted by UTF-16 code unit
  order, no whitespace, integers without decimal point. Used to compare actions and views across languages.
  Therefore: **only integers, booleans, strings, null, arrays and objects in actions/views/highlight —
  no floats.**

### 3.4 Error codes (validateAction)

Checked in this order: `game_over` (outcome != null) → `not_your_turn` (seat not in actors) →
`invalid_action` (malformed shape/types/out of range) → `illegal_move` (well-formed but against the rules) →
other game-specific codes after that. A game may report a more specific code instead of `not_your_turn` for a
seat that cannot act, before the action is parsed: RPS answers `already_chosen` for a seat that already chose
this round, even for a malformed action (Kotlin: `GameRules.inactiveSeatError`). Conformance compares validity
and every code except `invalid_action` / `illegal_move`.

### 3.5 Conformance fixtures

- Generator: `node scripts/generate-minigame-fixtures.js [gameId...]` (backend repo) writes
  `test/fixtures/minigames/<id>.json`: seeded random playouts (mulberry32) incl. some invalid actions.
- The mod copy lives in `src/test/resources/minigames/conformance/<id>.json` (copy it after regenerating).
- Kotlin test `src/test/kotlin/de/xclipsen/ircbridge/minigame/games/<pkg>/<Name>ConformanceTest.kt` calls
  `ConformanceSupport.replay(rules, "<id>")` which decodes `initial`, replays every step and asserts
  actors, legal action sets (canonical), validity, encode(), outcome and both views.

## 4. Online protocol (backend authoritative) — base path `/api/minigames/v2`

Verified against both implementations (contract check 2026-12-06). The recorded transcript (§4.9) is the
executable form of this section: if the two disagree, the transcript wins and this text gets fixed.

All bodies JSON. Errors: HTTP 4xx/5xx with `{code, error}` (English, human readable, short) plus optional extras
(§4.6). Unknown body keys or query parameters → 400 `invalid_request`; invalid JSON → 400 `invalid_json`;
bodies over 16 KB → 413 `payload_too_large`. `action` and `options` objects deeper than 16 levels or with more
than 1000 values → 400 `invalid_request`.
The old v1 routes (`/api/minigames/register`, `/tictactoe/move`, ...) and `src/services/minigames.js` are removed.

### 4.1 Auth and identifiers
- `POST /session` — `Authorization: Bearer <mod credential>` (existing `authenticateModCredential`). The mod gets
  its credential without Discord through the Minecraft session login (`POST /api/auth/minecraft/challenge`, join
  `joinId` = vanilla signed hex digest of SHA-1(`"xclipsen-mod-backend/session-login/v1:" + serverId + ":" + nonce`)
  with its own random 32-hex `nonce` at Mojang's session server, never the `serverId` itself, then
  `POST /api/auth/minecraft/verify` with `{serverId, nonce, username}`; see README) or, as before, from a Discord
  bot link code (`/api/link/complete`). Both kinds open sessions the same way.
  Body exactly `{client: "mod", clientVersion: "1.1.0"}` (`client` `^[a-z][a-z0-9_-]{0,15}$`, `clientVersion`
  `^[A-Za-z0-9._+-]{1,32}$`). Response: `{sessionToken, player: {id, name, kind, acceptInvites}, cursor, snapshot}`.
  A new session for the same player replaces the old one (old token → 401 `invalid_session`) and starts a fresh
  event mailbox at `cursor`. Bad credential → 401 `unauthorized`.
- Every other route except `/games`: `Authorization: Bearer <sessionToken>` (opaque, 20–256 `[A-Za-z0-9_-]`).
  Missing token → 401 `unauthorized`; unknown/replaced/expired token → 401 `invalid_session` → the client opens a
  new session (players offline for 10 min without an active match are dropped).
- A Minecraft session stays bound to the mod credential that opened it: once the credential expires the token is
  `invalid_session` at once; once it is revoked or its link removed the session ends within 60 s (re-checked on use
  and every tick, also while only a long poll is open). Ending it resigns an ACTIVE match and starts the normal
  offline handling; the client's next `/session` then gets 401 `unauthorized` and the mod signs in again. A bot
  unlink or `remove-username` revokes link-code credentials. Session-login credentials do not depend on Discord;
  a later session login revokes them (never deletes them, so they keep their plain 401): a sixth active one for the
  account (the oldest goes), a login under another name (rename), the same name proven by another account, or
  `revokeOthers: true` from a manual `/xclipsen login` (also revokes the account's link-code credentials).
- Web later: `POST /guest-session {name, client?, clientVersion?}` only when env `MINIGAMES_WEB_GUESTS=true`
  (kind `web`, id `web:<uuid>`, display name must be 3-16 `[A-Za-z0-9_]` and is shown with a `web` badge; CORS
  allowlist env `MINIGAMES_WEB_ORIGINS`). Disabled by default (404). Names of Minecraft players are reserved
  (known to the service, in the stats or linked) → 409 `name_taken`; a plain name in `/invites` never reaches a
  guest while a Minecraft player of that name is known (guests stay reachable by their `web:` id), and `/stats`
  prefers the Minecraft player.
- Ids: Minecraft player id = dashed lowercase UUID, web guest `web:<uuid>`; `matchId`, `inviteId` = UUIDs;
  `requestId` `^[A-Za-z0-9_-]{8,128}$` (chosen by the client); lobby `code` 6 chars from
  `ABCDEFGHJKMNPQRSTUVWXYZ23456789`, accepted case-insensitively. Event ids and cursors are integers.

### 4.2 Routes
| Method | Path | Body / query | Result |
|---|---|---|---|
| GET | `/games` (no auth) | — | `{games:[{id, displayName, seats, defaultTurnMs}]}` |
| GET | `/events` | `?after=<cursor>&wait=<0..25>` | long poll, see §4.5 |
| GET | `/snapshot` | — | `{player, match, invites:{incoming,outgoing}, lobby, serverTime}` |
| POST | `/presence` | `{acceptInvites: bool}` | `{player}` (the mod does not use it: it disconnects instead) |
| POST | `/disconnect` | `{}` | `{ok:true}` (grace period starts) |
| POST | `/invites` | `{target, gameId, options?}` | `{invite}`; `target` = name (case-insensitive) or player id |
| POST | `/invites/respond` | `{inviteId, accept}` | `{invite}`; on accept also `match` (rendered for the responder) |
| POST | `/invites/cancel` | `{inviteId}` | `{invite}` |
| POST | `/lobbies` | `{gameId, options?}` | `{lobby}` (TTL 10 min, one per player: a new lobby closes the previous one) |
| POST | `/lobbies/join` | `{code}` | `{match}` |
| POST | `/lobbies/close` | `{code}` | `{lobby}` |
| POST | `/matches/action` | `{matchId, requestId, expectedRevision, action}` | `{match}`; idempotent per requestId (§4.4) |
| POST | `/matches/resign` | `{matchId}` | `{match}` (opponent wins, reason `resign`) |
| POST | `/matches/rematch` | `{matchId}` | `{match}`: the first vote returns the old match with the vote; the second vote returns the NEW match (`rematch.started`) |
| POST | `/matches/close` | `{matchId}` | `{ok:true}` player left the match screen; an ACTIVE match is resigned first; opponent gets `match.closed`; rematch no longer possible. A close for the previous round of the player's current rematch (sent before the player heard of it) cancels that round instead (§4.7) |
| GET | `/stats` | `?player=<name>` (default self) | `{player:{id,name}, games:{<id>:{wins,losses,draws,rating,streak,bestStreak,played}}}` |
| GET | `/leaderboard` | `?gameId=<id>` | `{gameId, entries:[{name, rating, wins, losses, draws}]}` top 10, min 3 games |

The mod always sends `options` (`{}` by default) and builds every body in `minigame/client/MinigameRequests.kt`.

### 4.3 JSON objects
Match (always rendered for the receiving seat):
```json
{ "matchId": "uuid", "gameId": "connectfour", "revision": 7, "status": "ACTIVE|FINISHED|CANCELLED",
  "round": 1, "options": {}, "yourSeat": 0,
  "players": [{"id":"…","name":"Steve","kind":"minecraft","online":true}, {…}],
  "actors": [1], "turnDeadline": 1765000000000, "turnMs": 60000, "serverTime": 1765000000000,
  "state": { …engine view for yourSeat… },
  "result": null | {"winnerSeat":0,"draw":false,"reason":"win|draw|resign|timeout|disconnect|left|error","highlight":…,"rated":true},
  "rematchVotes": [0], "closedSeats": [1],
  "lastAction": null | {"seat":0,"action":{…},"requestId":"…"} }
```
- `actors` is `[]`, `turnDeadline` and `turnMs` are `null` unless ACTIVE. `turnMs` = full length of the running
  turn clock (UI: remaining fraction = `(turnDeadline - serverNow) / turnMs`).
- `state` is `null` only for a match CANCELLED with reason `error` (an engine failure); clients keep their last view.
- `result.reason`: `win`/`draw` from the engine, `resign`, `timeout`, `disconnect`; `error` and `left` only with
  CANCELLED (`left`: a seat left the previous round just as the rematch started, §4.7). If both seats are away (both have a running reconnect grace) when a grace or the turn clock runs out → CANCELLED,
  reason `disconnect`, `winnerSeat:null, draw:false`.
- `result.rated`: whether the match counted for stats and Elo (rules in §4.7); always `false` for CANCELLED. An
  unrated FINISHED match still shows its winner.
- `rematchVotes`, `closedSeats`: sorted seats. `closedSeats` = seats that left the match screen (after a resync
  the client derives "opponent left" from it).
- `lastAction`: own action always with `requestId`. The opponent's action is shown only when both seats' views are
  identical after it; otherwise `{seat, action:null, requestId:null}` (hidden information never leaks).
Invite: `{inviteId, gameId, options, from:{id,name,kind}, to:{id,name,kind}, createdAt, expiresAt, status}`,
status `PENDING|ACCEPTED|DENIED|EXPIRED|CANCELLED`.
Lobby: `{code, gameId, options, host:{id,name,kind}, createdAt, expiresAt, status, matchId}`,
status `OPEN|STARTED|CLOSED|EXPIRED`, `matchId` set when STARTED.

### 4.4 Revisions and actions
- `revision` starts at 1 and increases by 1 on every applied action, on the end of the match and on every
  rematch vote; never on presence changes or `close`. Clients drop match JSON with a lower revision than they have.
- `expectedRevision` must equal the current revision, except in simultaneous phases: an older revision is still
  accepted when every change since then was the other seat's action while this seat could act throughout.
- Validation order: `game_over` → `revision_mismatch` → engine codes (`not_your_turn`, `invalid_action`,
  `illegal_move`, game specific). Rejections: HTTP 409 (400 for `invalid_action`) `{code, error, match}` plus an
  `action.rejected` event to the acting player. 429 `rate_limited`, 500 `engine_error` (the match is cancelled).
- Same `requestId` + same seat + same `{expectedRevision, action}` → the cached answer again with
  `duplicate:true` (also a cached rejection); a different payload → 409 `request_conflict`. The client retries
  transport errors and 5xx with the same requestId (max 3 attempts).

### 4.5 Events
- `GET /events?after=<cursor>&wait=<0..25>` → `{events:[{id,type,data,at}], cursor, serverTime}`; answers at once
  when events exist, else after `wait` s (the mod uses `wait=25`, HTTP timeout 35 s; nginx allows 30 s).
- Cursors are one global integer sequence. Events stay in the player's mailbox after delivery (re-reading with the
  same cursor returns them again) until 5 min old or beyond the newest 200. A batch holds at most 100 events
  (then `cursor` = last delivered id and the client polls again at once).
- `after` older than the retention (or ahead of the server) → `{resync:true, snapshot, cursor, events:[], serverTime}`:
  the snapshot replaces all online state.
- Types (`type` → `data`): `invite.received {invite}`, `invite.updated {invite}` (ACCEPTED, DENIED, EXPIRED,
  CANCELLED; sent to both sides), `match.started {match}`, `match.updated {match}`, `match.ended {match}`,
  `match.closed {matchId, seat, reason?}` (`reason:"expired"` when the 10-min retention dropped the finished
  match while both seats still had it open; `seat` is then the other seat), `action.rejected {matchId, requestId, code, error, match}`,
  `presence.changed {matchId, seat, online, reconnectDeadline}` (only to the other seat; also for a finished match
  still on screen, then `reconnectDeadline:null`), `lobby.updated {lobby}` (to the host, when it leaves OPEN),
  `rematch.started {previousMatchId, match}`.
- Order guarantees: accepting an invite → `invite.updated` (ACCEPTED) then `match.started` to both; a rematch
  sends only `rematch.started` (no `match.started`); both seats get `match.updated`/`match.ended` for every
  change, so the mover also sees its own move echoed. Starting any match cancels all other pending invites of
  both players and closes their lobbies; it also closes their previous finished match (`match.closed` to the
  old opponent).

### 4.6 Error codes (`code`)
- Sessions: `unauthorized`, `invalid_session` (401).
- Invites: `target_offline`, `target_busy`, `target_not_accepting`, `cannot_invite_self` (400), `invite_pending`,
  `invite_not_found` (404), `invite_not_pending` (409, body also has `invite`; `target_offline`/`target_busy` on
  respond too, after resolving the invite).
- Lobbies: `lobby_not_found` (404), `lobby_closed`, `own_lobby`. Matches: `already_in_match`, `match_not_found` (404),
  `rematch_unavailable`, `opponent_offline`, plus the action codes of §4.4.
- Games/stats: `unknown_game` (404), `invalid_options` (400), `player_not_found` (404).
- Shape: `invalid_request`, `invalid_json`, `payload_too_large`, `not_found`, `method_not_allowed`, `rate_limited`
  (429), `internal_error` (500). Guests: `name_taken`, `guests_full` (503), `origin_not_allowed` (403).

### 4.7 Rules of the service
- One active match per player; one open lobby per player; invite TTL 60 s; max one pending invite per
  sender→target; invites only to online players with `acceptInvites=true` who are not in a match.
  Cross-server play is allowed (the old same-server restriction is dropped).
- Seats: inviter / lobby host is seat 0. The first starting seat is random; every rematch flips it and `round`+1.
- Rematch vs. leaving: a close that reaches the backend before the second vote makes that vote fail
  (`rematch_unavailable`). When the second vote wins the race instead, the leaving player's close arrives for the
  previous round while the new one already runs: unless that player already acted in it, the new round is
  CANCELLED (reason `left`, unrated): both seats get `match.ended`, the remaining seat also `match.closed` with
  the leaver's seat, and the leaver's `/snapshot` shows no match. The same holds for a player who voted second and
  left before the answer arrived.
- Turn clock: `turnMs = engine.turnTimeoutMs?.(state) ?? engine.defaultTurnMs`, `turnDeadline = now + turnMs` after
  every state change; the backend `tick()` (1 s interval) ends the match when it passes: the seat(s) in `actors`
  lose with reason `timeout` (both missing in a simultaneous phase → draw, reason `timeout`). If both seats are
  away at that moment, the match is CANCELLED instead (see presence).
- Presence: every authenticated request except `/disconnect` is a heartbeat, and a pending long poll keeps the
  player online; offline after 40 s without one, or at once after `/disconnect`. Going offline: incoming invites
  → EXPIRED, outgoing → CANCELLED, the open lobby → CLOSED, and during an ACTIVE match `presence.changed` to the
  opponent; after 45 s grace the absent seat loses (reason `disconnect`). A seat only counts as away after the 40 s
  presence timeout; when both seats are away and any grace or the turn clock runs out, the match is CANCELLED
  (reason `disconnect`, unrated).
- Rate limits are keyed on identity first (index.js `DEFAULT_RATE_LIMITS`, 60 s windows, plus the service's
  per-player buckets): every session-token request 600/min per player; `/session` 20/min per account plus 600/min
  over all accounts; actions 20/3 s, invites 5/30 s, lobbies (create + join) 5/60 s, rematch votes 5/30 s per
  player. Per client IP only: `/games` 600/min, `/guest-session` 20/min, and junk bearers (missing, malformed, or a
  mod credential the backend never issued) 60/min, after which their 401 becomes 429. A credential the backend
  issued always gets an answer of its own: a valid one never depends on an IP bucket, and a revoked, expired or
  unlinked one always gets its plain 401 `unauthorized` (never counted, never 429), so the mod learns that it is
  unlinked even while junk floods the shared proxy address; guesses are unknown credentials and stay limited.
  Only session-login credentials are ever forgotten: a day after they expire, or beyond the 10 newest revoked
  ones of an account; after that they count as unknown.
  An unknown session token is always 401 `invalid_session` and deliberately not rate limited: tokens are 192
  random bits (guessing is hopeless), a miss costs one map lookup, the only legitimate burst (every client at
  once after a backend restart, all behind one proxy address) would trip any per-IP bucket, and the follow-up
  `/session` is limited per account and globally.
- Client IP: the socket peer, unless the peer is listed in env `TRUSTED_PROXY_ADDRESSES` (comma separated IPs or
  CIDR ranges, default empty); then nginx's `X-Real-IP` (else the last `X-Forwarded-For` hop) is used. This also
  applies to the older link routes. Production: nginx (`api.xclipsen.de`, `bot.xclipsen.de`) sets
  `X-Real-IP $remote_addr` and proxies to `127.0.0.1:8765`, which reaches the container through docker-proxy, so
  every request arrives from the compose network gateway (`xclipsen-mod-backend_default`, 172.30.0.1 as of
  2026-12-06). Since 2026-12-06 the backend's `docker-compose.yml` (main) publishes the port only as
  `127.0.0.1:8765:8765`, so nothing reaches the container except through that gateway, and sets
  `TRUSTED_PROXY_ADDRESSES=172.16.0.0/12,192.168.0.0/16` (every Docker address pool on the host, so a recreated
  network keeps working). Never trust these ranges while the port is published on all interfaces: direct clients
  could then spoof the header.
- Stats are persisted in the store (state file, atomic writes): per player and game wins, losses, draws,
  Elo rating (start 1000, K 32), streak, bestStreak, played, lastPlayedAt, and the last known name.
  A FINISHED match (never a CANCELLED one) is rated unless, checked in this order: a seat is a web guest; it ended by
  `resign`, `timeout` or `disconnect` before each seat made at least one accepted action (an aborted game);
  both Minecraft accounts are linked to the same Discord user; or the same two players already have 10 rated
  games in the last 24 h (kept in memory, so a restart resets it). Unrated matches are not stored at all and show
  `result.rated:false`. A draw resets the streak.
- Everything else is in memory (a backend restart drops matches; clients resync via 401 → new session).
  Finished matches are dropped 10 min after the end or once both seats closed them; if neither seat had closed it,
  both get `match.closed` with `reason:"expired"` (so a pending rematch offer ends). A seat whose opponent already
  closed it got that `match.closed` back then and hears nothing more (its "opponent left" stays).
- Inject `now()` and `rng()` into the service so tests can control time.

### 4.8 Mod client behaviour (contract side)
- `MinigameNetwork`: one long-poll thread (`wait=25`), requests on a bounded single-thread executor; 401 →
  new session and one retry; credential rejected (only `401 unauthorized` on `/session`; other statuses back
  off and retry) → `NOT_LINKED`; exponential backoff 1 s → 30 s. The first poll after a new session or a
  failure uses `wait=0`, so ONLINE is shown as soon as the backend answered.
- `OnlineMatch`: optimistic pending action confirmed when `lastAction.requestId` matches or the response arrives;
  rejection rolls back and shows `error`; equal revisions are applied (presence), lower ones ignored.
  `match.closed` with `reason:"expired"` (or a 404 on a rematch vote) ends the rematch offer as "expired", not as
  "opponent left".
- A credential rejection (`NOT_LINKED`) during an ACTIVE match ends it locally: the backend ends such a session and
  resigns its match (§4.1), and polling stops, so no further event would reach the client.
- `MinigameController`: a `lobby.updated` for an older lobby never clears the current one; matches the player
  closed locally are never reopened by late events. A rematch the opponent accepted just as the player left is
  followed but held back for 3 s (`MatchStartPolicy.LEAVE_RACE_GRACE_MILLIS`): the backend cancels that round with
  reason `left` (§4.7), so the client drops it quietly (a screen that already shows it shows "Match cancelled")
  and tells the player once; a round that still runs after the hold is announced, never opened. Any other backend
  cancellation is reported like a finished match. A credential rejection also drops invites and the lobby; a
  snapshot whose match is not the client's ends the client's one (a running one is cancelled locally, a finished
  one can no longer be rematched).
- `result.rated` (missing → `true`) is kept on the match result: a FINISHED online match with `rated:false` shows a
  muted "Unrated" note after its result line (CANCELLED needs none; games against the computer have none). The
  hub's online stats line and `/xclipsen game stats` count rated matches only ("no rated matches yet"). A match the
  backend cancelled names the reason after "Match cancelled" instead ("<opponent> left" for the remaining seat of a
  `left` round, "Both players were away" for `disconnect`).

### 4.9 Protocol transcript (drift guard)
- Backend: `node scripts/generate-minigame-protocol-samples.js` plays a scripted session (invites, a full
  Tic-Tac-Toe game, rejections, duplicate/conflicting requestIds, rematch, presence, timeout, lobby, resign,
  stats, leaderboard, resync, errors) over real HTTP against the real service with a fake clock and writes
  `test/fixtures/minigames/protocol/transcript.json` (random ids replaced by stable placeholders).
  `scripts/generate-minigame-protocol-samples.test.js` fails when the service output differs from the file.
- Mod: the copy in `src/test/resources/minigames/protocol/transcript.json` is replayed by
  `minigame/client/ProtocolTranscriptTest.kt`: request bodies equal `MinigameRequests`, every response/event
  parses, key sets equal §4.3/§4.5 exactly, and `OnlineMatch` follows both players to the backend's final state.
- Any wire change: update this section, regenerate, copy the file to the mod, adjust the key lists in the test.

## 5. Per-game specification

Board coordinates: index = `row * width + col`, row 0 at the top. Seats map to players as listed.

### tictactoe (reference, done)
- options `{}`; action `{"cell": 0..8}`; view `{"turn", "board": ["", "X", "O", …9], "marks": ["X","O"]}`
  where `marks[seat]` is that seat's symbol; starting seat plays X. highlight = winning line `[a,b,c]`.
- AI: EASY random with 40 % chance to take a win/block; NORMAL heuristic (win, block, centre, corner);
  HARD perfect minimax.

### connectfour
- options `{}`; 7 cols × 6 rows; action `{"column": 0..6}`; view
  `{"turn", "width":7, "height":6, "board":[42 ints: -1 empty, 0/1 seat], "lastMove": index|null}`.
  Win: 4 in a row (h/v/diag), highlight = the 4+ winning indices (all cells of every winning line, sorted).
  Draw when full. AI: alpha-beta with centre-weighted heuristic, depth EASY 2 (+30 % random), NORMAL 5, HARD 8+
  (iterative deepening within budget).

### ultimatettt
- options `{}`; action `{"board": 0..8, "cell": 0..8}`; view
  `{"turn", "cells":[81 ints -1/0/1, index = board*9+cell], "boards":[9 ints: -1 open, 0/1 won, 2 drawn],
  "activeBoard": 0..8|null (null = free choice)}`.
  Next board = previous cell, unless that board is decided (won/drawn) → free. Global win = 3 won boards in a
  line; drawn boards count for nobody; draw when no move possible. highlight = winning board triple.
  AI: EASY random-ish, NORMAL alpha-beta depth 3, HARD MCTS or deeper alpha-beta within budget.

### reversi
- options `{}`; 8×8, disc colour = seat. Start: indices 27 and 36 → seat 1, 28 and 35 → seat 0. The
  starting seat moves first (whatever its colour).
  action `{"cell": 0..63}`. There is no pass action: passes are automatic — after a move, if the
  opponent has no legal move the same seat moves again; if nobody can move the game ends.
  view `{"turn", "board":[64 ints -1/0/1], "counts":[n0,n1], "legal":[cells for turn seat], "lastMove", "flipped":[cells flipped by last move]}`.
  Win by more discs; equal → draw. AI: EASY greedy-random, NORMAL positional weights depth 3, HARD alpha-beta
  depth 5-6 with mobility + corners.

### checkers (English draughts)
- options `{}`; 8×8, playable dark squares where (row+col) odd; seat 0 starts at the bottom (rows 5-7) and
  moves up; seat 1 rows 0-2 moving down. Men move diagonally forward, kings both ways, single step.
  Captures mandatory; multi-jump must be completed in the same action; a man reaching the far row is crowned
  and the move ends. action `{"path":[from, to, to2, …]}` (indices). Draw after 40 consecutive plies without
  capture or promotion, or by threefold repetition is NOT required (keep it simple: only the 40-ply rule).
  Loss when the side to move has no legal move.
  view `{"turn", "board":[64 ints: -1 empty, 0 man seat0, 1 man seat1, 2 king seat0, 3 king seat1],
  "legal":[paths for turn seat], "lastPath":[…]|null, "quietPlies": n}`.
  AI: alpha-beta (EASY depth 1 + randomness, NORMAL 4, HARD 7+ within budget), material + advancement.

### battleship (hidden information)
- options `{}`; 10×10 per seat; fleet lengths `[5,4,3,3,2]`.
- Phase `setup` (actors [0,1], simultaneous, 120 s): action
  `{"type":"place","ships":[{"x":0..9,"y":0..9,"length":5,"horizontal":true}, …]}` — exactly the fleet
  (order irrelevant), inside the board, no overlap (touching allowed). When both placed → phase `battle`,
  startingSeat fires first.
- Phase `battle`: action `{"type":"fire","x":0..9,"y":0..9}`; a hit (or sink) lets the same seat fire again,
  a miss passes the turn. All ships sunk → that seat loses. Cell already shot → `illegal_move`.
- view for seat s: `{"turn", "phase":"setup|battle", "ready":[bool,bool], "fleet":[5,4,3,3,2],
  "own": {"ships":[…own ship objects + "sunk"], "shots":[[x,y,hit],…] by opponent},
  "enemy": {"shots":[[x,y,hit],…] by s, "sunk":[ship objects of sunk enemy ships]},
  "lastShot": {"seat", "x", "y", "hit", "sunk": bool}|null}`. Never leak un-sunk enemy ship positions.
  Spectator view (seat null): no ship positions except sunk ones.
- legalActions: null in setup (use randomAction = random valid fleet), list of unshot cells in battle.
- AI: placement random (HARD avoids adjacency/edges bias); firing EASY random, NORMAL hunt/target,
  HARD probability density. AI must only use its own view.

### dotsandboxes
- options `{"size": 3|4|5}` (boxes per side, default 4). Lines: horizontal lines `h` count `(size+1)*size`,
  vertical `v` count `size*(size+1)`. action `{"line": index}` over the concatenated list
  (`0 … H-1` horizontal row-major, `H … H+V-1` vertical row-major). Completing ≥1 box gives another turn.
  view `{"turn", "size", "lines":[ints -1 or seat that drew it], "boxes":[ints -1/0/1], "scores":[a,b], "lastLine"}`.
  Game ends when all lines drawn; more boxes wins, equal → draw.
  AI: EASY takes boxes else random; NORMAL avoids giving the 3rd side; HARD chain-aware (double-dealing
  endgame) within budget.

### rps (Rock Paper Scissors, simultaneous)
- options `{"winsNeeded": 2|3|4}` default 3. actors = both seats that have not chosen this round.
  action `{"choice":"rock"|"paper"|"scissors"}`; second choice in a round → `already_chosen`.
  When both chose the round resolves (tie = no point). view `{"turn": null, "round": n, "scores":[a,b],
  "chosen":[bool,bool], "yourChoice": string|null (only own, pending), "history":[{"choices":[c0,c1],"winner":0|1|null}], "winsNeeded"}`.
  Never reveal the opponent's pending choice. defaultTurnMs 30 000. AI: EASY random, NORMAL frequency
  counter, HARD 2nd-order Markov on the opponent's history mixed with randomness.

### memory (hidden information)
- options `{"pairs": 8|12|18}` default 12 → grid 4×4 / 4×6 / 6×6 (cols × rows: 4×4, 6×4, 6×6). Deck: values
  `0..pairs-1` twice, shuffled with rng. A turn = flip one card `{"card": index}`, then a second. Pair →
  stays face-up, point, same seat continues. No pair → both stay visible as `revealed` until the next flip
  (by the other seat), then turn face-down. Ends when all matched; more pairs wins.
  view `{"turn", "cols", "rows", "cards":[ints: -1 face-down, else value if matched or currently revealed],
  "matchedBy":[ints -1/0/1], "revealed":[indices currently face-up but unmatched], "scores":[a,b], "lastPair": {...}|null}`.
  Kotlin maps values to Minecraft item icons (UI only). AI: memory of seen cards with forgetting
  (EASY forgets fast, HARD perfect memory) — only cards it has seen.

### Solo games (Kotlin only, `games/<pkg>/logic` pure + UI)
- minesweeper: Beginner 9×9/10, Intermediate 16×16/40 (scroll/zoom if needed); first click safe; chord click;
  right click flag; timer; best times per difficulty.
- 2048: 4×4, arrow keys/WASD, score, undo once, best score.
- snake: grid 20×15, arrow keys/WASD, speed increases, wraps no (walls kill), best score; uses client ticks.

## 6. Mod client architecture (Kotlin, package `de.xclipsen.ircbridge.minigame`)

```
minigame/
  core/                         pure: GameRules, GameAi, Difficulty, AiBudget, GameOutcome, CanonicalJson, GameSearch
  games/<pkg>/logic/            pure rules + AI per game (+ solo logic)
  games/<pkg>/                  MC: <Name>Board.kt (BoardView) + <Name>Game.kt (definition)
  client/                       MinigameController, MinigameNetwork (long poll), LocalMatch, OnlineMatch, stats
  ui/                           MinigameHubScreen, MinigameInvitesScreen, MatchScreen, SoloGameScreen, BoardPainter,
                                MatchPlayerBar, MinigameUi helpers, InviteToast, MinigameMatchHudElement
```
Old files `MinigameController.kt`, `MinigameModels.kt`, `MinigameNetworkClient.kt`, `MinigameScreens.kt`,
`TicTacToe.kt` are deleted. `ChestLikeScreen.kt` went with the Dailies' move to the Nebula sub-screen base (2026-12-08).

Client contracts (MC side, in `minigame/client/MatchApi.kt`):
```kotlin
enum class MatchMode { COMPUTER, ONLINE }
data class MatchPlayer(val name: String, val kind: String, val online: Boolean)
data class MatchSnapshot(
    val gameId: String, val mode: MatchMode, val revision: Long, val status: MatchStatus /* ACTIVE, FINISHED, CANCELLED */,
    val mySeat: Int, val players: List<MatchPlayer>, val view: JsonObject, val actors: List<Int>,
    val canAct: Boolean,             // mySeat in actors && status ACTIVE && no pending action
    val pendingAction: JsonObject?,  // optimistic, not yet confirmed (online)
    val result: MatchResult?,        // winnerSeat, draw, reason, highlight
    val turnDeadlineMillis: Long?,   // local clock (server time corrected)
    val turnDurationMillis: Long?,   // full length of that turn (online, from `turnMs`), for the clock bar
    val lastAction: JsonObject?, val lastActionSeat: Int?, val round: Int,
    val rematchVotes: List<Int>, val difficulty: Difficulty?, val opponentLeft: Boolean,
)
interface MatchHandle {
    val snapshot: MatchSnapshot
    fun submit(action: JsonObject)
    fun resign()
    fun rematch()
    fun close()          // leave finished match / back to hub
}
interface BoardView {
    fun layout(left: Int, top: Int, width: Int, height: Int)
    fun render(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, mouseX: Int, mouseY: Int, partialTick: Float)
    /** Returns an action to submit, or null. Must not submit itself. */
    fun mouseClicked(mouseX: Double, mouseY: Double, button: Int, snapshot: MatchSnapshot): JsonObject?
    fun keyPressed(keyCode: Int, snapshot: MatchSnapshot): JsonObject? = null
    fun hint(snapshot: MatchSnapshot): String? = null   // e.g. "Select a piece"
    fun onSnapshotChanged(previous: MatchSnapshot?, current: MatchSnapshot) {}  // start animations
}
interface MinigameDefinition { id, displayName, tagline, rules: List<String>, icon(): ItemStack, accent: Int, solo: Boolean }
interface VersusGameDefinition<S : Any, A : Any> : MinigameDefinition {
    val rules: GameRules<S, A>; val ai: GameAi<S, A>
    fun createBoard(): BoardView
    fun seatLabel(seat: Int): String         // "X"/"O", "Red"/"Yellow", …
    fun seatColor(seat: Int): Int            // ARGB, named constant in the game file
    fun defaultOptions(): JsonObject = JsonObject()
    fun optionChoices(): List<OptionChoice> = emptyList()   // e.g. board size chips in the hub
}
interface SoloGameDefinition : MinigameDefinition { fun createScreen(parent: Screen?, controller: MinigameController): Screen }
object MinigameCatalog { val all: List<MinigameDefinition> }   // registration order = hub order
```

- `LocalMatch`: runs `GameRules` + `GameAi` on a single daemon worker thread `xclipsen-minigame-ai`
  (bounded queue; AI time budget EASY 150 ms, NORMAL 400 ms, HARD 1200 ms; min visible "thinking" delay
  350 ms); results applied on the client thread via `Minecraft.getInstance().execute`.
- `OnlineMatch`: optimistic pending action (rendered by the board as a ghost), confirmed by revision;
  rejection rolls back and shows the reason.
- `MinigameNetwork`: long-poll loop (`wait=25`, HTTP timeout 35 s) on its own daemon thread; requests on a
  bounded single-thread executor; connection generation counter invalidates stale callbacks; exponential
  backoff 1 s → 30 s; 401 → new session. Never on the client thread. Shut down on client stop. Presence
  does not depend on the Minecraft server (server switches keep the session), but the client goes offline
  (`/disconnect`) once no world has been loaded for 10 s while no minigame screen is open and no online match
  runs (`AwayTracker`): the backend then closes the lobby and ends pending invites, so nobody can start a match
  the player cannot see. It starts offline and connects when a world is loaded. Turning online play off during
  a running match marks it cancelled locally and tells the player (the backend forfeits it after its grace).
- Connection states shown in the hub: `NOT_LINKED` (no mod credential yet; the mod signs in through the Minecraft
  session login by itself, `/xclipsen login` retries and signs the account's other installations out),
  `CONNECTING`, `ONLINE`, `OFFLINE` (backend unreachable, retrying), `DISABLED`.
- Config (shared, `BridgeConfig`, full ClickGUI integration as a module "Minigames" in category SOCIAL, whose
  settings also open the hub):
  `minigamesOnline` (bool, default true: register online + accept invites), `minigameInviteToasts`
  (default true), `minigameSounds` (default true). Account-scoped progress (`players/<uuid>.json`, add to
  `ACCOUNT_FIELDS`): `minigameProgress` = per game local results vs computer per difficulty, solo best
  scores, recent opponents (max 8 names).
- Commands (Brigadier, under `/xclipsen game`): `game` (hub or current match), `game <gameId>` (hub with game
  selected), `game invite <player> <gameId>`, `game accept <inviteId>`, `game deny <inviteId>`,
  `game join <code>`, `game leave [confirm]` (resign; an online match first warns and needs `confirm`), `game stats [player]`; plus `/xclipsen dev minigame status`.
- HUD element id `minigame_match` (plain text with shadow): "Connect Four vs Steve — your turn 0:42" while
  an online match is active and the match screen is closed; sample text for the HUD editor.
- Invite notification: chat line with clickable `[Accept]` `[Deny]` and (if enabled) a toast.
- Match start (`MatchStartPolicy`): the match screen opens by itself only over a minigame screen, right after the
  player joined a lobby or accepted an invite, or over the title screen / server list without a world. During
  gameplay a match (or a rematch round) is announced instead: chat line with `[Open]`, sound and toast. A rematch
  round the player left just before it started is announced wherever they are (the title screen too), never opened.
- Chat lines produced while no world is loaded (there is no chat then) wait for the next world: at most 8, dropped
  after 5 min or once they no longer apply (an answered invite, a match that is over or already on screen).

## 7. Testing

- Kotlin unit tests in `src/test/kotlin/de/xclipsen/ircbridge/minigame/...` (JUnit 5 + kotlin-test,
  `./gradlew test` added to the mod build — test deps only). Pure logic tests must not touch Minecraft classes.
- `./gradlew test` runs every Kotlin test, including the conformance replays; `npm test` runs every backend test.
- Required per versus game: JS unit tests (rules edge cases, view hides info, 300 random playouts terminate
  without exceptions, every action of `legalActions` validates), fixture file, Kotlin conformance test,
  Kotlin AI tests (AI only returns legal actions over 200 random positions; HARD beats EASY clearly over a
  seeded series; per-move time within budget).
- Backend service tests use a fake clock; HTTP tests start the server on an ephemeral port and play full
  games with two simulated clients via long-poll.

## 8. UI design language

- Nebula look (since 2026-12-08): every minigame screen is an `XclipsenNebulaSubScreen` with the breadcrumb
  "Social › Minigames", the `XclipsenUiTokens.NEBULA_*` neutrals and the accent from `XclipsenAccentPalette`;
  buttons, list, forms, status line and footer are the shared Nebula pieces (docs/developer-guide.md).
- Boards: `BoardPainter` holds the shared board tokens (board well `NEBULA_INPUT`, cells `NEBULA_CARD_HOVER`,
  grid lines, the result veil `NEBULA_BACKDROP`, result panels `NEBULA_POPUP`; hover, selection and markers from
  the accent). Seat and piece colours stay named constants in each game's files, chosen to be clearly distinct
  from each other and from the violet accent (coral and sky blue marks, red and amber discs, teal felt for
  Reversi, ruby and ivory checkers, sky blue and amber fleets); not everything is violet.
- Hub: list and detail. Left: the games (icon, name, tagline; "Running" or "Solo" marker). Right: the selected
  game's form. A versus game has the tabs Game (rules, Difficulty, option dropdowns, record against the computer,
  Play or Resume) and Online (connection status and hint, Retry now, Invite player + Invite, Recent opponent, the
  outgoing invite + Cancel invite, Lobby code (click copies) + Close lobby, Create lobby code, Join with code +
  Join lobby, online stats); a solo game shows its rules, Play and its best results. The subtitle names the
  connection state, the status line a running match or the last notice; footer: Invites (n), Continue (while a
  match runs). Playing while another computer game runs asks first (Play turns into Confirm?).
- Invites screen: the pending invites (the other player, the game and its countdown; marker Incoming or Sent),
  the selected one's details, and Decline, Withdraw or Accept in the footer; Back returns to the hub.
- Match screen: no list; the detail canvas holds the player bar (names, seat colour swatches, score; the acting
  seat highlighted in the accent with a breathing underline in its seat colour), the turn clock bar (online;
  danger colour when time runs out), the board and the status line (your turn / thinking… / waiting for X /
  won / lost / draw + reason). Footer: Hub and Resign while running (Resign is destructive and two-step:
  "Confirm?", ignored for 400 ms, disarmed after 3 s or by Escape), Leave and Rematch / Play again when finished.
  Back, Escape and Hub return to the hub and keep the match running (Continue reopens it); only Resign ends it.
  The board gets keys first; Tab reaches the footer.
- Solo screens: the same canvas with a stats row, the board and the status line; footer: the variants (the
  current one selected), game actions (2048: Undo), Hub, New game (primary).
- HUD element `minigame_match`: plain text with shadow in `NEBULA_TEXT_PRIMARY`. The invite toast keeps its
  panel (a toast, not a HUD element) in Nebula popup colours with an accent strip.
- Animations only through the shared helper `XclipsenMotion` (to be added in `de.xclipsen.ircbridge`:
  durations + `progress(startMillis, durationMillis)` + easing functions), never ad-hoc per feature.
- Sounds: hard-coded vanilla UI sounds (click, place, win, lose, invite), intentionally not configurable
  except the single `minigameSounds` toggle.
- Every screen: Back and Escape follow the sub-screen rules (the hub returns to the ClickGUI on Minigames, the
  invites, match and solo screens to the hub); no server packets; works at GUI scale 1-4 and in small windows
  (compact layout: the list first, the form as a detail layer).
