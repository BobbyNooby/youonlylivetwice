# Commands

All `/yolt` commands need op (permission level 2) or the server console, except `/yolt skin` for your own skin. The
console has no player, so `/yolt adminview`, `/status` and the own-skin forms of `/yolt skin` don't work from there.

| Command | Who | What it does |
|---|---|---|
| `/yolt border <diameter> [confirm]` | Ops, console | Sets the Overworld and Nether border width and saves it. With the border feature off it only saves the value. |
| `/yolt center <x> <z> [confirm]` | Ops, console | Sets the border centre (End stays at 0, 0). Vanilla saves the centre with the world, not in the config. Refused while `worldBorder.enabled` is off. |
| `/yolt endscaling <scaling> [confirm]` | Ops, console | Sets `worldBorder.endScale`. Must be above 0. |
| `/yolt respawncooldown <days>` | Ops, console | Sets `deathLockout.cooldownDays`, for deaths from now on. |
| `/yolt kill <player>` | Ops, console | Kills a player, online or offline. An offline kill makes a grave and starts the lockout. |
| `/yolt unkill <player>` | Ops, console | Ends a player's lockout. With `hardcore.curse.enabled` and `hardcore.curse.unkillRefunds` on, it also gives back the max hearts that death took. |
| `/yolt grave list [player]` | Ops, console | Says how many graves there are, then lists each: owner, dimension, position, age in whole days and how many stacks it holds. With a name, only the graves of an owner who died under that name, in any case, online or not. The positions are real, so with `hide.coordinates` on, remove a listed grave with admin view on or from the console. |
| `/yolt grave remove <x> <y> <z>` | Ops, console | Drops a grave's items on the ground and deletes the grave. The drops never despawn. If there is nowhere safe nearby to drop them, it refuses and changes nothing. It uses the command's dimension, so from the console run `execute in <dimension> run yolt grave remove ...`. The grave's chunk must be loaded, so stand near it or `/forceload` it first. |
| `/yolt grave purge <days> [confirm]` | Ops, console | Says how many graves are older than `<days>` days and whose they are, and changes nothing. With `confirm` it deletes them for good: the items go with them, nothing drops, and the log names each one with its spot and stacks. A grave whose owner is locked out stays, since the grave head in it is what a [revive paper](reviving.md) is crafted from. So does a grave that holds another locked-out player's grave head or revive paper, loose or in a shulker box or bundle, and a grave in a dimension that isn't loaded. The reply names each, and for a grave that holds someone's way back, whose it is. A purge loads each grave's chunk to remove its head, so a very large purge can stall the server for a moment, and it refuses, changing nothing, when it can't read the death log to tell whether any of these players is locked out. The grave file is saved once, at the end. |
| `/yolt adminview` | Ops (a player) | Turns admin view on or off for you. |
| `/yolt config <key> [value]` | Ops, console | Shows a config key, or sets it in the file and the running server at once. A border key's value can end in `confirm`. Tab-complete lists the keys. |
| `/yolt reload` | Ops, console | Re-reads the config file and re-applies it. |
| `/yolt status <player>` | Ops, console | Shows an online player's `/status` report. |
| `/yolt curse <player> set <hearts>` | Ops, console | Sets how many max hearts the Curse of the Undead has taken, online or offline, up to `hardcore.curse.maxLostHearts`. Refused while the curse is off. |
| `/yolt curse <player> clear` | Ops, console | Clears a player's curse. Refused while the curse is off. |
| `/yolt bloodmoon start` | Ops, console | Starts a blood moon now, for a night's length, whatever tonight's roll says. It counts as the last blood moon for `hardcore.bloodMoon.minNightsBetween`. Refused while the blood moon is off. |
| `/yolt bloodmoon stop` | Ops, console | Ends the blood moon that is up, as dawn would. The roll won't start another that day. |
| `/yolt bloodmoon status` | Ops, console | Says whether a blood moon is up and how much of it is left, or whether one rises tonight. |
| `/yolt skin set <mojangName>` | Everyone, when `skins.allowPlayerChoice` is on | Wears that Mojang account's skin from your next join. |
| `/yolt skin clear` | Everyone, when `skins.allowPlayerChoice` is on | Goes back to the default skin. |
| `/yolt skin set <player> <mojangName>` | Ops, console | Sets another player's skin. |
| `/yolt skin clear <player>` | Ops, console | Clears another player's pick. |
| `/w <player> <message>` | Everyone when `chat.allowWhispers` is on (the default); ops always | Whispers to a player within `chat.whisperRadius`, for ops too. Doesn't tab-complete names. `/msg` and `/tell` are the same command. |
| `/status` | Everyone while a hardcore feature is on, as the anvil and Mending rules are by default; ops always | Shows a report on your own body. See [`/status`](hardcore.md#status). |
| `/help` | Everyone | Answers with a spooky message (`messages.help`). |

A command that names a player finds them only where this server knows them: online players, the server's name cache,
the death log and YOLT's record of joins. It never asks Mojang. Anyone else gets "No player named X has joined this
server.", so an op can't kill, unkill or pick a skin for a player who has never joined. `/yolt grave list <player>`
doesn't look the player up: it matches the name each grave's owner died under.

`/status` takes no target, so a player only ever sees their own body. While `restrictCommands` is on, a non-op is only
given it while at least one hardcore feature is on (a switch, or a `hardcore.hungerTax.multiplier` other than 1.0). The
anvil and Mending rules ship on, so a default server gives it to everyone. With `restrictCommands` off, everyone can run
it at any time. With nothing to report it says "Nothing to report".

`allowedCommands` in the config gives non-ops more commands while `restrictCommands` is on, such as another mod's
`/vote`. Only the parts their permission level allows reach them. Think before listing one: `/list`, `/teammsg` (and
`/tm`) or another mod's private message command, such as `/r` or `/pm`, show who is online, which is what the
restriction hides.

Players, ops included, lose `/w @a`-style selector targets, and `/msg` and `/tell` with them, because for a player all
three are the whisper. The console, RCON, command blocks and datapack functions keep vanilla's `/msg`, `/tell` and
`/w`: selectors work and there is no range.

## Admin view

Ops can run `/yolt adminview` to see what everyone else can't: the full tab list, nametags, every chat message, every
death, join and advancement message, every map marker, the full F3 screen and the real world spawn on a compass. It
is off by default and remembered per admin. It stops working when the admin is de-opped, and comes back if they are
opped again. In admin view you don't get other players' whispers, since those are private.

With `hide.coordinates` on, admin view also gives you real coordinates, from your next join, respawn or dimension
change.

## Without YOLT

These commands belong to the mods of their own, and only a server without YOLT has them. A YOLT server doesn't: there
the `/yolt` commands above do the same.

[YOLT Hardcore](../hardcore/README.md), the hardcore layer on its own:

| Command | Who | What it does |
|---|---|---|
| `/status` | Everyone | Shows a report on your own body, as under YOLT. With nothing to report it says "Nothing to report". |
| `/yolt-hardcore` | Ops, console | Names the hardcore features that are on. |
| `/yolt-hardcore reload` | Ops, console | Reads `config/yolt-hardcore.json` again and names any value it refused, which keeps the value in use. A file that is missing or can't be read changes nothing. It never writes the file. |
| `/yolt-hardcore status <player>` | Ops, console | Shows an online player's `/status` report. |
| `/yolt-hardcore curse <player> set <hearts>` | Ops, console | Sets how many max hearts the Curse of the Undead has taken from an online player, up to `hardcore.curse.maxLostHearts`. Refused while the curse is off. |
| `/yolt-hardcore curse <player> clear` | Ops, console | Clears an online player's curse. Refused while the curse is off. |
| `/yolt-hardcore bloodmoon start` | Ops, console | As `/yolt bloodmoon start`. |
| `/yolt-hardcore bloodmoon stop` | Ops, console | As `/yolt bloodmoon stop`. |
| `/yolt-hardcore bloodmoon status` | Ops, console | As `/yolt bloodmoon status`. |

[YOLT Coordinates](../coordinates/README.md), the coordinate offset on its own:

| Command | Who | What it does |
|---|---|---|
| `/yolt-coordinates` | Ops, console | Shows whether the offset is on, or that it does nothing in a single-player world. |
| `/yolt-coordinates reload` | Ops, console | Reads `config/yolt-coordinates.json` again, no restart needed. |
| `/yolt-coordinates real` | Ops (a player) | Turns real coordinates on or off for you, from your next join, respawn or dimension change. It is kept until the server stops. Through `/execute as <player>`, from the console or by an op, it does this for that player, who must be an op: anyone else is refused. |

YOLT Anvils, YOLT Mending and YOLT Elytra have `/yolt-anvils`, `/yolt-mending` and `/yolt-elytra`, each with a
`reload`, only on a server that has neither YOLT nor YOLT Hardcore. YOLT Nether has `/yolt-nether`, with a `reload`,
only on a server without YOLT. Their readmes, linked from [Installing](install.md#the-releases-files), say what they
do.

[All pages](README.md)
