# Trophy names

A PS4 game's trophy pictures can be read, but the names, descriptions and grades are encrypted.
Duskfern takes them from a list per game instead. Lists that come with the app are in
[`android/app/src/main/assets/trophy_names`](../android/app/src/main/assets/trophy_names).

## From PSNProfiles

Open a game in the Trophies tab and tap **Add names**. Duskfern opens a PSNProfiles search in your
browser. Open the list of trophies there, copy the whole page, come back and tap **Paste**. You see the
names beside the game's own pictures before you save them. A page saved by the browser (`.html` or
`.mhtml`) works too. Duskfern doesn't read the site itself.

The list goes into the `trophy_names` folder described below, and is used before any other for that game.

## By hand

To write a list yourself, put a `.json` file in a `trophy_names` folder inside your main game folder
(`Duskfern/trophy_names` by default):

```json
{
  "title": "Game title",
  "title_ids": ["CUSA00000"],
  "trophies": [
    {"id": 0, "name": "Platinum trophy", "grade": "P", "detail": "How to earn it"},
    {"id": 1, "name": "A secret one", "grade": "B", "detail": "How to earn it", "hidden": true},
    {"id": 2, "name": "A DLC trophy", "grade": "S", "detail": "How to earn it", "dlc": "Name of the DLC"}
  ]
}
```

- `id` starts at 0. "Trophy 1" in the app is `id` 0.
- `grade` is `P`, `G`, `S` or `B`.
- `dlc` is only for DLC trophies. They are shown on their own, and the platinum doesn't need them.
- The list needs every trophy of the game, or it isn't used. It may only have more if they are DLC, which
  an older version of the game doesn't have yet.
- The game is found by title ID, or by title if the ID isn't in the list.
- Write the descriptions in your own words.

If you have added a trophy key, the game's own names are used.

## A platinum for games without one

Once a game's grades are known and none of them is a platinum, **Add platinum** in its trophy list adds
one with a name and picture of your choice. It exists only in Duskfern: the game's own trophies aren't
changed. It is earned when all the others are, not counting DLC, and can be changed or removed.
