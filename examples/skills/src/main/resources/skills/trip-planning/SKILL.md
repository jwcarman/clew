---
name: trip-planning
description: Use when planning a hiking trip with Trailhead, to pick a trail that fits the group and to know when to ask about permits.
---

# Trip planning

Plan a trip in three steps: find the trails, pick one, then check whether it needs a permit.

## Find the trails

Call `find_trails` with a `query` object. Every filter is optional, so send only what the user
told you: `region`, `maxMiles` (1 to 30) or `difficulty`.

```json
{"query": {"difficulty": "EASY", "maxMiles": 5}}
```

## Pick a trail

Each trail comes back with a `difficulty` of `EASY`, `MODERATE` or `HARD`.

- `EASY`: short and gentle, a good fit for children or a first hike.
- `MODERATE`: a long day, or steep in places. Ask how much hiking the group has done lately.
- `HARD`: long and steep. Suggest it only when the user asks for a challenge, and say why.

When two trails fit, offer both with one line on how they differ, and let the user choose.

## Ask about permits

Ask the user about permits before you settle on a trail when it is `HARD`, when the group is
larger than six, or when the trip is overnight. [reference/permits.md](reference/permits.md) says
which trails need one and how far ahead to apply. Do not invent permit rules: if the reference
does not cover a case, say so.
