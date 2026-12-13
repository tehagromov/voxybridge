# Voxy Bridge

Rendering bridge that brings Voxy-style level-of-detail terrain to Minecraft
1.7.10 running the [Angelica](https://github.com/GTNewHorizons/Angelica)
renderer.

## Status

Work in progress. The current build renders LoD terrain in game with Angelica
2.2.53 on LWJGL2 / Java 8: the world is ingested from 1.7.10 chunks, meshed, and
drawn after the vanilla world pass with the vanilla depth buffer as the
occlusion source.

Known open points:

- The Angelica fog hook targets 2.2.x. Older 2.1.x builds need the
  `GLStateManager.glFogf` path, which is kept as a fallback.
- The Angelica tracker sync is written reflectively and is not confirmed on
  every Angelica release. It is off by default
  (`-Dvoxybridge.syncAngelicaTracker=true` turns it on); one test run lost the
  vanilla chunks with it enabled.
- Shader packs: the LoD pass is switched off while Angelica/Iris has a pack in
  use, and the depth framebuffer swap is skipped.
- `-Dvoxybridge.lodWithShaders=true` draws the LoD with a pack anyway. Known
  broken: Iris's final pass then covers only part of the screen and the
  first-person hand disappears. The swapped framebuffer cannot coexist with
  Iris's own render targets.

## Roadmap: LoD with shader packs

1. Emit LoD quads in Iris's chunk vertex format (`IrisQuadRelativeChunkVertexType`)
   instead of the meshlet format.
2. Draw them inside Iris's terrain pass, with the pack's `gbuffers_terrain`
   program and the uniforms Iris already sets, so fog, sun and shadows match.
3. Drop the framebuffer swap for this path: Iris' own depth attachments are the
   occlusion source.

Until then a pack means no LoD, which keeps the frame correct.

## What is this and what is it not

This is **not** a loader for the upstream Voxy mod. Upstream Voxy is built for
modern Minecraft and Fabric: its jar references 152 distinct `net.minecraft.*`
classes of a current version, plus Fabric API. A 1.7.10 runtime cannot resolve
those.

Instead this mod carries the ported Voxy engine under `com.voxybridge.*` and
adds a thin bridge on top:

| Package | Role |
| --- | --- |
| `com.voxybridge.bridge` | Contact point with Angelica: fog writes and GL tracker sync |
| `com.voxybridge.glshim` | LWJGL3 style GL calls implemented on LWJGL2 |
| `com.voxybridge.client.render` | Frame hook: depth capture, LoD pass, composite |
| `com.voxybridge.mixins` | `EntityRenderer` hooks |
| `com.voxybridge.common.voxelization` | 1.7.10 chunk to voxel conversion |
| `com.voxybridge.client.core` | Ported Voxy render core |

## Build

```bash
./gradlew build
```

The jar lands in `build/libs/voxybridge-<version>.jar`. Requires the GTNH
convention plugin; the toolchain runs Java 8 bytecode.

## Requirements

- Minecraft 1.7.10 with Forge 10.13.4.1614
- Angelica 2.1 or newer
- GTNH Lib 0.11 or newer
- Untouched LWJGL2 / Java 8 stack, or LWJGL3ify

## Provenance and licence

This is a port, not an original project.

- The LoD renderer in `com.voxybridge.client.core` is derived from **Voxy** by
  MCRcortex, which is **All Rights Reserved**, not open source. It forbids
  redistribution and unofficial backports.
- **Angelica** by GT New Horizons is LGPL-3.0. It is called reflectively; no
  Angelica code is copied here.
- The Voxy core is used with the author's permission only. Until that permission
  exists in writing, this repository stays private.

No open source licence is declared, because the licence of the derived work does
not allow it. See [NOTICE.md](NOTICE.md) for the details.

## Credits

- Voxy by MCRcortex (All Rights Reserved)
- Angelica and Celeritas by the GT New Horizons team (LGPL-3.0)
- The 1.7.10 lift in this repository builds on that work
