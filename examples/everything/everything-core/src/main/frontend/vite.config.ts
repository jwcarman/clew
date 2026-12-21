///
/// Copyright © 2026 James Carman
///
/// Licensed under the Apache License, Version 2.0 (the "License");
/// you may not use this file except in compliance with the License.
/// You may obtain a copy of the License at
///
///     http://www.apache.org/licenses/LICENSE-2.0
///
/// Unless required by applicable law or agreed to in writing, software
/// distributed under the License is distributed on an "AS IS" BASIS,
/// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
/// See the License for the specific language governing permissions and
/// limitations under the License.
///

import { defineConfig } from "vite";
import { viteSingleFile } from "vite-plugin-singlefile";
import { thirdPartyNotices } from "./third-party-notices";

// One self-contained file, every script and style inlined, written where clew looks for the view
// ui://labyrinth/map: ui/labyrinth/map.html on the classpath. The built file is committed, so the
// server's build needs no Node; the Maven profile "frontend" rebuilds it. Paths are relative to
// this folder, where the build runs.
export default defineConfig({
  // The notices are added before vite-plugin-singlefile inlines the script (its hook runs last).
  plugins: [thirdPartyNotices(), viteSingleFile()],
  build: {
    outDir: "../resources/ui/labyrinth",
    emptyOutDir: false,
    // A single file has no chunks to preload, so the preload polyfill would be dead weight.
    modulePreload: { polyfill: false },
    rolldownOptions: { input: "map.html" },
  },
});
