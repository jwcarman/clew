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

import { readFileSync } from "node:fs";
import { join } from "node:path";
import type { Plugin } from "vite";

/** One bundled package, as its package.json and LICENSE file describe it. */
type Bundled = { name: string; version: string; license: string; text: string };

/** The package directory a module id lies in, or undefined for the app's own modules. */
function packageDir(id: string): string | undefined {
  const match = /^(.*\/node_modules\/(?:@[^/]+\/)?[^/]+)\//.exec(id.replaceAll("\\", "/"));
  return match?.[1];
}

function describe(dir: string): Bundled {
  const pkg = JSON.parse(readFileSync(join(dir, "package.json"), "utf8")) as {
    name: string;
    version: string;
    license: string;
  };
  // Every package bundled today ships a LICENSE file; one without it fails the build, so a
  // notice can never be dropped silently.
  const text = readFileSync(join(dir, "LICENSE"), "utf8").replaceAll("\r\n", "\n").trim();
  return { name: pkg.name, version: pkg.version, license: pkg.license, text };
}

/**
 * Puts the license notices of every third-party package in the bundle at the top of its script,
 * as a legal comment: the packages come from the build's module graph, and packages sharing one
 * LICENSE text share one copy of it. Runs before vite-plugin-singlefile inlines the script.
 */
export function thirdPartyNotices(): Plugin {
  return {
    name: "clew-third-party-notices",
    apply: "build",
    generateBundle(_options, bundle) {
      for (const chunk of Object.values(bundle)) {
        if (chunk.type !== "chunk") {
          continue;
        }
        const dirs = new Set(
          chunk.moduleIds.map(packageDir).filter((dir): dir is string => dir !== undefined),
        );
        if (dirs.size === 0) {
          continue;
        }
        const byText = new Map<string, Bundled[]>();
        [...dirs]
          .map(describe)
          .sort((a, b) => (a.name < b.name ? -1 : 1))
          .forEach((pkg) => byText.set(pkg.text, [...(byText.get(pkg.text) ?? []), pkg]));
        const sections = [...byText].map(
          ([text, pkgs]) =>
            pkgs.map((pkg) => `${pkg.name} ${pkg.version} (${pkg.license})`).join("\n") +
            "\n\n" +
            text,
        );
        const body = ["Third-party software in this file, and its licenses:", ...sections]
          .join("\n\n")
          .replaceAll("*/", "* /");
        const comment = `/*!\n${body
          .split("\n")
          .map((line) => (line ? ` * ${line}` : " *"))
          .join("\n")}\n */\n`;
        chunk.code = comment + chunk.code;
      }
    },
  };
}
