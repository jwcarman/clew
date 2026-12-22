---
name: expedition-planning
description: Use when planning an expedition into the clew everything labyrinth with plan_expedition, which asks the user where to start and how many torches to carry.
---

# Expedition planning

`plan_expedition` takes no arguments. It asks the user how to enter the labyrinth with a form,
named `expedition`, of two fields:

- `startRoom`, the room to tie the thread in: one of the eight room ids, offered with their names.
- `torches`, how many torches to carry: 1 to 6, 2 by default.

The first call returns `resultType` `input_required`, with the form under
`inputRequests.expedition` and a `requestState`. Show the form to the user, then call
`plan_expedition` again with the same arguments, that `requestState` unchanged, and the user's
answer under `inputResponses.expedition`:

- Accepted, with the fields filled in: the tool answers with where the thread is tied and how many
  torches you carry.
- Declined or cancelled: the tool returns an error saying so. Don't plan again unless the user asks.

Never fill in the form for the user, and never offer a room that is not in its choices: the server
refuses an answer outside them.
