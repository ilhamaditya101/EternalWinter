# EternalWinter

A lightweight Paper winter-event plugin inspired by the biome and weather workflow of ChristmasSeason. This project has its own implementation and keeps the feature scope focused on winter biomes, snowstorms, safe restoration, and low-impact processing.

## Supported builds

| Minecraft / Paper | Java | Maven profile | Output |
|---|---:|---|---|
| 1.20.1 | 17 | `paper-1.20.1` | `target/EternalWinter-1.20.1.jar` |
| 1.21.11 | 21 | `paper-1.21.11` | `target/EternalWinter-1.21.11.jar` |

## Features

- Converts surface biome samples to a configurable snowy biome.
- Processes only loaded chunks, with a configurable per-tick chunk budget.
- Optional player bubble: winter biomes follow players as they explore.
- Stores original biome keys in SQLite before applying the winter biome.
- Restores snapshots gradually when winter is disabled; unloaded chunks are restored when they load.
- Snowstorm mode persists per world across restarts.
- No forced chunk loading.

## Commands

- `/winter on` / `/winter off` — enable or disable winter in your current world.
- `/winter world on|off` — same as above.
- `/winter targetworld <world> on|off` — manage another loaded world.
- `/winter status [world]` — show winter status and queued chunks.
- `/winter snowfall infinite on|off` — maintain or stop the snowstorm in your current world.

Permission: `eternalwinter.admin` (OP by default).

## Configuration

See `plugins/EternalWinter/config.yml`:
- `biome.target` — namespaced biome key, default `minecraft:snowy_plains`.
- `biome.chunks-per-tick` — conversion/restoration budget.
- `biome.player-bubble.enabled` and `radius-chunks` — loaded-chunk player bubble.

The plugin samples 4x4 surface columns per chunk. It does not rewrite every underground biome cell; cave biomes remain unchanged.

## Build

Use JDK 17:
```bash
mvn -Ppaper-1.20.1 clean package
```

Use JDK 21:
```bash
mvn -Ppaper-1.21.11 clean package
```

GitHub Actions builds both targets independently.

## Data

Original biome snapshots and per-world winter/storm states are stored in `plugins/EternalWinter/biomes.db`. Back up the plugin data folder before upgrading or testing a development build.


## Background winter scan

The background scanner can convert already-generated chunks while no players are online. It temporarily loads one existing chunk at a time, applies the biome change, then unloads it again if it was not loaded before. It checks `World#isChunkGenerated` first and never intentionally generates new terrain.

Commands (run from the target world in-game):

- `/winter on` — enable winter for the current world.
- `/winter scan radius 2000` — set a 2,000-block radius around the world spawn (approximately a 4,000 × 4,000 block square).
- `/winter scan start` — begin or restart the scan from the beginning.
- `/winter scan pause` — pause and save progress.
- `/winter scan status` — display scan progress.

The scanner resumes an active scan after restart. Scan progress is checkpointed periodically in `config.yml`; after an unexpected shutdown, at most a small number of already-processed coordinates may be revisited. Biome snapshots remain protected by the SQLite store's insert-if-absent behavior.
