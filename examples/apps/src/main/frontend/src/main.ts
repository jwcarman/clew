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

/** One point of the profile, as the example's ProfilePoint. */
type ProfilePoint = { mile: number; feet: number };

/** The structured content of show_trail: the example's TrailCard. */
type TrailCard = {
  id: string;
  name: string;
  region: string;
  miles: number;
  difficulty: string;
  climbFeet: number;
  profile: ProfilePoint[];
};

/** The parts of a tool result the view reads, before they are checked. */
type ToolResult = {
  isError?: boolean;
  content?: { type: string; text?: string }[];
  structuredContent?: unknown;
};

/** The trails the server knows, to compare with: the example's TrailCatalog, by id. */
const TRAILS = [
  { id: "fernhollow-loop", name: "Fernhollow Loop" },
  { id: "cinder-ridge", name: "Cinder Ridge" },
  { id: "heron-marsh", name: "Heron Marsh" },
  { id: "lantern-gap", name: "Lantern Gap" },
];

const SVG = "http://www.w3.org/2000/svg";
/** The chart's size in SVG units, and the room left for the axes' labels. */
const WIDTH = 600;
const HEIGHT = 240;
/** The plot's edges inside the chart, leaving room for the axes' labels. */
const LEFT = 64;
const RIGHT = WIDTH - 16;
const TOP = 12;
const BOTTOM = HEIGHT - 36;

const element = (id: string) => document.getElementById(id) as HTMLElement;
const nameHeading = element("name");
const region = element("region");
const distance = element("distance");
const climb = element("climb");
const difficulty = element("difficulty");
const profile = element("profile");
const legend = element("legend");
const status = element("status");
const compare = document.getElementById("compare") as HTMLSelectElement;
const app = new App({ name: "clew-trail-card", version: "1.0.0" });

/** The card shown now: the trail every comparison starts from. */
let shown: TrailCard | undefined;
/** Counts results and choices, so an answer that arrives after a newer one is dropped. */
let generation = 0;

function isCard(value: unknown): value is TrailCard {
  const card = value as Partial<TrailCard> | undefined;
  return (
    typeof card?.id === "string" &&
    typeof card.name === "string" &&
    typeof card.miles === "number" &&
    typeof card.climbFeet === "number" &&
    Array.isArray(card.profile)
  );
}

/** The text blocks of a result, joined: what a tool error says. */
function text(result: ToolResult): string {
  return (result.content ?? [])
    .filter((block) => block.type === "text" && typeof block.text === "string")
    .map((block) => block.text)
    .join(" ");
}

const feet = (n: number) => `${n.toLocaleString("en-US")} ft`;

function svg<K extends keyof SVGElementTagNameMap>(
  tag: K,
  attributes: Record<string, string | number>,
): SVGElementTagNameMap[K] {
  const node = document.createElementNS(SVG, tag);
  for (const [key, value] of Object.entries(attributes)) {
    node.setAttribute(key, String(value));
  }
  return node;
}

/** About five round steps between {@code low} and {@code high}: 1, 2 or 5 times a power of ten. */
function step(low: number, high: number): number {
  const rough = Math.max(high - low, 1) / 5;
  const power = 10 ** Math.floor(Math.log10(rough));
  return [1, 2, 5, 10].map((m) => m * power).find((s) => s >= rough) as number;
}

/** A sentence that says what the chart shows, for a screen reader. */
function describe(card: TrailCard): string {
  const elevations = card.profile.map((point) => point.feet);
  return (
    `${card.name}: from ${feet(elevations[0])} at the trailhead` +
    ` to ${feet(elevations.at(-1) as number)} at mile ${card.miles},` +
    ` highest ${feet(Math.max(...elevations))}.`
  );
}

