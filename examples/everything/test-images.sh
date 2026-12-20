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

# Builds clew everything's two native container images with Spring Boot's build-image (Paketo
# buildpacks compile the native image inside the builder) and tests each one with the ITs its JVM
# build passes:
#
#   ghcr.io/jwcarman/clew-everything:<tag>        EverythingHttpRemoteIT, against the container
#                                                 on 127.0.0.1:${CLEW_EVERYTHING_PORT:-8098}
#   ghcr.io/jwcarman/clew-everything-stdio:<tag>  EverythingStdioIT, which launches
#                                                 docker run -i --rm <image> as its server
#
# Usage: examples/everything/test-images.sh [--tag <tag>] [--skip-build]
#
#   --tag <tag>    The image tag to build and test (default: local).
#   --skip-build   Test images already loaded into Docker under that tag; build none (the
#                  modules the ITs need are still installed).
#
# Needs a JDK 25 and a running Docker daemon: no GraalVM and no Node.js. .github/workflows/
# everything.yml runs it on each architecture before it pushes anything. The reactor modules are
# installed into target/native-m2, never into ~/.m2 (which Maven reads as a read-only tail). Logs
# are in target/test-images/. Exits non-zero if a build fails, if either IT run ran no tests or
# did not pass them all, or if a container is left running.

set -euo pipefail

TAG="local"
SKIP_BUILD=false
HTTP_APP="examples/everything/everything-http"
STDIO_APP="examples/everything/everything-stdio"
HTTP_REPO="ghcr.io/jwcarman/clew-everything"
STDIO_REPO="ghcr.io/jwcarman/clew-everything-stdio"
CONTAINER="clew-everything-it"
PORT="${CLEW_EVERYTHING_PORT:-8098}"
PROTOCOL_VERSION="2026-07-28"
DISCOVER_REQUEST="{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"server/discover\",\"params\":{\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"${PROTOCOL_VERSION}\",\"io.modelcontextprotocol/clientCapabilities\":{}}}}"
READY_TIMEOUT_SECONDS=60
# How long a stdio container may take to go after its IT ends before it counts as left behind.
EXIT_TIMEOUT_SECONDS=15

die() {
  echo "$*" >&2
  exit 1
}

