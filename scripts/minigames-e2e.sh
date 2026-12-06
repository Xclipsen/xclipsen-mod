#!/usr/bin/env bash
# Online end-to-end test of the minigames: a local backend, a scripted web guest and the real mod client (headless,
# through scripts/client-screenshots.sh) play real matches against each other. See docs/testing.md.
#
# Usage: scripts/minigames-e2e.sh [target,target,...]
#        (default: online-link,online-tictactoe,online-connectfour,online-battleship)
#
# Environment (all optional):
#   XCLIPSEN_BACKEND_DIR     backend checkout (default: ../xclipsen-mod-backend next to this repo, else the backend
#                            worktree of the same branch under ~/workspace/.worktrees/xclipsen-mod-backend/)
#   XCLIPSEN_E2E_DIR         work folder for the backend state, logs, the bot summary and the screenshots
#                            (default: build/minigames-e2e); its previous run is replaced
#   XCLIPSEN_E2E_BOT_NAME    the web guest's name (default: WebBot)
#   XCLIPSEN_E2E_PLAYER      the client's player name (default: Player0, the offline dev account)
#   XCLIPSEN_E2E_BOT_DELAY   milliseconds the guest waits before each move (default: 350)
#   plus the variables of scripts/client-screenshots.sh (XCLIPSEN_GRADLE_LOCK, XCLIPSEN_TIMEOUT, XCLIPSEN_GUI_SCALES, ...)
#
# Everything this script starts (backend, bot, client) is stopped again on exit, also on failure or Ctrl+C.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
lock="${XCLIPSEN_GRADLE_LOCK:-${TMPDIR:-/tmp}/xclipsen-gradle.lock}"

# Hold the machine-wide Gradle lock for the whole run, so the link code cannot expire while another build runs.
# client-screenshots.sh sees the marker below and does not take the lock a second time.
if [[ "${_XCLIPSEN_SCREENSHOTS_LOCK:-}" != "$lock" ]]; then
	echo "Waiting for the Gradle lock $lock ..."
	exec env _XCLIPSEN_SCREENSHOTS_LOCK="$lock" XCLIPSEN_GRADLE_LOCK="$lock" flock -w "${XCLIPSEN_LOCK_WAIT:-3600}" "$lock" "$0" "$@"
fi

find_backend() {
	local candidate
	for candidate in "${XCLIPSEN_BACKEND_DIR:-}" "$root/../xclipsen-mod-backend" "$root/../../xclipsen-mod-backend/$(basename "$root")"; do
		if [[ -n "$candidate" && -f "$candidate/src/index.js" && -f "$candidate/scripts/minigame-web-guest-bot.js" ]]; then
			realpath "$candidate"
			return 0
		fi
	done
	echo "No backend checkout with scripts/minigame-web-guest-bot.js found; set XCLIPSEN_BACKEND_DIR." >&2
	return 1
}

# Two distinct free localhost ports (both are held at the same time, so they cannot be the same).
free_ports() {
	node -e "
		const net = require('net');
		const servers = [net.createServer(), net.createServer()];
		Promise.all(servers.map((server) => new Promise((resolve) => server.listen(0, '127.0.0.1', resolve)))).then(() => {
			console.log(servers.map((server) => server.address().port).join(' '));
			servers.forEach((server) => server.close());
		});"
}

# Polls [url] until it answers (or the process [pid] died) for at most [seconds].
wait_for_http() {
	local url="$1" pid="$2" seconds="$3" name="$4"
	local deadline=$((SECONDS + seconds))
	until curl --silent --fail --max-time 2 "$url" > /dev/null 2>&1; do
		if ! kill -0 "$pid" 2>/dev/null; then
			echo "$name exited during startup; see its log:" >&2
			return 1
		fi
		if ((SECONDS >= deadline)); then
			echo "$name did not answer on $url within ${seconds} s." >&2
			return 1
		fi
		sleep 0.3
	done
}

backend_dir="$(find_backend)"
work="$(realpath -m "${XCLIPSEN_E2E_DIR:-$root/build/minigames-e2e}")"
bot_name="${XCLIPSEN_E2E_BOT_NAME:-WebBot}"
player="${XCLIPSEN_E2E_PLAYER:-Player0}"
targets="${1:-online-link,online-tictactoe,online-connectfour,online-battleship}"

if [[ ! -d "$backend_dir/node_modules" ]]; then
	echo "The backend in $backend_dir has no node_modules; run 'npm ci' there first." >&2
	exit 2
fi

