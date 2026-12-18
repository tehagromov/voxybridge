# Voxy Angelica

[Русская версия](README.md)

A port of the [Voxy](https://github.com/MCRcortex/voxy) level-of-detail (LoD)
renderer to Minecraft 1.7.10 with the [Angelica](https://github.com/GTNewHorizons/Angelica)
renderer.

The mod builds and draws distant LoD terrain from 1.7.10 chunks: far hills,
trees and water stay visible far beyond the normal render distance.

## Requirements

- Minecraft 1.7.10
- Angelica 2.2.53
- Java 8
- LWJGL2

## Build

```bash
./gradlew build -x test
```

Output jar: `build/libs/voxyangelica-0.1.0-dev.jar`.

An offline build needs a populated Gradle cache. On a clean machine run
`./gradlew build` instead.

## Install

Put `voxyangelica-0.1.0-dev.jar` into the `mods` folder of your 1.7.10 client.

## What works

- World ingestion from normal chunks and LoD meshing.
- LoD rendering after the vanilla world pass, using the vanilla depth buffer.
- Smooth biome colour gradient for grass, foliage and water (a world-space colour map).
- SSAO, LoD fog, brightness setting in `config/voxy-config.json`.

## Shader packs (experimental)

With a shader pack enabled (for example BSL), the LoD is drawn directly into
Iris's gbuffer after the opaque chunks.

Known issues:
- Lighting and shadows on the LoD are wrong: the LoD shader writes only colour,
  but packs also read normals and the lightmap from the gbuffer.
- Flicker and depth conflicts are possible where the LoD meets nearby chunks.
- LoD water is disabled in this mode.

Next step: draw the LoD with the pack's own shaders (patched programs, as for
Distant Horizons) and blend the LoD depth with Iris depth.

## Credits

- Original Voxy — MCRcortex.
- Angelica — GTNewHorizons.
- Iris (shader packs) — IrisShaders / CoderBot.