usage() {
  sed -n '/^# Usage:/,/^#                  modules/p' "$0" | sed 's/^# \{0,1\}//'
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --tag)
      [[ $# -ge 2 ]] || die "--tag needs a value"
      TAG="$2"
      shift 2
      ;;
    --skip-build)
      SKIP_BUILD=true
      shift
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

# Docker's own rule for a tag (such as local or 0.1.0-arm64), matched against the whole string so a
# multi-line value cannot pass, and checked here so a bad one fails before anything is built.
TAG_PATTERN='^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}$'
[[ "${TAG}" =~ ${TAG_PATTERN} ]] || die "not a valid image tag: '${TAG}'"
[[ "${PORT}" =~ ^[0-9]+$ ]] || die "CLEW_EVERYTHING_PORT is not a port: '${PORT}'"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "${ROOT}"

HTTP_IMAGE="${HTTP_REPO}:${TAG}"
STDIO_IMAGE="${STDIO_REPO}:${TAG}"
BASE_URL="http://127.0.0.1:${PORT}/mcp"
OUT="${ROOT}/target/test-images"
MAVEN_REPO_ARGS=(-Dmaven.repo.local="${ROOT}/target/native-m2" -Dmaven.repo.local.tail="${HOME}/.m2/repository")
INSTALL_TMP="$(mktemp)"

command -v docker >/dev/null 2>&1 || die "docker is not on the path"
docker info >/dev/null 2>&1 || die "no reachable Docker daemon"

# Prints the IDs of the running containers made from either image under test.
image_containers() {
  docker ps -q --filter "ancestor=${HTTP_IMAGE}" --filter "ancestor=${STDIO_IMAGE}" 2>/dev/null || true
}

# On any exit: the HTTP container by name, and any container of either image, such as a stdio
# container whose docker CLI was killed mid-test.
cleanup() {
  rm -f "${INSTALL_TMP}"
  docker stop "${CONTAINER}" >/dev/null 2>&1 || true
  local id
  image_containers | while read -r id; do
    docker stop "${id}" >/dev/null 2>&1 || true
  done
}
trap cleanup EXIT
trap 'exit 130' INT TERM HUP

# Prints "passed/run" from the last failsafe summary line in a log, or a dash.
failsafe_counts() {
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

# Succeeds when a "passed/run" count ran tests and every one passed: nothing here skips, so a
# skipped test (a seam property that never reached the forked JVM, say) is a failure too.
all_passed() {
  [[ "$1" == */* && "${1#*/}" -gt 0 && "${1%/*}" -eq "${1#*/}" ]]
}

# Prints the HTTP status of a server/discover request, or 000 if nothing answered.
discover_status() {
  curl -s -o /dev/null -w '%{http_code}' --max-time 2 -X POST "${BASE_URL}" \
    -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' \
    -H "MCP-Protocol-Version: ${PROTOCOL_VERSION}" -H 'Mcp-Method: server/discover' \
    -d "${DISCOVER_REQUEST}" || true
}

# Waits until the container answers server/discover with 200; fails if it stops first or takes
# longer than READY_TIMEOUT_SECONDS.
await_discover() {
  local deadline=$((SECONDS + READY_TIMEOUT_SECONDS))
  until [[ "$(discover_status)" == 200 ]]; do
    [[ "$(docker inspect -f '{{.State.Running}}' "${CONTAINER}" 2>/dev/null || true)" == true ]] ||
      { echo "The container stopped during startup." >&2; return 1; }
    ((SECONDS < deadline)) || { echo "No 200 on server/discover after ${READY_TIMEOUT_SECONDS}s." >&2; return 1; }
    sleep 0.2
  done
}

# Runs one IT module against an image; its log is $1, the rest are the module and its properties.
run_it() {
  local log="$1"
  shift
  ./mvnw -B "${MAVEN_REPO_ARGS[@]}" verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false \
    -Dfailsafe.failIfNoSpecifiedTests=false -Dexamples.skipITs=false "$@" >"${log}" 2>&1
}

image_size() {
  local bytes
  bytes="$(docker image inspect -f '{{.Size}}' "$1" 2>/dev/null || true)"
  if [[ -n "${bytes}" ]]; then
    printf '%d MiB' $((bytes / 1048576))
  else
    printf -- '-'
  fi
}

# ---------------------------------------------------------------------------------------------
# Install the reactor modules the two apps need, then build the images.
# ---------------------------------------------------------------------------------------------
echo "Installing the reactor modules for the two apps into target/native-m2"
# clean wipes the root target, where the logs live, so this output is moved there afterwards.
install_status=0
./mvnw -B -q "${MAVEN_REPO_ARGS[@]}" clean install -DskipTests -DskipITs \
  -pl "${HTTP_APP},${STDIO_APP}" -am >"${INSTALL_TMP}" 2>&1 || install_status=$?
mkdir -p "${OUT}"
cp "${INSTALL_TMP}" "${OUT}/install.log"
if [[ ${install_status} -ne 0 ]]; then
  echo "The reactor install failed. Log: ${OUT}/install.log; last 30 lines:" >&2
  tail -n 30 "${OUT}/install.log" >&2
  exit 1
fi

if [[ "${SKIP_BUILD}" == true ]]; then
  for image in "${HTTP_IMAGE}" "${STDIO_IMAGE}"; do
    docker image inspect "${image}" >/dev/null 2>&1 || die "--skip-build: ${image} is not loaded"
  done
else
  for app in "${HTTP_APP}" "${STDIO_APP}"; do
    log="${OUT}/build-$(basename "${app}").log"
    echo "Building the ${app} image (tag ${TAG}). Log: ${log}"
    # -DskipNativeBuild=true: the builder compiles the native image, so the native profile's own
    # compile-no-fork (which needs GraalVM on the host) is skipped. No -am: build-image would
    # run in every library module.
    if ! ./mvnw -B "${MAVEN_REPO_ARGS[@]}" -Pnative -pl "${app}" spring-boot:build-image -DskipTests \
      -DskipNativeBuild=true -Deverything.image.tag="${TAG}" >"${log}" 2>&1; then
      echo "The ${app} image build failed; last 30 lines:" >&2
      tail -n 30 "${log}" >&2
      exit 1
    fi
  done
fi

# ---------------------------------------------------------------------------------------------
# HTTP: start the container, run EverythingHttpRemoteIT against it, stop it.
# ---------------------------------------------------------------------------------------------
status=0
http_counts="-"
http_log="${OUT}/it-http.log"
if docker container inspect "${CONTAINER}" >/dev/null 2>&1; then
  die "A container named ${CONTAINER} already exists; remove it first (docker rm -f ${CONTAINER})."
fi
[[ "$(discover_status)" == 000 ]] || die "Port ${PORT} is already in use; set CLEW_EVERYTHING_PORT to a free port."

echo "Testing ${HTTP_IMAGE} on port ${PORT}. Log: ${http_log}"
docker run -d --rm --name "${CONTAINER}" -p "127.0.0.1:${PORT}:8080" "${HTTP_IMAGE}" >/dev/null
if await_discover; then
  run_it "${http_log}" -pl "${HTTP_APP}" -Dit.test=EverythingHttpRemoteIT \
    -Dclew.everything.http.url="${BASE_URL}" || status=1
  http_counts="$(failsafe_counts "${http_log}")"
else
  status=1
fi
docker logs "${CONTAINER}" >"${OUT}/http-container.log" 2>&1 || true
docker stop "${CONTAINER}" >/dev/null 2>&1 || status=1

# ---------------------------------------------------------------------------------------------
# stdio: EverythingStdioIT launches each server as `docker run -i --rm <image>`, as a client
# would. Afterwards no container of that image may still be running.
# ---------------------------------------------------------------------------------------------
stdio_log="${OUT}/it-stdio.log"
echo "Testing ${STDIO_IMAGE} over docker run -i --rm. Log: ${stdio_log}"
run_it "${stdio_log}" -pl "${STDIO_APP}" -Dit.test=EverythingStdioIT \
  -Dclew.everything.stdio.command="docker run -i --rm ${STDIO_IMAGE}" || status=1
stdio_counts="$(failsafe_counts "${stdio_log}")"

leftover=""
deadline=$((SECONDS + EXIT_TIMEOUT_SECONDS))
while :; do
  leftover="$(docker ps -q --filter "ancestor=${STDIO_IMAGE}")"
  [[ -n "${leftover}" && ${SECONDS} -lt ${deadline} ]] || break
  sleep 1
done
if [[ -n "${leftover}" ]]; then
  echo "A ${STDIO_IMAGE} container is still running ${EXIT_TIMEOUT_SECONDS}s after its IT: $(tr '\n' ' ' <<<"${leftover}")" >&2
  status=1
fi

# ---------------------------------------------------------------------------------------------
# Summary.
# ---------------------------------------------------------------------------------------------
for counts in "${http_counts}" "${stdio_counts}"; do
  all_passed "${counts}" || status=1
done
echo
echo "clew everything images (tag ${TAG}, $(uname -m))"
printf '  %-48s %-10s %s\n' "Image" "Tests" "Size"
printf '  %-48s %-10s %s\n' "${HTTP_IMAGE}" "${http_counts}" "$(image_size "${HTTP_IMAGE}")"
printf '  %-48s %-10s %s\n' "${STDIO_IMAGE}" "${stdio_counts}" "$(image_size "${STDIO_IMAGE}")"
if [[ ${status} -ne 0 ]]; then
  echo "FAILED: an IT run failed, skipped or ran no tests, or a container was left running. Logs: ${OUT}" >&2
  exit 1
fi
echo "PASSED"
