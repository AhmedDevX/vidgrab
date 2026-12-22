#!/usr/bin/env bash
# Prove the relay path: a datagram goes from a TURN client, through a coturn relay, to a peer, and comes back.
#
# Why this exists: the app's sharing over the internet carries bytes through a TURN relay when a direct path is impossible,
# which is the common case on mobile data. The app reads the relay's address, username and credential from settings, so the
# thing that has to be true is that those three values are enough to allocate a relay and move data through it. This script
# starts a real coturn, gives it a user, and sends through it with coturn's own client.
#
# It needs coturn installed (the CI job installs it with apt, where there is root). It exits non-zero when no datagram made
# the round trip, so it can be a gate rather than a report.

set -euo pipefail

PORT="${TURN_PORT:-3478}"
PEER_PORT="${PEER_PORT:-3480}"
USER_NAME="wagha"
PASSWORD="testpass"
REALM="wagha.test"
CONF="$(mktemp)"
LOG="$(mktemp)"
PEER_LOG="$(mktemp)"

cleanup() {
  pkill -x turnserver 2>/dev/null || true
  pkill -x turnutils_peer 2>/dev/null || true
  rm -f "$CONF"
}
trap cleanup EXIT

# A server left over from an earlier run holds the port and makes this look broken; clear it first.
pkill -x turnserver 2>/dev/null || true
pkill -x turnutils_peer 2>/dev/null || true
sleep 1

cat > "$CONF" <<CFG
listening-port=$PORT
listening-ip=127.0.0.1
relay-ip=127.0.0.1
fingerprint
lt-cred-mech
user=$USER_NAME:$PASSWORD
realm=$REALM
allowed-peer-ip=127.0.0.1
no-tls
no-dtls
no-cli
# The packaged coturn keeps a SQLite file under /var/lib/turn, which a runner user cannot open. A static user needs no
# database at all, so it is switched off rather than pointed somewhere writable.
db=/tmp/turndb-test
log-file=stdout
simple-log
CFG

echo "starting coturn on 127.0.0.1:$PORT as $USER_NAME (realm $REALM)"
# allow-loopback-peers is required because the peer is on the same machine; coturn refuses that by default, which is the
# right default for a real server and the wrong one for a test that must not leave the container.
turnserver -c "$CONF" -n --allow-loopback-peers --cli-password=localonly --db=/tmp/turndb-test --log-file=stdout > "$LOG" 2>&1 &
turnutils_peer -L 127.0.0.1 -p "$PEER_PORT" > "$PEER_LOG" 2>&1 &
sleep 4

# The runner takes longer to start the server than a laptop does, so the wait is for the server's own ready line, with a
# ceiling: "Relay ports initialization done" is printed when it can accept an allocation.
READY=0
for _ in $(seq 1 20); do
  if grep -qi "Relay ports initialization done" "$LOG"; then READY=1; break; fi
  sleep 1
done
if [ "$READY" -ne 1 ]; then
  echo "coturn did not start:"
  tail -20 "$LOG"
  exit 1
fi

echo "sending three datagrams through the relay"
set +e
OUT="$(turnutils_uclient -u "$USER_NAME" -w "$PASSWORD" -n 3 -m 1 -e 127.0.0.1 -r "$PEER_PORT" 127.0.0.1 2>&1)"
RC=$?
set -e
echo "$OUT"

if [ "$RC" -ne 0 ]; then
  echo "the TURN client failed with exit $RC"
  tail -20 "$LOG"
  exit 1
fi

RECV="$(echo "$OUT" | grep -o 'tot_recv_msgs=[0-9]*' | tail -1 | cut -d= -f2)"
if [ -z "${RECV:-}" ] || [ "$RECV" -lt 3 ]; then
  echo "no datagram came back through the relay (received ${RECV:-0} of 3)"
  exit 1
fi
if ! echo "$OUT" | grep -q "Total lost packets 0"; then
  echo "datagrams were lost through the relay"
  exit 1
fi

echo "relay ok: $RECV datagrams made the round trip through coturn, none lost"