/** Draws the elevation profile of {@code card}, and of {@code other} over it when given. */
function chart(card: TrailCard, other?: TrailCard): SVGSVGElement {
  const cards = other ? [card, other] : [card];
  const elevations = cards.flatMap((c) => c.profile.map((p) => p.feet));
  const maxMile = Math.max(...cards.map((c) => c.miles), 1);
  const feetStep = step(Math.min(...elevations), Math.max(...elevations));
  const low = Math.floor(Math.min(...elevations) / feetStep) * feetStep;
  const high = Math.max(Math.ceil(Math.max(...elevations) / feetStep) * feetStep, low + feetStep);
  const x = (mile: number) => LEFT + (mile / maxMile) * (RIGHT - LEFT);
  const y = (elevation: number) => BOTTOM - ((elevation - low) / (high - low)) * (BOTTOM - TOP);

  const root = svg("svg", { viewBox: `0 0 ${WIDTH} ${HEIGHT}`, role: "img" });
  root.setAttribute(
    "aria-label",
    other
      ? `Elevation profiles in feet by mile. ${describe(card)} ${describe(other)}`
      : `Elevation profile in feet by mile. ${describe(card)}`,
  );

  const axes = svg("g", { class: "axes", "aria-hidden": "true" });
  for (let elevation = low; elevation <= high; elevation += feetStep) {
    const label = svg("text", { x: LEFT - 6, y: y(elevation), class: "tick feet" });
    label.textContent = elevation.toLocaleString("en-US");
    axes.append(
      svg("line", { x1: LEFT, x2: RIGHT, y1: y(elevation), y2: y(elevation), class: "grid" }),
      label,
    );
  }
  const mileStep = Math.ceil(maxMile / 12);
  for (let mile = 0; mile <= maxMile; mile += mileStep) {
    const label = svg("text", { x: x(mile), y: BOTTOM + 16, class: "tick miles" });
    label.textContent = String(mile);
    axes.append(label);
  }
  const milesTitle = svg("text", { x: (LEFT + RIGHT) / 2, y: HEIGHT - 4, class: "title" });
  milesTitle.textContent = "miles";
  const feetTitle = svg("text", {
    class: "title",
    transform: `translate(14 ${(TOP + BOTTOM) / 2}) rotate(-90)`,
  });
  feetTitle.textContent = "feet";
  axes.append(
    svg("line", { x1: LEFT, x2: RIGHT, y1: BOTTOM, y2: BOTTOM, class: "axis" }),
    svg("line", { x1: LEFT, x2: LEFT, y1: TOP, y2: BOTTOM, class: "axis" }),
    milesTitle,
    feetTitle,
  );
  root.append(axes);

  cards.forEach((c, i) => {
    root.append(
      svg("polyline", {
        points: c.profile.map((p) => `${x(p.mile)},${y(p.feet)}`).join(" "),
        class: i === 0 ? "line" : "line other",
        "vector-effect": "non-scaling-stroke",
      }),
    );
  });
  return root;
}

/** Shows {@code card}, with {@code other}'s profile laid over it when given. */
function render(card: TrailCard, other?: TrailCard): void {
  nameHeading.textContent = card.name;
  region.textContent = card.region;
  distance.textContent = `${card.miles} miles`;
  climb.textContent = feet(card.climbFeet);
  difficulty.textContent = card.difficulty.toLowerCase();
  profile.replaceChildren(chart(card, other));
  legend.hidden = !other;
  if (other) {
    const mine = document.createElement("span");
    mine.className = "key";
    mine.textContent = card.name;
    const theirs = document.createElement("span");
    theirs.className = "key other";
    theirs.textContent = `${other.name}: ${other.miles} miles, ${feet(other.climbFeet)} of climb`;
    legend.replaceChildren(mine, theirs);
  }
}

/** Fills the select with the trails other than the one shown. */
function choices(card: TrailCard): void {
  const none = document.createElement("option");
  none.value = "";
  none.textContent = "No other trail";
  const options = TRAILS.filter((trail) => trail.id !== card.id).map((trail) => {
    const option = document.createElement("option");
    option.value = trail.id;
    option.textContent = trail.name;
    return option;
  });
  compare.replaceChildren(none, ...options);
  compare.disabled = false;
}

/** Shows a show_trail result, or its error. */
function show(result: ToolResult): void {
  ++generation;
  if (result.isError || !isCard(result.structuredContent)) {
    status.textContent = result.isError
      ? text(result) || "The tool failed and said nothing."
      : "No trail card in that result.";
    return;
  }
  shown = result.structuredContent;
  render(shown);
  choices(shown);
  status.textContent = text(result);
}

/** Lays a second trail over the one shown: the app-only tool compare_trails, through the host. */
async function overlay(id: string): Promise<void> {
  const turn = ++generation;
  const card = shown;
  if (!card) {
    return;
  }
  if (!id) {
    render(card);
    status.textContent = `Showing ${card.name} alone.`;
    return;
  }
  status.textContent = "Comparing…";
  try {
    const result: ToolResult = await app.callServerTool({
      name: "compare_trails",
      arguments: { a: card.id, b: id },
    });
    if (turn !== generation) {
      return;
    }
    const comparison = result.structuredContent as { second?: unknown } | undefined;
    if (result.isError || !isCard(comparison?.second)) {
      status.textContent = text(result) || "The trails could not be compared.";
      return;
    }
    render(card, comparison.second);
    status.textContent = text(result);
  } catch {
    if (turn === generation) {
      status.textContent = "The host would not compare the trails.";
    }
  }
}

compare.addEventListener("change", () => void overlay(compare.value));

// Handlers first, so no notification sent during the handshake is missed.
app.addEventListener("toolresult", (result) => show(result));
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
