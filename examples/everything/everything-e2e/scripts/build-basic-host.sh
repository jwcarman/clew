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

# Builds basic-host, the MCP Apps reference host, into ext-apps/ (git-ignored; not a dot-folder,
# whose files basic-host's server refuses to send): ext-apps at a pinned commit, with PR #858
# merged (basic-host cannot speak MCP 2026-07-28 without it) and
# patches/basic-host-sandbox-port.patch applied (the sandbox on 8095, not the hard-coded 8081).
# Idempotent: a build of the same commits and patch is kept, and anything else is rebuilt.

set -euo pipefail

EXT_APPS_REPO="https://github.com/modelcontextprotocol/ext-apps.git"
EXT_APPS_COMMIT="28501ce9f6db6f3adf170915ebdbb2dac6915da3"
# refs/pull/858/head, "fix(basic-host): negotiate modern MCP versions over HTTP"
PR_858_HEAD="6ec1084b3e9f128b4b38761ddb07612f95131aa5"

here="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
patch="$here/patches/basic-host-sandbox-port.patch"
dir="$here/ext-apps"
stamp_file="$dir/.clew-build-stamp"
stamp="$EXT_APPS_COMMIT $PR_858_HEAD $(git hash-object "$patch")"

if [[ -f "$stamp_file" && "$(cat "$stamp_file")" == "$stamp" \
      && -f "$dir/examples/basic-host/dist/index.html" ]]; then
  echo "basic-host is already built at $EXT_APPS_COMMIT + #858 ($PR_858_HEAD)"
  exit 0
fi

echo "Building basic-host at $EXT_APPS_COMMIT + #858 ($PR_858_HEAD) in $dir"
rm -rf "$dir"
mkdir -p "$dir"
cd "$dir"
git init -q
git remote add origin "$EXT_APPS_REPO"
# Both commits by SHA, so a later push to the pull request cannot change what is built. Blobless:
# the merge needs the history, not every old file.
git fetch -q --filter=blob:none origin "$EXT_APPS_COMMIT" "$PR_858_HEAD"
git checkout -q --detach "$EXT_APPS_COMMIT"
git -c user.name=clew-e2e -c user.email=clew-e2e@localhost \
  merge -q --no-edit "$PR_858_HEAD"
git apply "$patch"

# The workspace root's prepare script builds the ext-apps package that basic-host imports.
HUSKY=0 npm ci --no-audit --no-fund
(cd examples/basic-host && npm run build)

echo "$stamp" > "$stamp_file"
echo "basic-host is built"
