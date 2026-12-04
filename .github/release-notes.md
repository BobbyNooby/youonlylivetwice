YOLT 1.4.0 for Minecraft 26.3. It's a server-side Fabric mod: players join with a plain vanilla client and no client
mod.

This release adds grave tools for ops, a real speed cap to the elytra nerf, a hold on slowed sprint-jumps, a private
start for each stretch of fake coordinates, and one more mod of its own: YOLT Nether, the 1:1 Nether.

## What changes on a YOLT server

- **Grave tools.** `/yolt grave list` now starts with the total and gives each grave's age in whole days and its
  number of stacks, and `/yolt grave list <player>` lists one owner's graves. `/yolt grave purge <days>` names the
  graves older than that and changes nothing; `/yolt grave purge <days> confirm` deletes them, with their items. A
  purge keeps every grave whose owner is locked out, and every grave that holds a locked-out player's grave head or
  revive paper. It changes nothing while the death log can't be read. A big purge can stall the server for a moment,
  since it loads each grave's chunk to clear its head. The list's lines changed, so a script that reads them needs a
  look.
- **Fake coordinates start anywhere.** Each stretch of fake coordinates used to start you in chunk 0, 0. It now starts
  you at a random spot within 100,000 blocks of 0, 0, so two players who start a stretch in the same place, such as the
  world spawn or a shared base, no longer get the same numbers. Two players who meet can still compare numbers for
  that stretch.
- **A coordinate leak through items is closed.** A spot kept inside an item, such as a bee's flower in a bee nest or an
  explorer map's marker, was shifted by the amount of the dimension you stood in. Carried into the End, whose amount
  the main island gives away, it showed its real spot. A spot inside an item is now always shown as an Overworld spot.
- **Offline-mode servers.** On a server that doesn't check accounts (`online-mode=false`, a backend behind a proxy
  too), the login screen of a locked-out player no longer says where their grave is, since anyone can log in under
  that name there. The kick at the death still says it.
- **Elytra speed cap**, `hardcore.elytra.speedCap`, 20 m/s. With the elytra nerf on, a glider going faster than that
  across the ground has that speed set back to it. A dive is never capped. The server learns your speed about one
  round trip late, so a rocket still takes you past the cap for that long: on a server on the same machine, 2 ticks,
  to about 32 m/s. A rocket fired while you are past the cap does nothing and isn't used up. The elytra nerf ships off, so nothing changes until you turn on
  `hardcore.elytra.enabled`.
- **Slowed sprint-jumps**, `hardcore.slow.jumps`, on. A slowdown (weight, broken legs, the limp, cold, low sugar)
  used to be skipped by sprint-jumping, since the game's jump push ignores it. Now a slowed player's sprint-jump is
  held through the air to 90% of their running pace. Measured with a real client at a 40% slowdown, hopping went from
  1.96 times running speed to 1.10 times, and the jump stayed exactly as high. A hit, a push, water, a ladder, a ride
  or gliding ends the hold. Every slowdown ships off, so nothing changes until you turn one on.
- The speed cap and the jump hold both work by sending your game a teleport that moves you nowhere and sets only
  your speed across the ground. Your game stops breaking a block when it gets one, so a held player has to start
  mining that block again. A modified client can ignore it.
- YOLT's jar now also holds YOLT Nether's and hosts it from `netherScaleOneToOne`, as it did the 1:1 Nether before. A
  start logs `YOLT Nether takes its settings from You Only Live Twice`, and its lines come from a logger named
  "YOLT Nether".

## Six mods of their own

Each is for a Fabric server that wants only that part, with no YOLT on it.

- **YOLT Nether** (`yolt-nether-1.4.0.jar`), new. Every dimension's coordinate scale is 1, modded ones too, so a
  Nether portal trip and `/execute in` keep X and Z the same, and the Overworld side only links to a portal within 16
  blocks of the exit. It reads `config/yolt-nether.json` (`enabled`) and gives ops `/yolt-nether` and
  `/yolt-nether reload`. On a world that already has portals built for 8:1, they lead somewhere new: a portal at
  X 800 in the Overworld now goes to X 800 in the Nether and builds a portal there if none is near.
  [Readme](https://github.com/BobbyNooby/youonlylivetwice/blob/release/extras/nether/README.md).
- **YOLT Elytra** (`yolt-elytra-1.4.0.jar`) gets the speed cap, `speedCap` in `config/yolt-elytra.json`. This mod is
  on by default when it runs alone, so the 20 m/s cap applies as soon as you update; set `speedCap` to 0 to turn it
  off. [Readme](https://github.com/BobbyNooby/youonlylivetwice/blob/release/extras/elytra/README.md).
- **YOLT Hardcore** (`yolt-hardcore-1.4.0.jar`) gets `slow.jumps` and `elytra.speedCap`, as in YOLT.
  [Readme](https://github.com/BobbyNooby/youonlylivetwice/blob/release/hardcore/README.md).
- **YOLT Coordinates** (`yolt-coordinates-1.4.0.jar`) gets the random start and the item fix.
  [Readme](https://github.com/BobbyNooby/youonlylivetwice/blob/release/coordinates/README.md).
- **YOLT Anvils** (`yolt-anvils-1.4.0.jar`) and **YOLT Mending** (`yolt-mending-1.4.0.jar`) are unchanged.

## Install

You need Minecraft 26.3, Fabric Loader 0.20.1 or newer, Fabric API 0.165.2+26.3 or newer, and Java 25.

Put `you-only-live-twice-1.4.0.jar` in the server's `mods` folder next to Fabric API and start the server once. It
writes the config and, with the world border on (the default), sets the border to 10,000 blocks across. The other six
jars are only for servers without YOLT.

Updating from 1.3.0: the first start adds `hardcore.slow.jumps` and `hardcore.elytra.speedCap` to the config with
their defaults. A stand-alone mod's first start adds its new keys to its own file the same way.

Going back to 1.3.0 works and keeps the world's data as it is. Take every 1.4.0 jar of the six mods out of `mods`
first: each refuses to load beside an older YOLT. 1.3.0 then logs each of the two new keys as `unknown key, ignored`
and leaves them out when it rewrites the config.

Updating from 1.2.1 or older works as it did for 1.3.0: the
[1.3.0 notes](https://github.com/BobbyNooby/youonlylivetwice/releases/tag/v1.3.0) say what happens.

## Good to know

- Revive papers can get their own look from a resource pack, `you-only-live-twice-revive-pack-1.4.0.zip` on this
  release. YOLT doesn't send it: host it and set it in `server.properties`.
- Tried for this release, on one laptop: every automated test of the seven projects; each mod alone with a real client
  on a dedicated server and in single-player; and, for the first time, two real clients on one YOLT server at once:
  proximity chat, a logged-out body killed by the other player, a grave looted and a revive paper used, and the
  hidden tab list and nametags. The speed cap and the jump hold were also measured with their corrections held back
  10 ticks, to act as lag.
- Not tried yet: real network lag, a busy server, and how any of it feels over an evening of play.
- The 1.3.0 notes said a player who joins while dead sits behind the death screen. With `immediateRespawn` on, as it
  ships, their game respawns by itself. A client test now checks that.
- Read the [known limits](https://github.com/BobbyNooby/youonlylivetwice/blob/release/docs/known-limits.md) before
  you host.
