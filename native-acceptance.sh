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
# its JVM build passes. The same four legs run weekly in .github/workflows/native.yml.
#
#   conformance  the conformance app, against the full MCP conformance suite
#   jdbc         the secured smoke app on the JDBC task store (in-memory H2)
#   redis        the secured smoke app on the Redis task store (a redis:8-alpine container the
#                script starts as clew-acceptance-redis on port 6390, and stops on exit)
#   stdio        the stdio app, driven as a subprocess by StdioProcessIT
#
# Usage: ./native-acceptance.sh [--leg conformance|jdbc|redis|stdio]... [--keep] [--host <ssh-host>]
#                               [--no-mise]
#
#   --leg <name>   Run only this leg; repeatable. All four legs run by default.
#   --keep         Keep each leg's binary in target/native-acceptance/bin (the smoke legs build
#                  to the same path, so the second would overwrite the first). With --host, keep
#                  the remote clone instead of deleting it.
#   --host <host>  Run on another machine over ssh (key-based: BatchMode is on). The committed
#                  HEAD travels as a git bundle, which is cloned into a temporary directory under
#                  the remote home and deleted afterwards. The working tree must be clean. The
#                  remote needs git, mise and, for the redis leg, docker.
#   --no-mise      Use the native-image, Java and npx already on the path instead of mise's
#                  toolchain. For CI, whose runners install GraalVM and Node.js themselves.
#
# Needs mise (the toolchain is Liberica NIK 25 and Node.js LTS, installed by mise but never written
# into any mise config), curl, openssl, and, for the redis leg, a running Docker daemon. Network
# access is needed the first time. One log per leg lands in target/native-acceptance/. Set
# CLEW_CONFORMANCE_PORT (default 8081) or CLEW_SMOKE_PORT (default 8092) when those ports are taken.
#
# The reactor modules the legs need are installed once (clean, no tests); each leg then builds its
# own image with -Pnative and no -am. Exits non-zero if any leg fails.

set -euo pipefail

JAVA_SPEC="java@liberica-nik-openjdk25"
NODE_SPEC="node@lts"
REDIS_NAME="clew-acceptance-redis"
REDIS_PORT=6390
REDIS_IMAGE="redis:8-alpine"
ALL_LEGS=(conformance jdbc redis stdio)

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
KEEP=false
USE_MISE=true
HOST=""
ARGS=("$@")
while [[ $# -gt 0 ]]; do
  case "$1" in
    --leg)
      [[ $# -ge 2 ]] || die "--leg needs a value"
      case "$2" in
        conformance | jdbc | redis | stdio) LEGS+=("$2") ;;
        *) die "unknown leg '$2' (conformance, jdbc, redis or stdio)" ;;
      esac
      shift 2
      ;;
    --keep)
      KEEP=true
      shift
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
      if [[ "${KEEP}" == true ]]; then
        echo "Kept the remote clone: ${HOST}:${remote_dir}/clew"
      else
        local rm_cmd="rm -rf '${remote_dir}'"
        remote <<<"${rm_cmd}" || echo "Could not delete ${HOST}:${remote_dir}" >&2
      fi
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
command -v npx >/dev/null 2>&1 || die "npx is not on the path (Node.js is required)"
if [[ "${USE_MISE}" == false ]]; then
  for tool in curl openssl; do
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
INSTALL_TMP="$(mktemp)"
REDIS_STARTED=false
RES_LEG=()
RES_STATUS=()
RES_TESTS=()
RES_BUILD=()
RES_SIZE=()

# shellcheck disable=SC2329 # invoked through the trap
cleanup() {
  rm -f "${INSTALL_TMP}"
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
  echo "== ${leg}: building and testing (log: ${LOG})"
  case "${leg}" in
    conformance) leg_conformance || status=$? ;;
    jdbc) leg_smoke jdbc || status=$? ;;
    redis) leg_smoke redis || status=$? ;;
    stdio) leg_stdio || status=$? ;;
    *) die "unknown leg ${leg}" ;;
  esac
  local counts
  if [[ "${leg}" == conformance ]]; then
    counts="$(conformance_counts "${LOG}")"
  else
    counts="$(surefire_counts "${LOG}")"
  fi
  RES_LEG+=("${leg}")
  RES_BUILD+=("${LEG_BUILD}")
  RES_TESTS+=("${counts}")
  RES_SIZE+=("$(size_of "${LEG_BINARY}")")
  if [[ ${status} -eq 0 ]]; then
    RES_STATUS+=("PASS")
    if [[ "${KEEP}" == true && -f "${LEG_BINARY}" ]]; then
      mkdir -p "${OUT}/bin"
      cp "${LEG_BINARY}" "${OUT}/bin/${leg}"
    fi
  else
    RES_STATUS+=("FAIL")
    echo "== ${leg}: FAILED. Log: ${LOG}; last 30 lines:" >&2
    tail -n 30 "${LOG}" >&2
    if [[ "${KEEP}" == true && -f "${LEG_BINARY}" ]]; then
      mkdir -p "${OUT}/bin"
      cp "${LEG_BINARY}" "${OUT}/bin/${leg}"
    fi
  fi
}

# ---------------------------------------------------------------------------------------------
# Install the reactor modules the legs need, once.
# ---------------------------------------------------------------------------------------------
MODULES=()
has_leg conformance && MODULES+=(clew-conformance)
{ has_leg jdbc || has_leg redis; } && MODULES+=(clew-native-smoke)
has_leg stdio && MODULES+=(clew-stdio-it)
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
echo
echo "  Logs: ${OUT}"
echo "  (stdio's build time includes its subprocess tests; conformance counts include the failures its expected-failures files list.)"
exit "${failed}"
