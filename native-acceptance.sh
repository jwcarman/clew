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

# clew's native acceptance suite: builds each GraalVM native image and runs it against the tests
# its JVM build passes. The same five legs run weekly in .github/workflows/native.yml.
#
#   conformance  the conformance app, against the full MCP conformance suite
#   jdbc         the secured smoke app on the JDBC task store (in-memory H2)
#   redis        the secured smoke app on the Redis task store (a redis:8-alpine container the
#                script starts as clew-acceptance-redis on port 6390, and stops on exit)
#   stdio        the stdio app, driven as a subprocess by StdioProcessIT
#   everything   clew everything over HTTP (EverythingHttpRemoteIT against the binary on port
#                8098) and over stdio (EverythingStdioIT); then each app's startup and peak RSS,
#                on the JVM and native, median of three runs
#
# Usage: ./native-acceptance.sh [--leg conformance|jdbc|redis|stdio|everything]... [--host <ssh-host>] [--no-mise]
#
#   --leg <name>   Run only this leg; repeatable. All five legs run by default.
#   --host <host>  Run on another machine over ssh (key-based: BatchMode is on). The committed
#                  HEAD travels as a git bundle, which is cloned into a temporary directory under
#                  the remote home and deleted afterwards. The working tree must be clean. The
#                  remote needs git, mise and, for the redis leg, docker.
#   --no-mise      Use the native-image, Java and npx already on the path instead of mise's
#                  toolchain. For CI, whose runners install GraalVM and Node.js themselves. npx is
#                  needed only for the conformance leg.
#
# Needs mise (the toolchain is Liberica NIK 25 and Node.js LTS, installed by mise but never written
# into any mise config), curl, openssl, perl, and, for the redis leg, a running Docker daemon.
# Network access is needed the first time. One log per leg lands in target/native-acceptance/. Set
# CLEW_CONFORMANCE_PORT (default 8081), CLEW_SMOKE_PORT (default 8092) or CLEW_EVERYTHING_PORT
# (default 8098) when those ports are taken.
#
# The reactor modules the legs need are installed once (clean, no tests) into target/native-m2,
# never into ~/.m2; each leg then builds its own image with -Pnative and no -am. Exits non-zero if any leg fails.

set -euo pipefail

JAVA_SPEC="java@liberica-nik-openjdk25"
NODE_SPEC="node@lts"
REDIS_NAME="clew-acceptance-redis"
REDIS_PORT=6390
REDIS_IMAGE="redis:8-alpine"
ALL_LEGS=(conformance jdbc redis stdio everything)

SELF="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"
ROOT="$(dirname "${SELF}")"
cd "${ROOT}"

usage() {
  sed -n '/^# Usage:/,/^# Needs mise/p' "${SELF}" | sed '$d' | sed 's/^# \{0,1\}//'
}

die() {
  echo "native-acceptance: $*" >&2
  exit 1
}

LEGS=()
USE_MISE=true
HOST=""
ARGS=("$@")
while [[ $# -gt 0 ]]; do
  case "$1" in
    --leg)
      [[ $# -ge 2 ]] || die "--leg needs a value"
      case "$2" in
        conformance | jdbc | redis | stdio | everything) LEGS+=("$2") ;;
        *) die "unknown leg '$2' (conformance, jdbc, redis, stdio or everything)" ;;
      esac
      shift 2
      ;;
    --no-mise)
      USE_MISE=false
      shift
      ;;
    --host)
      [[ $# -ge 2 ]] || die "--host needs a value"
      HOST="$2"
      shift 2
      ;;
    -h | --help)
      usage
      exit 0
      ;;
    *)
      usage >&2
      die "unknown option '$1'"
      ;;
  esac
