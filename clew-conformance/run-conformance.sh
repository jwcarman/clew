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

# Builds the conformance app, starts it on port 8081 (or $CLEW_CONFORMANCE_PORT),
# runs the official MCP conformance suite
# against it (the active pass, the draft pass, the tasks extension pass, then the Skills extension
# pass), stops it, and exits non-zero if any pass fails. Run it from anywhere.
#
# With CLEW_CONFORMANCE_BINARY set to a native image of the app (./mvnw -Pnative -pl
# clew-conformance -am package), it skips the jar build and starts that binary instead, with the
# same arguments. A relative path is resolved from the repository root, where the script runs.
#
# To list the scenarios:
#   npx @modelcontextprotocol/conformance@0.2.0 list --server --spec-version 2026-07-28

set -euo pipefail

SUITE_VERSION="0.2.0"
SPEC_VERSION="2026-07-28"
# The tasks extension's scenarios (io.modelcontextprotocol/tasks, SEP-2663). They are not on the
# spec timeline, so the active pass skips them; the tasks pass runs each one by name.
TASKS_SCENARIOS=(
  tasks-lifecycle
  tasks-capability-negotiation
  tasks-wire-fields
  tasks-request-state-removal
  tasks-mrtr-input
  tasks-request-headers
  tasks-dispatch-and-envelope
  tasks-status-notifications
  tasks-required-task-error
  tasks-mrtr-composition
)
# The Skills extension's scenarios (io.modelcontextprotocol/skills, SEP-2640), run by name like the
# tasks scenarios.
SKILLS_SCENARIOS=(
  sep-2640-skills-enumeration
  sep-2640-skills-manifest
  sep-2640-skills-directory
)
PORT="${CLEW_CONFORMANCE_PORT:-8081}"
URL="http://127.0.0.1:${PORT}/mcp"
READY_TIMEOUT_SECONDS=60

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT}"

LOG="${ROOT}/clew-conformance/target/conformance-app.log"
APP_PID=""

stop_app() {
  if [[ -n "${APP_PID}" ]] && kill -0 "${APP_PID}" 2>/dev/null; then
    kill "${APP_PID}" 2>/dev/null || true
    wait "${APP_PID}" 2>/dev/null || true
  fi
}
trap stop_app EXIT

if [[ -n "${CLEW_CONFORMANCE_BINARY:-}" ]]; then
  if [[ ! -x "${CLEW_CONFORMANCE_BINARY}" ]]; then
    echo "CLEW_CONFORMANCE_BINARY is not an executable file: ${CLEW_CONFORMANCE_BINARY}" >&2
    exit 1
  fi
  APP=("${CLEW_CONFORMANCE_BINARY}")
else
  echo "Building the conformance app..."
  ./mvnw -q -pl clew-conformance -am package -DskipTests

  # The Spring Boot repackaged jar, whatever the version; the plain jar is kept beside it as
  # *.jar.original, and attached sources, javadoc or test jars are skipped.
  JARS=()
  for candidate in "${ROOT}"/clew-conformance/target/clew-conformance-*.jar; do
    case "${candidate}" in
      *-sources.jar | *-javadoc.jar | *-tests.jar) ;;
      *) [[ -f "${candidate}" ]] && JARS+=("${candidate}") ;;
    esac
  done
  if [[ "${#JARS[@]}" -ne 1 ]]; then
    echo "Expected one clew-conformance jar in clew-conformance/target, found ${#JARS[@]}" >&2
    exit 1
  fi
  APP=(java -jar "${JARS[0]}")
fi

if curl -s --max-time 2 -o /dev/null "http://127.0.0.1:${PORT}/"; then
  echo "Port ${PORT} is already in use; stop whatever is listening there first." >&2
  exit 1
fi

# The key that seals requestState tokens: generated per run unless the caller supplies one. Spring's
# relaxed binding maps it to clew.encryption.active-key.
if [[ -z "${CLEW_ENCRYPTION_ACTIVE_KEY:-}" ]]; then
  if ! command -v openssl >/dev/null 2>&1; then
    echo "openssl is required to generate an encryption key; install it or set CLEW_ENCRYPTION_ACTIVE_KEY." >&2
    exit 1
  fi
  CLEW_ENCRYPTION_ACTIVE_KEY="$(openssl rand -base64 32)"
fi
export CLEW_ENCRYPTION_ACTIVE_KEY

echo "Starting the conformance app on port ${PORT} (log: ${LOG})..."
"${APP[@]}" --server.port="${PORT}" --server.address=127.0.0.1 >"${LOG}" 2>&1 &
APP_PID=$!

# Any HTTP answer means the server is up: a bare GET on the endpoint gets 405.
ready=false
for _ in $(seq 1 "${READY_TIMEOUT_SECONDS}"); do
  if ! kill -0 "${APP_PID}" 2>/dev/null; then
    echo "The conformance app exited during startup; see ${LOG}" >&2
    exit 1
  fi
  if curl -s --max-time 2 -o /dev/null "${URL}"; then
    ready=true
    break
  fi
  sleep 1
done
if [[ "${ready}" != true ]]; then
  echo "The conformance app was not ready after ${READY_TIMEOUT_SECONDS}s; see ${LOG}" >&2
  exit 1
fi

active_status=0
npx --yes "@modelcontextprotocol/conformance@${SUITE_VERSION}" server \
  --url "${URL}" \
  --spec-version "${SPEC_VERSION}" \
  --expected-failures clew-conformance/expected-failures.yaml || active_status=$?

draft_status=0
npx --yes "@modelcontextprotocol/conformance@${SUITE_VERSION}" server \
  --url "${URL}" \
  --spec-version "${SPEC_VERSION}" \
  --suite draft \
  --expected-failures clew-conformance/expected-failures-draft.yaml || draft_status=$?

# Extension scenarios take no --spec-version: they are not applicable at a dated revision.
tasks_status=0
failed_tasks=()
for scenario in "${TASKS_SCENARIOS[@]}"; do
  if ! npx --yes "@modelcontextprotocol/conformance@${SUITE_VERSION}" server \
    --url "${URL}" \
    --scenario "${scenario}" \
    --expected-failures clew-conformance/expected-failures-tasks.yaml; then
    tasks_status=1
    failed_tasks+=("${scenario}")
  fi
done

skills_status=0
failed_skills=()
for scenario in "${SKILLS_SCENARIOS[@]}"; do
  if ! npx --yes "@modelcontextprotocol/conformance@${SUITE_VERSION}" server \
    --url "${URL}" \
    --scenario "${scenario}" \
    --expected-failures clew-conformance/expected-failures-skills.yaml; then
    skills_status=1
    failed_skills+=("${scenario}")
  fi
done

echo "Active suite exit status: ${active_status}; draft suite exit status: ${draft_status};" \
  "tasks suite exit status: ${tasks_status}; skills suite exit status: ${skills_status}"
if [[ "${#failed_tasks[@]}" -gt 0 ]]; then
  echo "Tasks scenarios that failed: ${failed_tasks[*]}" >&2
fi
if [[ "${#failed_skills[@]}" -gt 0 ]]; then
  echo "Skills scenarios that failed: ${failed_skills[*]}" >&2
fi
if [[ "${active_status}" -ne 0 || "${draft_status}" -ne 0 || "${tasks_status}" -ne 0 \
  || "${skills_status}" -ne 0 ]]; then
  exit 1
fi