backend_pid=""
bot_pid=""
stop_process() {
	local pid="$1" name="$2"
	[[ -z "$pid" ]] && return 0
	kill -0 "$pid" 2>/dev/null || return 0
	kill -TERM "$pid" 2>/dev/null || true
	for _ in $(seq 1 50); do
		kill -0 "$pid" 2>/dev/null || return 0
		sleep 0.1
	done
	echo "$name did not stop in 5 s; killing it." >&2
	kill -KILL "$pid" 2>/dev/null || true
}
cleanup() {
	# The bot first: it writes its summary and leaves the backend cleanly.
	stop_process "$bot_pid" "The web guest bot"
	stop_process "$backend_pid" "The backend"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

# A fresh work folder per run: the backend starts without any users, links or matches.
mkdir -p "$work"
rm -rf "$work/backend-data" "$work/shots"
rm -f "$work/backend.log" "$work/bot.log" "$work/bot-summary.json"
mkdir -p "$work/backend-data" "$work/shots"

read -r backend_port bot_port < <(free_ports)
backend_url="http://127.0.0.1:$backend_port"
bot_url="http://127.0.0.1:$bot_port"
bot_token="$(node -e "console.log(require('crypto').randomBytes(32).toString('base64url'))")"

# The backend runs from the work folder, so no .env of the checkout is loaded; every setting is explicit.
echo "Starting the backend from $backend_dir on $backend_url (state: $work/backend-data)"
(
	cd "$work"
	exec env HOST=127.0.0.1 PORT="$backend_port" STATE_FILE_PATH="$work/backend-data/state.json" \
		MOD_BACKEND_AUTH_TOKEN="$bot_token" MOD_LINK_CODE_TTL_MS=1800000 MINIGAMES_WEB_GUESTS=true \
		MINIGAMES_WEB_ORIGINS= TRUSTED_PROXY_ADDRESSES= HYPIXEL_API_KEY= \
		node "$backend_dir/src/index.js"
) > "$work/backend.log" 2>&1 &
backend_pid=$!
wait_for_http "$backend_url/health" "$backend_pid" 20 "The backend" || { tail -n 20 "$work/backend.log" >&2; exit 1; }

# What the Discord bot does in production: link the client's account and issue a one-time link code.
player_uuid="$(node -e "console.log(require(process.argv[1]).offlinePlayerUuid(process.argv[2]))" "$backend_dir/scripts/minigame-dev-link.js" "$player")"
link_code="$(MOD_BACKEND_AUTH_TOKEN="$bot_token" node "$backend_dir/scripts/minigame-dev-link.js" --backend "$backend_url" --name "$player" --uuid "$player_uuid")"

echo "Starting the web guest $bot_name (control API $bot_url)"
node "$backend_dir/scripts/minigame-web-guest-bot.js" --backend "$backend_url" --name "$bot_name" --opponent "$player" \
	--control-port "$bot_port" --move-delay-ms "${XCLIPSEN_E2E_BOT_DELAY:-350}" --summary "$work/bot-summary.json" \
	> "$work/bot.log" 2>&1 &
bot_pid=$!
wait_for_http "$bot_url/state" "$bot_pid" 20 "The web guest bot" || { tail -n 20 "$work/bot.log" >&2; exit 1; }

export XCLIPSEN_E2E_BACKEND="$backend_url"
export XCLIPSEN_E2E_LINK_CODE="$link_code"
export XCLIPSEN_E2E_BOT="$bot_url"
export XCLIPSEN_E2E_BOT_NAME="$bot_name"
export XCLIPSEN_E2E_PLAYER_UUID="$player_uuid"
export XCLIPSEN_SCREENSHOT_DIR="${XCLIPSEN_SCREENSHOT_DIR:-$work/shots}"

set +e
"$root/scripts/client-screenshots.sh" "$targets"
status=$?
set -e

stop_process "$bot_pid" "The web guest bot"
bot_pid=""
echo
echo "Matches the web guest saw (bot log: $work/bot.log, backend log: $work/backend.log):"
if [[ -f "$work/bot-summary.json" ]]; then
	node -e '
		const summary = require(process.argv[1]);
		for (const match of summary.matches) {
			const result = match.result ? `${match.result.reason}, winner seat ${match.result.winnerSeat ?? "-"}` : "no result";
			const players = match.players.map((player) => `${player.name} (${player.kind})`).join(" vs ");
			console.log(`  ${match.gameId} round ${match.round}: ${match.status}, ${result}; ${players}; guest seat ${match.yourSeat}, revision ${match.revision}`);
		}' "$work/bot-summary.json"
else
	echo "  (no summary written)"
fi
grep -E 'E2E: |Screenshot target .* failed|AssertionError' "$root/build/client-screenshots-run/client.log" 2>/dev/null | sed 's/^/  /' | tail -n 40 || true
if ((status == 0)); then
	echo "Online end-to-end test passed."
else
	echo "Online end-to-end test FAILED (exit $status)." >&2
fi
exit "$status"
