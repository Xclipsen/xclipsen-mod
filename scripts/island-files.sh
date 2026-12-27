#!/usr/bin/env bash
# Makes the maps of the islands that the walker plans with beyond the loaded world (docs/travel.md, "The island from before")
# out of the stored block copies in data/islands: one <Hypixel mode>.island per island that is the same in every lobby.
#
#   scripts/island-files.sh                      all of them, into build/island-files
#   scripts/island-files.sh hub,crimson          only these folders of data/islands
#   scripts/island-files.sh --upload [<folders>] and puts them onto the mod backend, for every player. Only on la's word.
#
# Run it again whenever data/islands changed, or IslandFile.VERSION: `IslandFileTest` tells when that has to go up. The files stay out
# of this repository, which is public. The upload needs the secrets of the release uploads (~/.config/xclipsen-release) and goes through
# an SSH tunnel to the host in XCLIPSEN_UPLOAD_SSH (default ionos), or straight to XCLIPSEN_ISLANDS_URL (a backend on this machine, with
# a key and a token of its own in XCLIPSEN_RELEASE_SECRETS, to try it out).
set -euo pipefail
cd "$(dirname "$0")/.."
upload=0
if [[ "${1:-}" == --upload ]]; then upload=1; shift; fi
islands="${1:-}"
main="$(cd "$(git rev-parse --path-format=absolute --git-common-dir)/.." && pwd)"
data="$PWD/data"; [[ -d "$data/islands" ]] || data="$main/data"
[[ -d "$data/islands" ]] || { echo "no stored islands in $data/islands" >&2; exit 2; }
work="$PWD/build/island-files"; store="$data/cross-walks"; mkdir -p "$work" "$store"

cat > "$work/classpath.gradle" <<'GRADLE'
allprojects { afterEvaluate { project ->
	if (project == project.rootProject) project.tasks.register("printCrossClasspath") {
		dependsOn("testClasses")
		def files = project.sourceSets.test.runtimeClasspath
		def target = new File(System.getProperty("crossClasspath"))
		doLast { target.text = files.files.collect { it.absolutePath }.join(File.pathSeparator) }
	}
} }
GRADLE
flock -w 7200 "${XCLIPSEN_GRADLE_LOCK:-/tmp/xclipsen-gradle.lock}" ./gradlew -q -I "$work/classpath.gradle" -DcrossClasspath="$work/classpath" printCrossClasspath -PskipUpload

rm -f "$work"/*.island
java -Xmx2g --sun-misc-unsafe-memory-access=allow -cp "$(cat "$work/classpath")" de.xclipsen.ircbridge.automation.travel.cross.CrossFiles \
	maps="$data/islands" terrain="$store" out="$work" islands="$islands" > "$work/log" 2>&1 || { tail -20 "$work/log" >&2; exit 1; }
grep '^|' "$work/log"
[[ "$upload" == 1 ]] || exit 0

secrets="${XCLIPSEN_RELEASE_SECRETS:-$HOME/.config/xclipsen-release}"
[[ -r "$secrets/signing-key.pem" && -r "$secrets/upload-token" ]] || { echo "no release secrets on this machine" >&2; exit 2; }
version="$(sed -n 's/.*const val VERSION = \([0-9]*\).*/\1/p' src/main/kotlin/de/xclipsen/ircbridge/automation/travel/IslandFile.kt)"
url="${XCLIPSEN_ISLANDS_URL:-}"
if [[ -z "$url" ]]; then
	port=$(( 20000 + RANDOM % 20000 )); url="http://127.0.0.1:$port"
	ssh -N -o BatchMode=yes -o ExitOnForwardFailure=yes -L "127.0.0.1:$port:127.0.0.1:8765" "${XCLIPSEN_UPLOAD_SSH:-ionos}" &
	tunnel=$!; trap 'kill "$tunnel" 2>/dev/null' EXIT
	for _ in $(seq 50); do curl -fs -o /dev/null "$url/health" && break; kill -0 "$tunnel"; sleep 0.2; done
fi
for file in "$work"/*.island; do
	id="$(basename "$file" .island)"
	signature="$(openssl pkeyutl -sign -rawin -inkey "$secrets/signing-key.pem" -in "$file" | base64 -w0 | tr '+/' '-_' | tr -d '=')"
	# The token goes to curl through a file of its own, so it stands in no list of processes.
	curl -sS --fail-with-body -H @<(printf 'Authorization: Bearer %s\n' "$(< "$secrets/upload-token")") -H 'Content-Type: application/octet-stream' \
		--data-binary "@$file" "$url/api/islands/upload?version=$version&id=$id&signature=$signature"
	echo
done
