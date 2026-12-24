#!/bin/bash
# smoke-test.sh <jar> [port]: starts the server in an empty folder, asks for its version and stops it. Fails if any of that goes wrong.
# The first start downloads the original server from Mojang. Running this means you accept the Minecraft EULA.
set -u
JAR=$(realpath "$1"); PORT=${2:-25565}; DIR=$(mktemp -d); LOG=$DIR/out.txt
cd "$DIR" || exit 1
echo 'eula=true' > eula.txt
printf 'server-ip=127.0.0.1\nserver-port=%s\nview-distance=4\nonline-mode=false\n' "$PORT" > server.properties
mkfifo in; touch "$LOG"
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -Xmx2G --add-modules=jdk.incubator.vector -jar "$JAR" nogui < in > "$LOG" 2>&1 &
PID=$!
exec 3> in
fail() { echo "FAILED: $1"; tail -n 80 "$LOG"; kill "$PID" 2>/dev/null; exit 1; }
wait_for() { for _ in $(seq "$2"); do grep -qE "$1" "$LOG" && return 0; kill -0 "$PID" 2>/dev/null || return 1; sleep 1; done; return 1; }

wait_for 'Done \(' 300 || fail "the server did not start"
echo 'version' >&3
wait_for 'running Polyphony' 30 || fail "no answer to /version"
echo 'stop' >&3
for _ in $(seq 60); do kill -0 "$PID" 2>/dev/null || break; sleep 1; done
kill -0 "$PID" 2>/dev/null && fail "the server did not stop"
wait "$PID"; CODE=$?
[ "$CODE" = 0 ] || fail "the server ended with exit code $CODE"
grep -E 'Done \(|running Polyphony' "$LOG"
rm -rf "$DIR"
echo "OK"
