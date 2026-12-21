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

import { readdirSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { defineConfig, devices } from "@playwright/test";

// Ports: 8094 is clew apps' own here; 8093 and 8095 are basic-host and its sandbox (never its
// defaults 8080 and 8081).
const SERVER_PORT = 8094;
const HOST_PORT = 8093;
const SANDBOX_PORT = 8095;
const HOST = `http://localhost:${HOST_PORT}`;

const here = dirname(fileURLToPath(import.meta.url));
// The build the map view's e2e makes: one copy of basic-host serves both.
const basicHost = join(here, "..", "..", "everything", "everything-e2e", "ext-apps", "examples", "basic-host");

/** The apps jar that `./mvnw package` built; there must be exactly one. */
function serverJar(): string {
  const target = join(here, "..", "target");
  let jars: string[] = [];
  try {
    jars = readdirSync(target).filter(
      (name) => /^example-apps-.*\.jar$/.test(name) && !name.endsWith(".original"),
    );
  } catch {
    // No target folder: reported below.
  }
  if (jars.length !== 1) {
    throw new Error(
      `Expected one example-apps jar in ${target}, found ${jars.length}. Build it with` +
        " ./mvnw -pl examples/apps -am package -DskipTests",
    );
  }
  return join(target, jars[0]);
}

export default defineConfig({
  testDir: "./tests",
  forbidOnly: !!process.env.CI,
  // No retries: a test that passes only on a second try is a failure, not a flake to hide.
  retries: 0,
  // The tests share one server and one host; each test has its own browser context.
  workers: 1,
  reporter: process.env.CI ? [["list"], ["html", { open: "never" }]] : "list",
  use: {
    baseURL: HOST,
    trace: "retain-on-failure",
    screenshot: "only-on-failure",
  },
  projects: [{ name: "chromium", use: { ...devices["Desktop Chrome"] } }],
  webServer: [
    {
      name: "clew apps",
      command:
        `java -jar "${serverJar()}" --server.port=${SERVER_PORT}` +
        ` --trailhead.cors.allowed-origins=${HOST}`,
      // Any answer means it listens: clew answers a GET with 405, which url would not accept.
      port: SERVER_PORT,
      reuseExistingServer: false,
      timeout: 60_000,
      stdout: "ignore",
      stderr: "pipe",
    },
    {
      name: "basic-host",
      command: "node serve.ts",
      cwd: basicHost,
      env: {
        HOST_PORT: String(HOST_PORT),
        SANDBOX_PORT: String(SANDBOX_PORT),
        SERVERS: JSON.stringify([`http://localhost:${SERVER_PORT}/mcp`]),
      },
      url: `${HOST}/index.html`,
      reuseExistingServer: false,
      timeout: 30_000,
      stdout: "ignore",
      stderr: "pipe",
    },
  ],
});
