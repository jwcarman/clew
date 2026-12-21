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

import { expect, test, type FrameLocator, type Page } from "@playwright/test";

/**
 * Calls a tool from basic-host's form, as a user would: the server is clew apps, the only one
 * configured. The form fills the input with the tool's defaults, so it is set after the tool.
 */
async function callTool(page: Page, tool: string, input: object = {}): Promise<void> {
  await page.goto("/index.html");
  await page.getByLabel("Tool").selectOption(tool);
  await page.getByLabel("Input").fill(JSON.stringify(input));
  await page.getByRole("button", { name: "Call Tool" }).click();
}

/** The view: basic-host's sandbox proxy (on its own origin) holds it in an inner frame. */
function view(page: Page): FrameLocator {
  return page.frameLocator("iframe").first().frameLocator("iframe").first();
}

test.describe("the trail card view in basic-host", () => {
  test("show_trail draws the profile", async ({ page }) => {
    await callTool(page, "show_trail", { name: "cinder-ridge" });
    const card = view(page);

    await expect(card.getByRole("heading", { name: "Cinder Ridge" })).toBeVisible();
    await expect(card.locator("#distance")).toHaveText("11 miles");
    await expect(card.locator("#climb")).toHaveText("3,040 ft");
    await expect(card.locator("#difficulty")).toHaveText("hard");
    await expect(card.getByRole("img", { name: /^Elevation profile in feet by mile\. Cinder Ridge/ }))
      .toBeVisible();
    const line = card.locator("#profile polyline");
    await expect(line).toHaveCount(1);
    expect(((await line.getAttribute("points")) ?? "").trim().split(" ")).toHaveLength(12);
  });

  test("comparing overlays a second trail", async ({ page }) => {
    await callTool(page, "show_trail", { name: "cinder-ridge" });
    const card = view(page);
    await expect(card.locator("#profile polyline")).toHaveCount(1);

    await card.getByLabel("Compare with").selectOption({ label: "Heron Marsh" });

    await expect(card.locator("#profile polyline")).toHaveCount(2);
    await expect(card.locator("#profile polyline.other")).toHaveCount(1);
    await expect(card.locator("#legend")).toContainText("Heron Marsh");
    await expect(card.getByRole("img", { name: /Heron Marsh/ })).toBeVisible();
  });

  test("the select is reachable by keyboard", async ({ page }) => {
    await callTool(page, "show_trail", { name: "cinder-ridge" });
    const card = view(page);
    const compare = card.getByLabel("Compare with");
    await expect(compare).toBeEnabled();

    // From the heading, the select is the next stop.
    await card.getByRole("heading", { name: "Cinder Ridge" }).click();
    await page.keyboard.press("Tab");
    await expect(compare).toBeFocused();
    // Typing a name picks the option, as the arrow keys do where a closed select takes them:
    // macOS opens the list on an arrow, which a headless shell cannot show.
    await page.keyboard.type("Heron");
    await expect(compare).toHaveValue("heron-marsh");
    await expect(card.locator("#profile polyline")).toHaveCount(2);
    await expect(card.locator("#legend")).toContainText("Heron Marsh");
  });
});
