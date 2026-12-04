# YOLT Nether

YOLT Nether is a server-side Fabric mod for Minecraft 26.3 that puts the Nether at the Overworld's scale, so there is
no Nether fast travel. It is the 1:1 Nether of [You Only Live Twice](../../README.md), as a mod of its own for servers
that want only this. Players join with a plain vanilla client.

## What it does

Every dimension's coordinate scale is 1, modded dimensions included. In vanilla the Nether's is 8, so 1 block there is
8 in the Overworld.

- A Nether portal leads to the same X and Z on the other side. A portal at X 800, Z 1600 in the Overworld leads to
  X 800, Z 1600 in the Nether, where vanilla's would lead to X 100, Z 200. As in vanilla, a trip with no portal waiting
  at the other end makes one on the nearest good spot up to 16 blocks away.
- A Nether portal only links to an Overworld portal within 16 blocks of its exit, the same reach as the Nether side,
  not vanilla's 128. At 1:1, 128 blocks would link to someone else's portal far away and show where it is. The 16 is
  fixed, not a setting.
- `/execute in <dimension>` keeps X and Z too: `/execute positioned 800 70 1600 in minecraft:the_nether run ...` runs
  at X 800, Z 1600 in the Nether, where vanilla would run it at X 100, Z 200. A command block or function that counts on
  8:1 sees the change.
- It is a rule of the world, so it is the same for every player, creative and spectator included.

## Known limits

- **Changing it on an existing world.** Turning it on or off changes where every portal leads, so portal pairs built
  before no longer line up. The next trip through one makes a new portal on the other side.
- **Portals that linked further apart.** A Nether portal only links to an Overworld portal within 16 blocks of its
  exit. A pair of portals that linked further apart before makes a new Overworld portal the first time someone goes
  through, and links to that one from then on.

## Install

- You need Minecraft 26.3, Fabric Loader 0.20.1 or newer, [Fabric API](https://modrinth.com/mod/fabric-api)
  0.165.2+26.3 or newer, and Java 25.
- Get `yolt-nether-<version>.jar` from the
  [latest release](https://github.com/BobbyNooby/youonlylivetwice/releases/latest) and put it in the server's `mods`
  folder, next to Fabric API. The client doesn't need it.
- It works in a single-player world too, with the jar in your own game's `mods` folder.
- Running You Only Live Twice? Then you have this already, so leave this jar out: YOLT's jar ships it, set from YOLT's
  own [`netherScaleOneToOne`](../../docs/config.md#top-level). Beside a You Only Live Twice older than this mod, which
  has the 1:1 Nether built in, the server won't start, and the log says why.
- It can run beside [YOLT Hardcore](../../hardcore/README.md) and [YOLT Coordinates](../../coordinates/README.md).
- Tried with a real client, on a server with only this mod and in a single-player world: a survival player who walks
  into a portal at X 800, Z 1600 in the Overworld comes out in the Nether at X 814, Z 1586, the nearest good spot for
  the new portal there, where vanilla's would aim for X 100, Z 200.

## Config

The first server start writes `config/yolt-nether.json`:

```json
{
  "enabled": true
}
```

| Key | Default | What it does |
|---|---|---|
| `enabled` | `true` | Every dimension's coordinate scale is 1, and an Overworld portal links within 16 blocks. `false` gives vanilla's scales and portal links back. |

- It applies at once, from the next portal trip or `/execute in`.
- A value that isn't `true` or `false` keeps the value in use: the default at a server start, the value in use at a
  reload. The server log names it at a start, and `/yolt-nether reload` names it at a reload.
- A missing `enabled` is added to the file. A file with a refused value is left as you typed it, so the mistake stays
  where you made it, until you fix it.
- Adding it writes the whole file again with the mod's own key only. A misspelt key and any comment in the file are
  gone after that. The server log at a start, or the reload's reply, says which key wasn't a setting.
- A file that is a symbolic link is written where the link points, so the link stays.
- A file the mod can't read as JSON at all is never written over. The default is used at a start, and a reload
  changes nothing.

## Commands

Ops only.

| Command | What it does |
|---|---|
| `/yolt-nether` | Shows whether the 1:1 Nether is on. |
| `/yolt-nether reload` | Reads `config/yolt-nether.json` again. It applies at the next portal trip, no restart needed. |

Inside You Only Live Twice there is no `/yolt-nether`: the setting is YOLT's
[`netherScaleOneToOne`](../../docs/config.md#top-level), changed with `/yolt config` or `/yolt reload`.

## For mod authors

Another mod can ship YOLT Nether inside its own jar and set it from its own config, as You Only Live Twice does. Call
`YoltNether.hostedBy(name, settings, exempt)` from your `onInitialize`:

- `settings` is read at every portal trip and `/execute in`, so it can hand out your live config as a
  `NetherSettings`.
- `exempt` is never asked: the rule is the world's, not a player's.

From then on the file is never read or written and `/yolt-nether` isn't registered. Only one mod can host it, as a
second `hostedBy` call throws, and You Only Live Twice hosts it wherever YOLT runs.
