# Trophy names

A PS4 game's trophy pictures can be read, but the names, descriptions and grades are encrypted.
Duskfern takes them from a list per game instead. Lists that come with the app are in
[`android/app/src/main/assets/trophy_names`](../android/app/src/main/assets/trophy_names).

To add one yourself, put a `.json` file in a `trophy_names` folder inside your main game folder
(`Duskfern/trophy_names` by default):

```json
{
  "title": "Game title",
  "title_ids": ["CUSA00000"],
  "trophies": [
    {"id": 0, "name": "Platinum trophy", "grade": "P", "detail": "How to earn it"},
    {"id": 1, "name": "A secret one", "grade": "B", "detail": "How to earn it", "hidden": true}
  ]
}
```

- `id` starts at 0. "Trophy 1" in the app is `id` 0.
- `grade` is `P`, `G`, `S` or `B`.
- The list needs every trophy of the game, no more and no fewer, or it isn't used.
- The game is found by title ID, or by title if the ID isn't in the list.
- Write the descriptions in your own words.

If you have added a trophy key, the game's own names are used.