done
if [[ ${#LEGS[@]} -eq 0 ]]; then
  LEGS=("${ALL_LEGS[@]}")
fi

has_leg() {
  local leg
  for leg in "${LEGS[@]}"; do
    [[ "${leg}" == "$1" ]] && return 0
  done
  return 1
}

# ---------------------------------------------------------------------------------------------
# --host: ship HEAD as a git bundle, run this script there, stream its output back.
# ---------------------------------------------------------------------------------------------
run_on_host() {
  command -v ssh >/dev/null 2>&1 || die "ssh is required for --host"
  command -v scp >/dev/null 2>&1 || die "scp is required for --host"
  command -v git >/dev/null 2>&1 || die "git is required for --host"
  if [[ -n "$(git status --porcelain)" ]]; then
    die "the working tree is dirty; commit (or stash) first: --host runs the committed HEAD"
  fi
  local ssh_opts=(-o BatchMode=yes)
  local local_tmp remote_dir status=0 remote_args=()
  # The remote script travels on stdin and is run as a whole, so its commands read an empty stdin.
  remote() { ssh "${ssh_opts[@]}" "${HOST}" 'bash -l -c "$(cat)"'; }
  local_tmp="$(mktemp -d)"
  remote_dir=""
  # shellcheck disable=SC2329 # invoked through the trap
  cleanup_host() {
    rm -rf "${local_tmp}"
    if [[ -n "${remote_dir}" ]]; then
      local rm_cmd="rm -rf '${remote_dir}'"
      remote <<<"${rm_cmd}" || echo "Could not delete ${HOST}:${remote_dir}" >&2
    fi
  }
  trap cleanup_host EXIT
  trap 'exit 130' INT TERM HUP

  git bundle create "${local_tmp}/clew.bundle" HEAD >/dev/null 2>&1 || die "git bundle failed"
  echo "Bundled $(git rev-parse --short HEAD) for ${HOST}"
  remote_dir="$(remote <<<"mktemp -d \"\$HOME/clew-native-acceptance.XXXXXX\"")" ||
    die "could not reach ${HOST} over ssh (BatchMode: key authentication only)"
  scp "${ssh_opts[@]}" -q "${local_tmp}/clew.bundle" "${HOST}:${remote_dir}/clew.bundle" || die "scp failed"

  # The remote script gets the same options, minus --host.
  local skip=false arg
  for arg in ${ARGS[@]+"${ARGS[@]}"}; do
    if [[ "${skip}" == true ]]; then
      skip=false
    elif [[ "${arg}" == "--host" ]]; then
      skip=true
    else
      remote_args+=("$(printf '%q' "${arg}")")
    fi
  done
  # remote() runs a login shell, so a non-interactive ssh finds mise and docker; ~/.local/bin is
  # added for hosts that only activate mise in an interactive profile.
  local run_cmd
  run_cmd="export PATH=\"\$HOME/.local/bin:\$PATH\"
git clone -q '${remote_dir}/clew.bundle' '${remote_dir}/clew' && cd '${remote_dir}/clew' &&
./native-acceptance.sh ${remote_args[*]:-}"
  remote <<<"${run_cmd}" || status=$?
  exit "${status}"
}

if [[ -n "${HOST}" ]]; then
  run_on_host
fi

# ---------------------------------------------------------------------------------------------
# Toolchain: preflight, then re-run this script under mise exec.
# ---------------------------------------------------------------------------------------------
if [[ "${USE_MISE}" == true && -z "${CLEW_NATIVE_ACCEPTANCE_IN_MISE:-}" ]]; then
  missing=()
  command -v mise >/dev/null 2>&1 || missing+=("mise (https://mise.jdx.dev)")
  command -v curl >/dev/null 2>&1 || missing+=("curl")
  command -v openssl >/dev/null 2>&1 || missing+=("openssl")
  command -v perl >/dev/null 2>&1 || missing+=("perl")
  if has_leg redis; then
    if ! command -v docker >/dev/null 2>&1; then
      missing+=("docker (the redis leg starts ${REDIS_IMAGE})")
    elif ! docker info >/dev/null 2>&1; then
      missing+=("a reachable Docker daemon (the redis leg starts ${REDIS_IMAGE}); is Docker running?")
    fi
  fi
  if [[ ${#missing[@]} -gt 0 ]]; then
    echo "native-acceptance: missing prerequisites:" >&2
    printf '  - %s\n' "${missing[@]}" >&2
    exit 1
  fi
  echo "Installing the toolchain with mise (${JAVA_SPEC}, ${NODE_SPEC})..."
  mise install "${JAVA_SPEC}" "${NODE_SPEC}" || die "mise install failed"
  export CLEW_NATIVE_ACCEPTANCE_IN_MISE=1
  exec mise exec "${JAVA_SPEC}" "${NODE_SPEC}" -- bash "${SELF}" ${ARGS[@]+"${ARGS[@]}"}
fi
command -v native-image >/dev/null 2>&1 || die "native-image is not on the path (a GraalVM JDK is required)"
if has_leg conformance; then
  command -v npx >/dev/null 2>&1 || die "npx is not on the path (the conformance leg needs Node.js)"
fi
if [[ "${USE_MISE}" == false ]]; then
  for tool in curl openssl perl; do
    command -v "${tool}" >/dev/null 2>&1 || die "${tool} is required"
  done
  if has_leg redis && ! docker info >/dev/null 2>&1; then
    die "the redis leg needs a reachable Docker daemon"
  fi
fi

# ---------------------------------------------------------------------------------------------
# State and cleanup.
# ---------------------------------------------------------------------------------------------
OUT="${ROOT}/target/native-acceptance"
# The reactor modules are installed into a repository under target/, never into ~/.m2: other
# projects build against ~/.m2's clew, which must stay whatever main installed there. Maven reads
# everything else from ~/.m2/repository as a read-only tail. The root clean empties it each run.
export MAVEN_ARGS="-Dmaven.repo.local=${ROOT}/target/native-m2 -Dmaven.repo.local.tail=${HOME}/.m2/repository${MAVEN_ARGS:+ ${MAVEN_ARGS}}"
INSTALL_TMP="$(mktemp)"
REDIS_STARTED=false
# The everything leg's HTTP binary, and the process a measurement started, while they run.
EVERYTHING_PID=""
MEASURE_PID=""
RES_LEG=()
RES_STATUS=()
RES_TESTS=()
RES_BUILD=()
RES_SIZE=()

# shellcheck disable=SC2329 # invoked through the trap
cleanup() {
  rm -f "${INSTALL_TMP}"
  local pid
  for pid in "${EVERYTHING_PID}" "${MEASURE_PID}"; do
    if [[ -n "${pid}" ]]; then
      pkill -9 -P "${pid}" 2>/dev/null || true
      kill -9 "${pid}" 2>/dev/null || true
    fi
  done
  if [[ "${REDIS_STARTED}" == true ]]; then
    docker stop "${REDIS_NAME}" >/dev/null 2>&1 || true
    REDIS_STARTED=false
  fi
}
trap cleanup EXIT
trap 'exit 130' INT TERM HUP

duration() {
  local s=$1
  if ((s >= 60)); then
    printf '%dm%02ds' $((s / 60)) $((s % 60))
  else
    printf '%ds' "${s}"
  fi
}

# Prints the size of the file in MiB, or a dash.
size_of() {
  if [[ -f "$1" ]]; then
    local bytes
    bytes="$(wc -c <"$1" | tr -d ' ')"
    printf '%d MiB' $((bytes / 1048576))
  else
    printf -- '-'
  fi
}

# Prints "passed/run" from the last failsafe summary line in a log, or a dash.
surefire_counts() {
  local line
  line="$(grep -E 'Tests run: [0-9]+, Failures: [0-9]+' "$1" | grep -v ' - in ' | tail -n 1 || true)"
  if [[ -z "${line}" ]]; then
    printf -- '-'
    return
  fi
  local run failures errors skipped
  run="$(sed -E 's/.*Tests run: ([0-9]+).*/\1/' <<<"${line}")"
  failures="$(sed -E 's/.*Failures: ([0-9]+).*/\1/' <<<"${line}")"
  errors="$(sed -E 's/.*Errors: ([0-9]+).*/\1/' <<<"${line}")"
  skipped="$(sed -E 's/.*Skipped: ([0-9]+).*/\1/' <<<"${line}")"
  printf '%d/%d' $((run - failures - errors - skipped)) "${run}"
}

# ---------------------------------------------------------------------------------------------
# Redis container for the redis leg.
# ---------------------------------------------------------------------------------------------
start_redis() {
  if docker ps -a --format '{{.Names}}' | grep -x "${REDIS_NAME}" >/dev/null; then
    echo "A container named ${REDIS_NAME} already exists; remove it first (docker rm -f ${REDIS_NAME})." >&2
    return 1
  fi
  if curl -s --max-time 2 -o /dev/null "http://127.0.0.1:${REDIS_PORT}/"; then
    echo "Port ${REDIS_PORT} is already in use; stop whatever is listening there first." >&2
    return 1
  fi
  if ! docker run -d --rm --name "${REDIS_NAME}" -p "${REDIS_PORT}:6379" "${REDIS_IMAGE}" >/dev/null; then
    echo "Could not start ${REDIS_IMAGE} on port ${REDIS_PORT} (is the port bound by another service?)." >&2
    return 1
  fi
  REDIS_STARTED=true
  local _
  for _ in $(seq 1 30); do
    if [[ "$(docker exec "${REDIS_NAME}" redis-cli ping 2>/dev/null || true)" == "PONG" ]]; then
      return 0
    fi
    sleep 1
  done
  echo "${REDIS_NAME} did not answer PING within 30s." >&2
  return 1
}

stop_redis() {
  if [[ "${REDIS_STARTED}" == true ]]; then
    docker stop "${REDIS_NAME}" >/dev/null 2>&1 || true
    REDIS_STARTED=false
  fi
}

# ---------------------------------------------------------------------------------------------
# Legs. Each runs in a function whose status is the leg's; the build time and the binary are
# recorded in LEG_BUILD and LEG_BINARY. The commands match .github/workflows/native.yml's, minus
# -am (the install step has put the reactor modules in the local repository).
# ---------------------------------------------------------------------------------------------
LEG_BUILD=""
LEG_BINARY=""

# Runs a command with its output appended to the leg's log.
logged() {
  "$@" >>"${LOG}" 2>&1
}

leg_conformance() {
  LEG_BINARY="${ROOT}/clew-conformance/target/clew-conformance"
  local start=${SECONDS}
  logged ./mvnw -B -Pnative -pl clew-conformance clean package -DskipTests || { LEG_BUILD=$(duration $((SECONDS - start))); return 1; }
  LEG_BUILD=$(duration $((SECONDS - start)))
  CLEW_CONFORMANCE_BINARY="clew-conformance/target/clew-conformance" logged clew-conformance/run-conformance.sh
}

leg_smoke() {
  local store="$1"
  LEG_BINARY="${ROOT}/clew-native-smoke/target/clew-native-smoke"
  local start=${SECONDS}
  # -DskipITs too: install runs failsafe, which -DskipTests alone leaves on in the store modules.
  logged ./mvnw -B -Pnative -Dnative.store="${store}" -pl clew-native-smoke clean install -DskipTests -DskipITs ||
    { LEG_BUILD=$(duration $((SECONDS - start))); return 1; }
  LEG_BUILD=$(duration $((SECONDS - start)))
  if [[ "${store}" == redis ]]; then
    start_redis >>"${LOG}" 2>&1 || return 1
  fi
  local status=0
  logged clew-native-smoke/native-smoke.sh "${store}" || status=$?
  if [[ "${store}" == redis ]]; then
    stop_redis
  fi
  return "${status}"
}

leg_stdio() {
  LEG_BINARY="${ROOT}/clew-stdio-it/target/clew-stdio-it"
  # The image is built in package, so failsafe's StdioProcessIT runs against it in the same
  # command: the build time here includes the seven subprocess tests.
  local start=${SECONDS} status=0
  logged ./mvnw -B -Pnative -pl clew-stdio-it clean verify -Dit.test=StdioProcessIT -Dtest=none \
    -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false \
    -Dclew.stdio.binary="${ROOT}/clew-stdio-it/target/clew-stdio-it" || status=$?
  LEG_BUILD=$(duration $((SECONDS - start)))
  return "${status}"
}

# ---------------------------------------------------------------------------------------------
# The everything leg: two images, their tests, then JVM-vs-native startup and peak RSS.
# ---------------------------------------------------------------------------------------------
EVERYTHING_HTTP="examples/everything/everything-http"
EVERYTHING_STDIO="examples/everything/everything-stdio"
EVERYTHING_PORT="${CLEW_EVERYTHING_PORT:-8098}"
EVERYTHING_DISCOVER_URL="http://127.0.0.1:${EVERYTHING_PORT}/mcp"
PROTOCOL_VERSION="2026-07-28"
DISCOVER_REQUEST="{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"server/discover\",\"params\":{\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"${PROTOCOL_VERSION}\",\"io.modelcontextprotocol/clientCapabilities\":{}}}}"
JVM_LOG_FLAGS=(-Xlog:disable -Xlog:all=warning:stderr)
READY_TIMEOUT_SECONDS=60
STOP_TIMEOUT_SECONDS=30
MEASURE_RUNS=3
# Filled by leg_everything for run_leg and the summary.
LEG_TESTS=""
LEG_SIZE=""
MEASURED=""
MEDIAN_STARTUP=""
MEDIAN_RSS=""
PERF_APP=()
PERF_JVM_STARTUP=()
PERF_NATIVE_STARTUP=()
PERF_JVM_RSS=()
PERF_NATIVE_RSS=()

# Milliseconds since the epoch: bash 5's clock if there is one, else perl's (macOS ships bash 3.2).
now_ms() {
  if [[ -n "${EPOCHREALTIME:-}" ]]; then
    local micros="${EPOCHREALTIME/[.,]/}"
    echo $((micros / 1000))
  else
    perl -MTime::HiRes=time -e 'printf "%d\n", time() * 1000'
  fi
}

# Prints the HTTP status of a server/discover request, or 000 if nothing answered.
discover_status() {
  curl -s -o /dev/null -w '%{http_code}' --max-time 2 -X POST "${EVERYTHING_DISCOVER_URL}" \
    -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' \
    -H "MCP-Protocol-Version: ${PROTOCOL_VERSION}" -H 'Mcp-Method: server/discover' \
    -d "${DISCOVER_REQUEST}" || true
}

# Waits until the process is answering server/discover with 200; fails if it exits first or
# takes longer than READY_TIMEOUT_SECONDS.
await_discover() {
  local pid="$1" deadline=$((SECONDS + READY_TIMEOUT_SECONDS))
  until [[ "$(discover_status)" == 200 ]]; do
    kill -0 "${pid}" 2>/dev/null || { echo "The server exited during startup." >&2; return 1; }
    ((SECONDS < deadline)) || { echo "No 200 on server/discover after ${READY_TIMEOUT_SECONDS}s." >&2; return 1; }
    # A short pause, so the poll does not compete for CPU with the server it is timing.
    sleep 0.02
  done
}

# Waits up to STOP_TIMEOUT_SECONDS for the process to exit, and kills it (and its children) if it
# has not: a hung shutdown must not hang the run, nor pass unnoticed.
await_exit() {
  local pid="$1" _
  for _ in $(seq 1 $((STOP_TIMEOUT_SECONDS * 10))); do
    kill -0 "${pid}" 2>/dev/null || break
    sleep 0.1
  done
  if kill -0 "${pid}" 2>/dev/null; then
    echo "The server did not exit within ${STOP_TIMEOUT_SECONDS}s; killed it." >&2
    pkill -9 -P "${pid}" 2>/dev/null || true
    kill -9 "${pid}" 2>/dev/null || true
    wait "${pid}" 2>/dev/null || true
    return 1
  fi
  wait "${pid}" 2>/dev/null || true
}

# Sends SIGTERM to the process, or with "timed", to the child /usr/bin/time runs; then await_exit.
stop_process() {
  local pid="$1" target="$1"
  if [[ "${2:-}" == timed ]]; then
    target="$(pgrep -P "${pid}" || true)"
  fi
  [[ -z "${target}" ]] || kill "${target}" 2>/dev/null || true
  await_exit "${pid}"
}

# "timed" on macOS, where a measured process runs under /usr/bin/time -l; empty elsewhere.
timed() {
  if on_macos; then
    echo timed
  fi
}

# Peak RSS in KiB: from /proc while the process runs (Linux), or from /usr/bin/time -l's report
# in the file after it exits (macOS, where it is in bytes).
peak_rss_proc() {
  awk '/^VmHWM:/ { print $2 }' "/proc/$1/status" 2>/dev/null || true
}
peak_rss_time() {
  awk '/maximum resident set size/ { printf "%d\n", $1 / 1024 }' "$1"
}

on_macos() {
  [[ "$(uname -s)" == Darwin ]]
}

# Starts a stdio server, sends server/discover, and sets MEASURED to "<startup ms> <peak RSS KiB>":
# launch to the reply, and the peak over the run (it exits when its standard input closes). The
# measure functions set globals rather than print, so they run in this shell, and the cleanup trap
# sees MEASURE_PID.
measure_stdio() {
  local dir start end line rss="" status=0
  dir="$(mktemp -d)"
  mkfifo "${dir}/in" "${dir}/out"
  start="$(now_ms)"
  if on_macos; then
    /usr/bin/time -l "$@" <"${dir}/in" >"${dir}/out" 2>"${dir}/err" &
  else
    "$@" <"${dir}/in" >"${dir}/out" 2>"${dir}/err" &
  fi
  MEASURE_PID=$!
  exec 7>"${dir}/in" 8<"${dir}/out"
  printf '%s\n' "${DISCOVER_REQUEST}" >&7
  if read -r -t "${READY_TIMEOUT_SECONDS}" line <&8 && [[ "${line}" == *'"result"'* ]]; then
    end="$(now_ms)"
    on_macos || rss="$(peak_rss_proc "${MEASURE_PID}")"
  else
    echo "No server/discover reply from: $*" >&2
    status=1
  fi
  # Closing standard input stops a stdio server; one that did not answer is stopped with SIGTERM.
  exec 7>&- 8<&-
  if [[ ${status} -eq 0 ]]; then
    await_exit "${MEASURE_PID}" || status=1
  else
    stop_process "${MEASURE_PID}" "$(timed)" || true
  fi
  MEASURE_PID=""
  on_macos && rss="$(peak_rss_time "${dir}/err")"
  cat "${dir}/err" >&2
  rm -rf "${dir}"
  [[ ${status} -eq 0 && -n "${rss}" ]] || return 1
  MEASURED="$((end - start)) ${rss}"
}

# Starts an HTTP server on EVERYTHING_PORT and sets MEASURED to "<startup ms> <peak RSS KiB>":
# launch to the first 200 on server/discover, and the peak until it is stopped with SIGTERM.
measure_http() {
  local dir start end rss="" status=0
  dir="$(mktemp -d)"
  start="$(now_ms)"
  if on_macos; then
    /usr/bin/time -l "$@" --server.port="${EVERYTHING_PORT}" --server.address=127.0.0.1 >"${dir}/log" 2>&1 &
  else
    "$@" --server.port="${EVERYTHING_PORT}" --server.address=127.0.0.1 >"${dir}/log" 2>&1 &
  fi
  MEASURE_PID=$!
  if await_discover "${MEASURE_PID}"; then
    end="$(now_ms)"
    on_macos || rss="$(peak_rss_proc "${MEASURE_PID}")"
  else
    status=1
  fi
  stop_process "${MEASURE_PID}" "$(timed)" || status=1
  MEASURE_PID=""
  on_macos && rss="$(peak_rss_time "${dir}/log")"
  cat "${dir}/log" >&2
  rm -rf "${dir}"
  [[ ${status} -eq 0 && -n "${rss}" ]] || return 1
  MEASURED="$((end - start)) ${rss}"
}

# Prints the median of its arguments.
median() {
  printf '%s\n' "$@" | sort -n | sed -n "$((($# + 1) / 2))p"
}

# Runs one measurement MEASURE_RUNS times and sets MEDIAN_STARTUP ("<ms> ms") and MEDIAN_RSS
# ("<MiB> MiB"); both are a dash if any run failed. A failure is logged and never fails the leg: the
# numbers are reported, not asserted.
measure_median() {
  local kind="$1" run ok startups=() rsss=()
  shift
  MEDIAN_STARTUP="-"
  MEDIAN_RSS="-"
  for run in $(seq 1 "${MEASURE_RUNS}"); do
    echo "-- measure ${kind} run ${run}: $*" >>"${LOG}"
    MEASURED=""
    ok=false
    case "${kind}" in
      http) if measure_http "$@" 2>>"${LOG}"; then ok=true; fi ;;
      stdio) if measure_stdio "$@" 2>>"${LOG}"; then ok=true; fi ;;
    esac
    if [[ "${ok}" != true ]]; then
      echo "-- measurement failed: $*" >>"${LOG}"
      return 0
    fi
    echo "-- ${MEASURED% *} ms, ${MEASURED#* } KiB" >>"${LOG}"
    startups+=("${MEASURED% *}")
    rsss+=("${MEASURED#* }")
  done
  MEDIAN_STARTUP="$(median "${startups[@]}") ms"
  MEDIAN_RSS="$(($(median "${rsss[@]}") / 1024)) MiB"
}

# Records one app's JVM and native medians for the summary.
measure_app() {
  local app="$1" kind="$2" jar="$3" binary="$4"
  PERF_APP+=("${app}")
  measure_median "${kind}" java "${JVM_LOG_FLAGS[@]}" -jar "${jar}"
  PERF_JVM_STARTUP+=("${MEDIAN_STARTUP}")
  PERF_JVM_RSS+=("${MEDIAN_RSS}")
  measure_median "${kind}" "${binary}"
  PERF_NATIVE_STARTUP+=("${MEDIAN_STARTUP}")
  PERF_NATIVE_RSS+=("${MEDIAN_RSS}")
}

# Succeeds when a "passed/run" count ran tests and every one passed: nothing in this leg skips, so
# a skipped test (a seam property that never reached the forked JVM, say) is a failure too.
all_passed() {
  [[ "$1" == */* && "${1#*/}" -gt 0 && "${1%/*}" -eq "${1#*/}" ]]
}

# Adds two "passed/run" counts; fails unless all_passed holds for both.
add_counts() {
  local a="$1" b="$2"
  all_passed "${a}" && all_passed "${b}" || return 1
  printf '%d/%d' $((${a%/*} + ${b%/*})) $((${a#*/} + ${b#*/}))
}

# Prints the failsafe counts of the log lines from line $1 on.
counts_since() {
  local part
  part="$(mktemp)"
  tail -n +"$1" "${LOG}" >"${part}"
  surefire_counts "${part}"
  rm -f "${part}"
}

leg_everything() {
  local http_binary="${ROOT}/${EVERYTHING_HTTP}/target/clew-everything-http"
  local stdio_binary="${ROOT}/${EVERYTHING_STDIO}/target/clew-everything-stdio"
  local start=${SECONDS} status=0 from stdio_counts http_counts http_jars stdio_jars
  LEG_BINARY=""

  # stdio: the image is built in package and EverythingStdioIT runs against it in the same command.
  from=$(($(wc -l <"${LOG}") + 1))
  logged ./mvnw -B -Pnative -pl "${EVERYTHING_STDIO}" clean verify -Dit.test=EverythingStdioIT -Dtest=none \
    -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false \
    -Dexamples.skipITs=false -Dclew.everything.stdio.command="${stdio_binary}" || status=1
  stdio_counts="$(counts_since "${from}")"

  # HTTP: build the image, start it, run EverythingHttpRemoteIT against it, stop it.
  logged ./mvnw -B -Pnative -pl "${EVERYTHING_HTTP}" clean package -DskipTests || status=1
  LEG_BUILD=$(duration $((SECONDS - start)))
  http_counts="-"
  if [[ -x "${http_binary}" ]]; then
    if [[ "$(discover_status)" != 000 ]]; then
      echo "Port ${EVERYTHING_PORT} is already in use; stop whatever is listening there first." >>"${LOG}"
      status=1
    else
      "${http_binary}" --server.port="${EVERYTHING_PORT}" --server.address=127.0.0.1 \
        >"${OUT}/everything-http-app.log" 2>&1 &
      EVERYTHING_PID=$!
      if await_discover "${EVERYTHING_PID}" 2>>"${LOG}"; then
        from=$(($(wc -l <"${LOG}") + 1))
        logged ./mvnw -B -pl "${EVERYTHING_HTTP}" verify -Dit.test=EverythingHttpRemoteIT -Dtest=none \
          -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false \
          -Dexamples.skipITs=false -Dclew.everything.http.url="${EVERYTHING_DISCOVER_URL}" || status=1
        http_counts="$(counts_since "${from}")"
      else
        status=1
      fi
      stop_process "${EVERYTHING_PID}" 2>>"${LOG}" || status=1
      EVERYTHING_PID=""
    fi
  fi

  LEG_SIZE="http $(size_of "${http_binary}"), stdio $(size_of "${stdio_binary}")"
  echo "-- tests: http ${http_counts}, stdio ${stdio_counts}" >>"${LOG}"
  if ! LEG_TESTS="$(add_counts "${http_counts}" "${stdio_counts}")"; then
    echo "-- a module ran no tests, or skipped or failed some (http ${http_counts}, stdio ${stdio_counts})" >>"${LOG}"
    LEG_TESTS="http ${http_counts}, stdio ${stdio_counts}"
    status=1
  fi
  [[ ${status} -eq 0 ]] || return 1

  # JVM against native, after the tests: the executable jars come from the same builds.
  http_jars=("${ROOT}/${EVERYTHING_HTTP}"/target/example-everything-http-*.jar)
  stdio_jars=("${ROOT}/${EVERYTHING_STDIO}"/target/example-everything-stdio-*.jar)
  echo "== everything: measuring JVM against native (${MEASURE_RUNS} runs each)"
  measure_app http http "${http_jars[0]}" "${http_binary}"
  measure_app stdio stdio "${stdio_jars[0]}" "${stdio_binary}"
}

# conformance: passed/total over the active and draft passes ("Total: N passed, M failed") and the
# tasks scenarios ("Passed: n/m, ..."). Failures the expected-failures files list count as failed.
conformance_counts() {
  awk '
    /^Total: [0-9]+ passed, [0-9]+ failed/ { passed += $2; total += $2 + $4 }
    /^Passed: [0-9]+\/[0-9]+/ { split($2, parts, "/"); passed += parts[1]; total += parts[2] }
    END { if (total > 0) printf "%d/%d", passed, total; else printf "-" }
  ' "$1"
}

run_leg() {
  local leg="$1" status=0
  LOG="${OUT}/${leg}.log"
  : >"${LOG}"
  LEG_BUILD="-"
  LEG_BINARY=""
  LEG_TESTS=""
  LEG_SIZE=""
  echo "== ${leg}: building and testing (log: ${LOG})"
  case "${leg}" in
    conformance) leg_conformance || status=$? ;;
    jdbc) leg_smoke jdbc || status=$? ;;
    redis) leg_smoke redis || status=$? ;;
    stdio) leg_stdio || status=$? ;;
    everything) leg_everything || status=$? ;;
    *) die "unknown leg ${leg}" ;;
  esac
  local counts
  if [[ "${leg}" == conformance ]]; then
    counts="$(conformance_counts "${LOG}")"
  elif [[ -n "${LEG_TESTS}" ]]; then
    counts="${LEG_TESTS}"
  else
    counts="$(surefire_counts "${LOG}")"
  fi
  RES_LEG+=("${leg}")
  RES_BUILD+=("${LEG_BUILD}")
  RES_TESTS+=("${counts}")
  if [[ -n "${LEG_SIZE}" ]]; then
    RES_SIZE+=("${LEG_SIZE}")
  else
    RES_SIZE+=("$(size_of "${LEG_BINARY}")")
  fi
  if [[ ${status} -eq 0 ]]; then
    RES_STATUS+=("PASS")
  else
    RES_STATUS+=("FAIL")
    echo "== ${leg}: FAILED. Log: ${LOG}; last 30 lines:" >&2
    tail -n 30 "${LOG}" >&2
  fi
}

# ---------------------------------------------------------------------------------------------
# Install the reactor modules the legs need, once.
# ---------------------------------------------------------------------------------------------
MODULES=()
has_leg conformance && MODULES+=(clew-conformance)
{ has_leg jdbc || has_leg redis; } && MODULES+=(clew-native-smoke)
has_leg stdio && MODULES+=(clew-stdio-it)
has_leg everything && MODULES+=(examples/everything/everything-http examples/everything/everything-stdio)
PL="$(IFS=,; echo "${MODULES[*]}")"

native_image_version="$(native-image --version | head -n 1)"
echo "GraalVM: ${native_image_version}"
echo "Installing the reactor modules for: ${PL}"
install_start=${SECONDS}
# clean wipes the root target, where the logs live, so this output is moved there afterwards.
install_status=0
./mvnw -B -q clean install -DskipTests -DskipITs -pl "${PL}" -am >"${INSTALL_TMP}" 2>&1 || install_status=$?
mkdir -p "${OUT}"
cp "${INSTALL_TMP}" "${OUT}/install.log"
if [[ ${install_status} -ne 0 ]]; then
  echo "The reactor install failed. Log: ${OUT}/install.log; last 30 lines:" >&2
  tail -n 30 "${OUT}/install.log" >&2
  exit 1
fi
echo "Installed in $(duration $((SECONDS - install_start)))."

for leg in "${ALL_LEGS[@]}"; do
  if has_leg "${leg}"; then
    run_leg "${leg}"
  fi
done

# ---------------------------------------------------------------------------------------------
# Summary.
# ---------------------------------------------------------------------------------------------
echo
echo "Native acceptance summary"
echo "  GraalVM: ${native_image_version}"
echo "  Host:    $(uname -sm)"
echo "  Commit:  $(git rev-parse --short HEAD)"
echo
printf '  %-12s %-6s %-10s %-12s %s\n' "Leg" "Result" "Tests" "Image build" "Binary"
failed=0
for i in "${!RES_LEG[@]}"; do
  printf '  %-12s %-6s %-10s %-12s %s\n' "${RES_LEG[$i]}" "${RES_STATUS[$i]}" "${RES_TESTS[$i]}" \
    "${RES_BUILD[$i]}" "${RES_SIZE[$i]}"
  [[ "${RES_STATUS[$i]}" == PASS ]] || failed=1
done
if [[ ${#PERF_APP[@]} -gt 0 ]]; then
  echo
  echo "  everything, JVM against native (median of ${MEASURE_RUNS} runs)"
  printf '  %-6s %-12s %-15s %-9s %s\n' "App" "JVM startup" "Native startup" "JVM RSS" "Native RSS"
  for i in "${!PERF_APP[@]}"; do
    printf '  %-6s %-12s %-15s %-9s %s\n' "${PERF_APP[$i]}" "${PERF_JVM_STARTUP[$i]}" \
      "${PERF_NATIVE_STARTUP[$i]}" "${PERF_JVM_RSS[$i]}" "${PERF_NATIVE_RSS[$i]}"
  done
  echo "  (startup: launch to the first server/discover reply, over stdio, or 200, over HTTP; RSS: peak resident set.)"
fi
echo
echo "  Logs: ${OUT}"
echo "  (stdio's and everything's build times include their tests; conformance counts include the failures its expected-failures files list.)"
exit "${failed}"
