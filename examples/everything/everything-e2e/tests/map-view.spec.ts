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

/** Every room of the labyrinth, in the server's order. */
const ROOMS = [
  "Entrance",
  "Hall of Echoes",
  "Gallery of Masks",
  "Sunken Stair",
  "Well of Stars",
  "Bronze Door",
  "Bull Court",
  "Minotaur's Den",
];

/** The thread from the entrance to the Minotaur's Den, room by room. */
const TO_THE_DEN = [
  "Entrance",
  "Hall of Echoes",
  "Gallery of Masks",
  "Bronze Door",
  "Bull Court",
  "Minotaur's Den",
];

/**
 * Calls a tool from basic-host's form, as a user would: the server is clew everything, the only one
 * configured. The form fills the input with the tool's defaults, so it is set after the tool.
 */
async function callTool(page: Page, tool: string, input: object = {}): Promise<void> {
  await page.goto("/index.html");
  await page.getByLabel("Tool").selectOption(tool);
  await page.getByLabel("Input").fill(JSON.stringify(input));
  await page.getByRole("button", { name: "Call Tool" }).click();
}

/**
 * Lists the app-only tools in basic-host's form, as the MCP Inspector lists them; basic-host hides
 * them, so their visibility is changed on the way from the server.
 */
async function listAppOnlyTools(page: Page): Promise<void> {
  await page.route("**/mcp", async (route) => {
    if (!route.request().postData()?.includes('"tools/list"')) {
      await route.continue();
      return;
    }
    const response = await route.fetch();
    const body = await response.text();
    await route.fulfill({
      response,
      body: body.replaceAll('"visibility":["app"]', '"visibility":["app","model"]'),
    });
  });
}

/** The view: basic-host's sandbox proxy (on its own origin) holds it in an inner frame. */
function view(page: Page): FrameLocator {
  return page.frameLocator("iframe").first().frameLocator("iframe").first();
}

function room(map: FrameLocator, name: string) {
  return map.getByRole("button", { name: `Enter ${name}`, exact: true });
}

/**
 * Checks that Ariadne's thread runs along {@code path}: one {@code line.thread} per corridor, in
 * order, each from one room's place on the map to the next one's.
 */
async function expectThread(map: FrameLocator, path: string[]): Promise<void> {
  const threads = map.locator("line.thread");
  // Laid one corridor at a time.
  await expect(threads).toHaveCount(path.length - 1);
  const where = new Map<string, { x: number; y: number }>();
  for (const name of path) {
    const style = await room(map, name).evaluate((button: HTMLElement) => ({
      x: parseFloat(button.style.left),
      y: parseFloat(button.style.top),
    }));
    where.set(name, style);
  }
  for (let i = 0; i < path.length - 1; i++) {
    const line = await threads.nth(i).evaluate((element: Element) => ({
      x1: Number(element.getAttribute("x1")),
      y1: Number(element.getAttribute("y1")),
      x2: Number(element.getAttribute("x2")),
      y2: Number(element.getAttribute("y2")),
    }));
    const from = where.get(path[i])!;
    const to = where.get(path[i + 1])!;
    const corridor = `${path[i]} → ${path[i + 1]}`;
    expect(line.x1, corridor).toBeCloseTo(from.x, 2);
    expect(line.y1, corridor).toBeCloseTo(from.y, 2);
    expect(line.x2, corridor).toBeCloseTo(to.x, 2);
    expect(line.y2, corridor).toBeCloseTo(to.y, 2);
  }
}

test.describe("the labyrinth map view in basic-host", () => {
  test("show_map renders every room with the entrance current", async ({ page }) => {
    await callTool(page, "show_map");
    const map = view(page);

    await expect(map.getByRole("heading", { name: "The labyrinth" })).toBeVisible();
    await expect(map.getByRole("button", { name: /^Enter / })).toHaveText(ROOMS);
    await expect(room(map, "Entrance")).toHaveAttribute("aria-current", "location");
    await expect(map.locator("[aria-current]")).toHaveCount(1);
    await expect(map.getByRole("status")).toHaveText("You are in the Entrance. Exits: Hall of Echoes.");
  });

  test("clicking a room enters it and unwinds the thread to it", async ({ page }) => {
    await callTool(page, "show_map");
    const map = view(page);

    await room(map, "Minotaur's Den").click();

    await expect(map.getByRole("status")).toHaveText(
      "You are in the Minotaur's Den. Exits: Bull Court.",
    );
    await expect(room(map, "Minotaur's Den")).toHaveAttribute("aria-current", "location");
    await expectThread(map, TO_THE_DEN);
  });

  test("a room is entered from the keyboard too", async ({ page }) => {
    await callTool(page, "show_map");
    const map = view(page);
    const den = room(map, "Minotaur's Den");

    await den.focus();
    await expect(den).toBeFocused();
    await den.press("Enter");

    await expect(map.getByRole("status")).toHaveText(
      "You are in the Minotaur's Den. Exits: Bull Court.",
    );
    await expect(room(map, "Minotaur's Den")).toHaveAttribute("aria-current", "location");
    await expectThread(map, TO_THE_DEN);
  });

  test("describe_room from the host renders the view with that room current", async ({ page }) => {
    await callTool(page, "describe_room", { room: "bull-court" });
    const map = view(page);

    await expect(map.getByRole("button", { name: /^Enter / })).toHaveText(ROOMS);
    await expect(room(map, "Bull Court")).toHaveAttribute("aria-current", "location");
    await expect(map.locator("[aria-current]")).toHaveCount(1);
    await expect(map.getByRole("status")).toHaveText(
      "You are in the Bull Court. Exits: Bronze Door, Minotaur's Den.",
    );
    await expectThread(map, TO_THE_DEN.slice(0, -1));
  });

  test("unwind_thread opened by itself draws the map and the thread", async ({ page }) => {
    await listAppOnlyTools(page);
    await callTool(page, "unwind_thread", { room: "minotaurs-den" });
    const map = view(page);

    await expect(map.getByRole("button", { name: /^Enter / })).toHaveText(ROOMS);
    await expect(room(map, "Minotaur's Den")).toHaveAttribute("aria-current", "location");
    await expect(map.getByRole("status")).toHaveText(
      "You are in the Minotaur's Den. Exits: Bull Court.",
    );
    await expectThread(map, TO_THE_DEN);
  });
});
