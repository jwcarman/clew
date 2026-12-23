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


# Compares the request path's JMH benchmarks between two commits, on one machine: builds both, then
# runs them in turn, a round of each at a time, so that whatever else changes on the machine hits
# both alike. It keeps no history: the older commit is measured again every time.
#
# Usage: ./benchmark.sh [--base <ref>] [--rounds <n>] [--host <ssh-host>] [<benchmark regex>]
#
#   --base <ref>   Compare HEAD with this commit, one of its ancestors. The latest release tag by
#                  default.
#   --rounds <n>   How many times to run each commit's benchmarks (default 3). A round of all of
#                  them takes about 3 minutes for each commit.
#   --host <host>  Run on another machine over ssh (key-based: BatchMode is on), with mise's
#                  Liberica JDK 25. HEAD travels as a git bundle, which is cloned into a temporary
#                  directory under the remote home and deleted afterwards.
#
# Only committed code is measured. Use a machine that is doing nothing else. Prints the average time
# of each benchmark on both commits, and exits non-zero if one is more than 10% slower on HEAD.
#
# Needs git and, without --host, a JDK 25 on the path.

set -euo pipefail

SELF="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"
ROOT="$(dirname "${SELF}")"
cd "${ROOT}"

usage() {
  sed -n '/^# Usage:/,/^# Needs git/p' "${SELF}" | sed '$d' | sed 's/^# \{0,1\}//'
}

die() {
  echo "benchmark: $*" >&2
  exit 1
}

BASE=""
ROUNDS=3
HOST=""
PATTERN=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --base | --rounds | --host)
      [[ $# -ge 2 ]] || die "$1 needs a value"
      case "$1" in
        --base) BASE="$2" ;;
        --rounds) ROUNDS="$2" ;;
        --host) HOST="$2" ;;
      esac
      shift 2
      ;;
    -h | --help)
      usage
      exit 0
      ;;
    -*)
      usage >&2
      die "unknown option '$1'"
      ;;
    *)
      [[ -z "${PATTERN}" ]] || die "one benchmark regex at most"
      PATTERN="$1"
      shift
      ;;
  esac
done
[[ "${ROUNDS}" =~ ^[1-9][0-9]*$ ]] || die "--rounds needs a positive number, not '${ROUNDS}'"

BASE="${BASE:-$(git describe --tags --abbrev=0 HEAD)}"
BASE_COMMIT="$(git rev-parse --verify --quiet "${BASE}^{commit}")" || die "no such commit: ${BASE}"
HEAD_COMMIT="$(git rev-parse HEAD)"
git merge-base --is-ancestor "${BASE_COMMIT}" "${HEAD_COMMIT}" || die "${BASE} is not an ancestor of HEAD"
[[ "${BASE_COMMIT}" != "${HEAD_COMMIT}" ]] || die "HEAD is ${BASE}: nothing to compare"
[[ -z "$(git status --porcelain)" ]] || echo "Uncommitted changes are not measured" >&2

WORK=""
REMOTE_DIR=""
# The remote script travels on stdin and is run as a whole, so its commands read an empty stdin.
remote() { ssh -o BatchMode=yes "${HOST}" 'bash -l -c "$(cat)"'; }
# shellcheck disable=SC2329 # invoked through the trap
cleanup() {
  [[ -z "${WORK}" ]] || rm -rf "${WORK}"
  [[ -z "${REMOTE_DIR}" ]] || remote <<<"rm -rf '${REMOTE_DIR}'" ||
    echo "Could not delete ${HOST}:${REMOTE_DIR}" >&2
}
trap cleanup EXIT
trap 'exit 130' INT TERM HUP
WORK="$(mktemp -d)"

