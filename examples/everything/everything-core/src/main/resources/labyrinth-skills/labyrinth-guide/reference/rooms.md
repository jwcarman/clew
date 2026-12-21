# Rooms

The eight rooms of the labyrinth, by id, with the rooms their exits lead to. Every corridor runs
both ways.

| Id | Room | Exits |
|----|------|-------|
| `entrance` | Entrance | `hall-of-echoes` |
| `hall-of-echoes` | Hall of Echoes | `entrance`, `gallery-of-masks`, `sunken-stair` |
| `gallery-of-masks` | Gallery of Masks | `hall-of-echoes`, `bronze-door` |
| `sunken-stair` | Sunken Stair | `hall-of-echoes`, `well-of-stars` |
| `well-of-stars` | Well of Stars | `sunken-stair`, `bronze-door` |
| `bronze-door` | Bronze Door | `gallery-of-masks`, `well-of-stars`, `bull-court` |
| `bull-court` | Bull Court | `bronze-door`, `minotaurs-den` |
| `minotaurs-den` | Minotaur's Den | `bull-court` |

The shortest way from the entrance to the Minotaur's Den runs through the Hall of Echoes, the
Gallery of Masks, the Bronze Door and the Bull Court.
