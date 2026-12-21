---
name: labyrinth-guide
description: Use when exploring the clew everything labyrinth, to find your way between its rooms, draw its map or walk its corridors as a long-running task.
---

# Labyrinth guide

The labyrinth has eight rooms joined by corridors. Every walk starts at the `entrance`; the
`minotaurs-den` lies deepest. [reference/rooms.md](reference/rooms.md) lists every room and its
exits.

## Explore

- Call `describe_room` with a room's id, such as `bronze-door`, for one sentence naming its exits.
  An unknown id is a tool error that points at `labyrinth://map`.
- Call `show_map` for the whole labyrinth as text, one line per room. A host that shows MCP Apps
  views draws it as a map.
- Read the resource `labyrinth://map` for every room without calling a tool, and
  `labyrinth://rooms/{room}` for one.

Look before you walk: read the map once, then describe only the rooms you mean to enter.

## Walk

Walk with `walk_the_labyrinth` when the user wants the corridors walked, not just described. It
takes `corridors`, 1 to 20, and runs as a task, kept in memory here, so a restart loses it: each
corridor is one step with one progress report, about a quarter of a second long.

1. The call returns at once with `resultType` `task` and a `taskId`.
2. Follow it with `tasks/get` and that `taskId` until its `status` is `completed`, `failed` or
   `cancelled`. Each corridor reports progress as it is walked.
3. A completed task's result holds one note per corridor in `notes`.
4. To stop a walk early, send `tasks/cancel`; the walk ends `cancelled` after the current corridor.

If `pull_the_thread` says the thread snagged, walk the labyrinth to free it.

## Plan an expedition

To plan where to start and what to carry, call `plan_expedition`; the
[expedition-planning](expedition-planning/SKILL.md) skill says how to answer its questions.
