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

import { App, applyDocumentTheme } from "@modelcontextprotocol/ext-apps";
import "./style.css";

/** One room, as clew everything's Labyrinth.Room. */
type Room = { id: string; name: string; exits: string[] };

/** The structured content of show_map, describe_room and enter_room: Labyrinth.MapView. */
type MapView = { rooms: Room[]; current?: string | null };

/** The parts of a tool result the view reads, before they are checked. */
type ToolResult = { isError?: boolean; structuredContent?: unknown };

const SVG = "http://www.w3.org/2000/svg";
const map = document.getElementById("map") as HTMLElement;
const status = document.getElementById("status") as HTMLElement;
const app = new App({ name: "clew-labyrinth-map", version: "1.0.0" });

/** The view from a tool result, or undefined when it carries none. */
function mapView(result: ToolResult): MapView | undefined {
  const content = result.structuredContent as { rooms?: unknown; current?: unknown } | undefined;
  const rooms = content?.rooms;
  if (result.isError || !Array.isArray(rooms)) {
    return undefined;
  }
  const current = content?.current;
  return { rooms: rooms as Room[], current: typeof current === "string" ? current : null };
}

/**
 * Where each room sits, from the data alone: its column is its distance in corridors from the
 * first room, and its row its place among the rooms at that distance. Positions are percentages.
 */
function layout(rooms: Room[]): Map<string, { x: number; y: number }> {
  const known = new Set(rooms.map((room) => room.id));
  const exits = new Map(rooms.map((room) => [room.id, room.exits.filter((id) => known.has(id))]));
  const placed = new Map<string, { x: number; y: number }>();
  if (rooms.length === 0) {
    return placed;
  }
  const depth = new Map<string, number>([[rooms[0].id, 0]]);
  const queue = [rooms[0].id];
  while (queue.length > 0) {
    const id = queue.shift() as string;
    for (const next of exits.get(id) ?? []) {
      if (!depth.has(next)) {
        depth.set(next, (depth.get(id) as number) + 1);
        queue.push(next);
      }
    }
  }
  // A room no corridor reaches goes in a column of its own, after the rest.
  const deepest = Math.max(0, ...depth.values());
  const columns: string[][] = [];
  for (const room of rooms) {
    const column = depth.get(room.id) ?? deepest + 1;
    (columns[column] ??= []).push(room.id);
  }
  const filled = columns.filter((column) => column !== undefined);
  filled.forEach((column, c) => {
    column.forEach((id, r) => {
      placed.set(id, {
        x: ((c + 0.5) / filled.length) * 100,
        y: ((r + 0.5) / column.length) * 100,
      });
    });
  });
  return placed;
}

function render(view: MapView): void {
  const where = layout(view.rooms);
  const current = view.rooms.find((room) => room.id === view.current);
  const svg = document.createElementNS(SVG, "svg");
  svg.setAttribute("aria-hidden", "true");
  svg.setAttribute("viewBox", "0 0 100 100");
  svg.setAttribute("preserveAspectRatio", "none");
  const buttons: HTMLButtonElement[] = [];
  for (const room of view.rooms) {
    const from = where.get(room.id);
    for (const exit of room.exits) {
      const to = where.get(exit);
      // Each corridor once: drawn from the room whose id sorts first.
      if (from && to && room.id < exit) {
        const line = document.createElementNS(SVG, "line");
        line.setAttribute("x1", String(from.x));
        line.setAttribute("y1", String(from.y));
        line.setAttribute("x2", String(to.x));
        line.setAttribute("y2", String(to.y));
        line.setAttribute("vector-effect", "non-scaling-stroke");
        const lit = current !== undefined && (room.id === current.id || exit === current.id);
        line.setAttribute("class", lit ? "corridor lit" : "corridor");
        svg.append(line);
      }
    }
    const button = document.createElement("button");
    button.type = "button";
    button.className = "room";
    button.textContent = room.name;
    button.style.left = `${from?.x ?? 0}%`;
    button.style.top = `${from?.y ?? 0}%`;
    button.setAttribute("aria-label", `Enter ${room.name}`);
    if (room.id === current?.id) {
      button.setAttribute("aria-current", "location");
    }
    button.addEventListener("click", () => void enter(room));
    buttons.push(button);
  }
  map.replaceChildren(svg, ...buttons);
  status.textContent = current
    ? `You are in the ${current.name}. Exits: ${current.exits
        .map((id) => view.rooms.find((room) => room.id === id)?.name ?? id)
        .join(", ")}.`
    : `The labyrinth has ${view.rooms.length} rooms. Choose one to enter it.`;
}

/** Shows a result's view, or says why there is none. */
function show(result: ToolResult): void {
  const view = mapView(result);
  if (view) {
    render(view);
  } else {
    status.textContent = "The map could not be drawn from that result.";
  }
}

/** Asks the server, through the host, to enter a room: the app-only tool enter_room. */
async function enter(room: Room): Promise<void> {
  status.textContent = `Entering the ${room.name}…`;
  try {
    show(await app.callServerTool({ name: "enter_room", arguments: { room: room.id } }));
  } catch {
    status.textContent = `The way to the ${room.name} is blocked: the host refused the call.`;
  }
}

// Handlers first, so no notification sent during the handshake is missed.
app.addEventListener("toolresult", show);
app.addEventListener("hostcontextchanged", (context) => {
  if (context.theme) {
    applyDocumentTheme(context.theme);
  }
});

await app.connect();
const theme = app.getHostContext()?.theme;
if (theme) {
  applyDocumentTheme(theme);
}
