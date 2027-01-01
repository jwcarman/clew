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

/** The structured content of show_map and describe_room: Labyrinth.MapView. */
type MapView = { rooms: Room[]; current?: string | null };

/** The parts of a tool result the view reads, before they are checked. */
type ToolResult = {
  isError?: boolean;
  content?: { type: string; text?: string }[];
  structuredContent?: unknown;
};

/** A point on the map, in percent of its width and height. */
type Point = { x: number; y: number };

const SVG = "http://www.w3.org/2000/svg";
const map = document.getElementById("map") as HTMLElement;
const status = document.getElementById("status") as HTMLElement;
const app = new App({ name: "clew-labyrinth-map", version: "1.0.0" });
const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
/** The delay between two corridors of the thread, when motion is welcome. */
const STEP_MS = 180;

/** What is drawn now, so a thread can be laid over it. */
let drawn: { svg: SVGSVGElement; where: Map<string, Point> } | undefined;
/** Counts clicks and results, so an answer that arrives after a newer one is dropped. */
let generation = 0;

/** Whether a value from a tool result is a room, with everything the map draws. */
function isRoom(value: unknown): value is Room {
  const room = value as Partial<Record<keyof Room, unknown>> | null | undefined;
  return (
    typeof room?.id === "string" && typeof room.name === "string" && Array.isArray(room.exits)
  );
}

/** The view from a tool result, or undefined when it carries none. */
function mapView(result: ToolResult): MapView | undefined {
  const content = result.structuredContent as { rooms?: unknown; current?: unknown } | undefined;
  const rooms = content?.rooms;
  if (result.isError || !Array.isArray(rooms) || !rooms.every(isRoom)) {
    return undefined;
  }
  const current = content?.current;
  return { rooms, current: typeof current === "string" ? current : null };
}

/** The room ids in a result of unwind_thread, or undefined when it carries no thread. */
function threadPath(result: ToolResult): string[] | undefined {
  const rooms = (result.structuredContent as { rooms?: unknown } | undefined)?.rooms;
  return !result.isError &&
    Array.isArray(rooms) &&
    rooms.length > 0 &&
    rooms.every((id) => typeof id === "string")
    ? rooms
    : undefined;
}

/**
 * Where each room sits, from the data alone: its column is its distance in corridors from the
 * first room, and its row its place among the rooms at that distance. Positions are percentages.
 */
function layout(rooms: Room[]): Map<string, Point> {
  const known = new Set(rooms.map((room) => room.id));
  const exits = new Map(rooms.map((room) => [room.id, room.exits.filter((id) => known.has(id))]));
  const placed = new Map<string, Point>();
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
        svg.append(corridor(from, to, "corridor"));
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
  drawn = { svg, where };
  status.textContent = current
    ? `You are in the ${current.name}. Exits: ${current.exits
        .map((id) => view.rooms.find((room) => room.id === id)?.name ?? id)
        .join(", ")}.`
    : `The labyrinth has ${view.rooms.length} rooms. Choose one to enter it.`;
}

function corridor(from: Point, to: Point, className: string): SVGLineElement {
  const line = document.createElementNS(SVG, "line");
  line.setAttribute("x1", String(from.x));
  line.setAttribute("y1", String(from.y));
  line.setAttribute("x2", String(to.x));
  line.setAttribute("y2", String(to.y));
  line.setAttribute("vector-effect", "non-scaling-stroke");
  line.setAttribute("class", className);
  return line;
}

/**
 * Lays Ariadne's thread along {@code rooms}, room ids from the entrance on: one corridor at a time,
 * or all at once when the user prefers reduced motion. A newer click or result stops it.
 */
function unwind(rooms: string[], turn: number): void {
  if (!drawn) {
    return;
  }
  const { svg, where } = drawn;
  const points = rooms.map((id) => where.get(id)).filter((p): p is Point => p !== undefined);
  points.slice(1).forEach((to, i) => {
    const lay = () => {
      if (turn === generation && drawn?.svg === svg) {
        svg.append(corridor(points[i], to, "thread"));
      }
    };
    if (reducedMotion.matches) {
      lay();
    } else {
      setTimeout(lay, (i + 1) * STEP_MS);
    }
  });
}

/** The text blocks of a result, joined: what a tool error says. */
function text(result: ToolResult): string {
  return (result.content ?? [])
    .filter((block) => block.type === "text" && typeof block.text === "string")
    .map((block) => block.text)
    .join(" ");
}

/**
 * Shows a result's view, or its error, and when a room is current asks the server, through the
 * host, for the thread to it: the app-only tool unwind_thread. {@code turn} is the generation the
 * result belongs to; a result from an older click than the latest is dropped.
 */
async function show(result: ToolResult, turn: number): Promise<void> {
  if (turn !== generation) {
    return;
  }
  const path = threadPath(result);
  if (path) {
    await follow(path, turn);
    return;
  }
  const view = mapView(result);
  if (!view) {
    status.textContent = result.isError
      ? text(result) || "The tool failed and said nothing."
      : "The map could not be drawn from that result.";
    return;
  }
  render(view);
  if (!view.current) {
    return;
  }
  try {
    const thread: ToolResult = await app.callServerTool({
      name: "unwind_thread",
      arguments: { room: view.current },
    });
    const path = threadPath(thread);
    if (turn !== generation) {
      return;
    }
    if (!path) {
      // Added to the room's announcement, not over it.
      status.append(` ${text(thread) || "The thread could not be unwound."}`);
      return;
    }
    unwind(path, turn);
  } catch {
    if (turn === generation) {
      status.append(" The host would not unwind the thread.");
    }
  }
}

/**
 * Shows a thread whose tool the host called by itself, as the MCP Inspector can: a thread has no
 * map to lie on, so the view asks for one with show_map and marks the room the thread leads to.
 */
async function follow(path: string[], turn: number): Promise<void> {
  try {
    const shown: ToolResult = await app.callServerTool({ name: "show_map", arguments: {} });
    if (turn !== generation) {
      return;
    }
    const view = mapView(shown);
    if (!view) {
      status.textContent = text(shown) || "The map could not be drawn from that result.";
      return;
    }
    render({ ...view, current: path[path.length - 1] });
    unwind(path, turn);
  } catch {
    if (turn === generation) {
      status.textContent = "The map could not be drawn: the host refused the call.";
    }
  }
}

/** Enters a room: the model's own tool describe_room, which the view reuses, then the thread. */
async function enter(room: Room): Promise<void> {
  // Taken before the call, so a slower answer to an earlier click cannot draw over this one.
  const turn = ++generation;
  status.textContent = `Entering the ${room.name}…`;
  try {
    const described = await app.callServerTool({
      name: "describe_room",
      arguments: { room: room.id },
    });
    await show(described, turn);
  } catch {
    if (turn === generation) {
      status.textContent = `The way to the ${room.name} is blocked: the host refused the call.`;
    }
  }
}

// Handlers first, so no notification sent during the handshake is missed.
app.addEventListener("toolresult", (result) => void show(result, ++generation));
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
