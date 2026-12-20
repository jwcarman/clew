#!/usr/bin/env bash
#
# Copyright © 2026 James Carman
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#

# Runs NativeSmokeIT against the native smoke image built for one task store:
#
#   ./mvnw -Pnative -Dnative.store=<store> -pl clew-native-smoke -am install -DskipTests -DskipITs
#   clew-native-smoke/native-smoke.sh <store>
#
# <store> is jdbc (in-memory H2) or redis (Redis on 127.0.0.1:6390, which the caller starts). The
# script generates an RSA key pair with openssl, starts target/clew-native-smoke with the store's
# profile on port 8092 (or $CLEW_SMOKE_PORT) with its output in target/native-smoke.log, waits
# until it answers, runs the test, stops the image and exits with the test's status. Run it from
# anywhere. $CLEW_SMOKE_BINARY names another binary to start instead.

set -euo pipefail

if [[ $# -ne 1 || ( "$1" != "jdbc" && "$1" != "redis" ) ]]; then
  echo "Usage: $0 jdbc|redis" >&2
  exit 2
fi
STORE="$1"
PORT="${CLEW_SMOKE_PORT:-8092}"
URL="http://127.0.0.1:${PORT}/mcp"
READY_TIMEOUT_SECONDS=60

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT}"

TARGET="${ROOT}/clew-native-smoke/target"
BINARY="${CLEW_SMOKE_BINARY:-${TARGET}/clew-native-smoke}"
LOG="${TARGET}/native-smoke.log"
KEYS="${TARGET}/native-smoke-keys"
APP_PID=""
STOP_TIMEOUT_SECONDS=30

# Stops the image, and fails the run if it is still alive STOP_TIMEOUT_SECONDS after SIGTERM:
# a hung shutdown must not hang the job, nor pass unnoticed.
stop_app() {
  local status=$?
  if [[ -n "${APP_PID}" ]] && kill -0 "${APP_PID}" 2>/dev/null; then
    kill "${APP_PID}" 2>/dev/null || true
    for _ in $(seq 1 "${STOP_TIMEOUT_SECONDS}"); do
      kill -0 "${APP_PID}" 2>/dev/null || break
      sleep 1
    done
    if kill -0 "${APP_PID}" 2>/dev/null; then
      echo "The native smoke image did not exit within ${STOP_TIMEOUT_SECONDS}s of SIGTERM; killed it. See ${LOG}" >&2
      kill -9 "${APP_PID}" 2>/dev/null || true
      status=1
    fi
    wait "${APP_PID}" 2>/dev/null || true
  fi
  exit "${status}"
}
trap stop_app EXIT

if [[ ! -x "${BINARY}" ]]; then
  echo "No native image at ${BINARY}; build it first (see the top of this script)." >&2
  exit 1
fi
if curl -s --max-time 2 -o /dev/null "http://127.0.0.1:${PORT}/"; then
  echo "Port ${PORT} is already in use; stop whatever is listening there first." >&2
  exit 1
fi

# A fresh key pair per run, so no private key is ever committed. The image trusts the public half.
mkdir -p "${KEYS}"
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "${KEYS}/private.pem" 2>/dev/null
openssl pkey -in "${KEYS}/private.pem" -pubout -out "${KEYS}/public.pem"
export CLEW_SMOKE_PUBLIC_KEY="file:${KEYS}/public.pem"
# Spring's relaxed binding maps it to clew.replay.active-key.
CLEW_REPLAY_ACTIVE_KEY="$(openssl rand -base64 32)"
export CLEW_REPLAY_ACTIVE_KEY

echo "Starting ${BINARY} for ${STORE} on port ${PORT} (log: ${LOG})..."
"${BINARY}" --spring.profiles.active="${STORE}" --server.port="${PORT}" \
  --server.address=127.0.0.1 >"${LOG}" 2>&1 &
APP_PID=$!

# Any HTTP answer means the server is up: an unauthenticated request gets 401.
ready=false
for _ in $(seq 1 "${READY_TIMEOUT_SECONDS}"); do
  if ! kill -0 "${APP_PID}" 2>/dev/null; then
    echo "The native smoke image exited during startup; see ${LOG}" >&2
    exit 1
  fi
  if curl -s --max-time 2 -o /dev/null "${URL}"; then
    ready=true
    break
  fi
  sleep 1
done
if [[ "${ready}" != true ]]; then
  echo "The native smoke image was not ready after ${READY_TIMEOUT_SECONDS}s; see ${LOG}" >&2
  exit 1
fi

./mvnw -nsu -pl clew-native-smoke verify -Dit.test=NativeSmokeIT -Dtest=none \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dclew.smoke.url="${URL}" \
  -Dclew.smoke.private-key="${KEYS}/private.pem" \
  -Dclew.smoke.log="${LOG}" \
  -Dclew.smoke.store="${STORE}"