if [[ -n "${HOST}" ]]; then
  git bundle create -q "${WORK}/clew.bundle" HEAD || die "git bundle failed"
  REMOTE_DIR="$(remote <<<"mktemp -d \"\$HOME/clew-benchmark.XXXXXX\"")" ||
    die "could not reach ${HOST} over ssh (BatchMode: key authentication only)"
  scp -o BatchMode=yes -q "${WORK}/clew.bundle" "${HOST}:${REMOTE_DIR}/clew.bundle" || die "scp failed"
  status=0
  # ~/.local/bin is added for hosts that only activate mise in an interactive profile.
  remote <<<"export PATH=\"\$HOME/.local/bin:\$PATH\"
git clone -q '${REMOTE_DIR}/clew.bundle' '${REMOTE_DIR}/clew' && cd '${REMOTE_DIR}/clew' &&
mise exec java@liberica-25 -- ./benchmark.sh --base '${BASE_COMMIT}' --rounds '${ROUNDS}' $(printf '%q' "${PATTERN:-.}")" ||
    status=$?
  exit "${status}"
fi

build() { # commit, jar
  git -C "${WORK}/clew" checkout -q --detach "$1"
  (cd "${WORK}/clew" && ./mvnw -B -q -ntp -pl clew-benchmarks -am -DskipTests -DskipITs clean package) \
    >"${WORK}/build.log" 2>&1 || {
    tail -40 "${WORK}/build.log" >&2
    die "building $1 failed"
  }
  mv "${WORK}/clew/clew-benchmarks/target/clew-benchmarks.jar" "$2"
}

git clone -q --no-checkout "${ROOT}" "${WORK}/clew"
echo "Building ${BASE_COMMIT:0:8} and ${HEAD_COMMIT:0:8}"
build "${BASE_COMMIT}" "${WORK}/base.jar"
build "${HEAD_COMMIT}" "${WORK}/head.jar"

# The benchmark classes are compiled in a separate pass named by *Benchmark.java; one that slipped
# out of it would silently never run.
expected="$(grep -rh '^ *@Benchmark$' "${WORK}/clew/clew-benchmarks/src/main/java" | wc -l | tr -d ' ')"
listed="$(java -jar "${WORK}/head.jar" -l | grep -c '^org\.jwcarman\.')" || true
[[ "${expected}" -gt 0 && "${expected}" -eq "${listed}" ]] ||
  die "the sources have ${expected} benchmarks, the jar ${listed}"

for ((round = 1; round <= ROUNDS; round++)); do
  for side in base head; do
    echo "Round ${round} of ${ROUNDS}: ${side} (load $(uptime | sed 's/.*averages*: *//'))"
    java -jar "${WORK}/${side}.jar" "${PATTERN:-.}" -f 1 -rf csv -rff "${WORK}/${side}-${round}.csv" \
      >"${WORK}/run.log" 2>&1 || {
      tail -40 "${WORK}/run.log" >&2
      die "the ${side} benchmarks failed"
    }
  done
done

echo
awk -F, -v base="${BASE_COMMIT:0:8}" -v head="${HEAD_COMMIT:0:8}" '
  FNR == 1 { side = FILENAME ~ /base-[0-9]+\.csv$/ ? "base" : "head"; next }
  {
    name = $1; gsub(/"/, "", name); sub(/.*\.benchmarks\./, "", name)
    if (!(name in seen)) { seen[name] = 1; order[++names] = name }
    sum[name, side] += $5; runs[name, side]++
  }
  END {
    printf "%-72s %10s %10s %8s\n", "us/op", base, head, "change"
    for (i = 1; i <= names; i++) {
      name = order[i]
      if (!runs[name, "base"] || !runs[name, "head"]) {
        printf "%-72s %32s\n", name, "only in " (runs[name, "base"] ? base : head)
        continue
      }
      was = sum[name, "base"] / runs[name, "base"]
      now = sum[name, "head"] / runs[name, "head"]
      slower = now > was * 1.10
      failed = failed || slower
      printf "%-72s %10.3f %10.3f %+7.1f%%%s\n", name, was, now, (now / was - 1) * 100, slower ? "  SLOWER" : ""
    }
    exit failed
  }' "${WORK}"/base-*.csv "${WORK}"/head-*.csv
