# LoD inside a shader pack: plan and findings

Status: design only. Nothing in this file is implemented yet.

The current shader pack path draws nothing (`VoxyLodRenderer` returns early) or,
with `-Dvoxybridge.lodWithShaders=true`, draws after Iris has already composited
the frame. That second mode cannot ever look right: the pack's lighting, fog and
shadow lookups all run before our draw. Two test runs showed the symptoms:
only a quarter of the screen lit, then transparent chunks and LoD that looks
like vanilla.

The only correct approach is to draw the LoD **inside the pack's terrain pass**,
with the pack's own program and vertex format. Below is what the Angelica
2.2.53 code offers for that.

## 1. Vertex format: reuse Angelica's Iris encoder

`com.gtnewhorizons.angelica.rendering.celeritas.iris.IrisQuadRelativeChunkVertexType`

- Base layout: `QuadRelativeChunkVertex.VERTEX_FORMAT` (position packed per quad,
  relative to the quad origin; texture coords; sky/block light).
- Quad header: 20 bytes, `HEADER_FORMAT`, written once per quad:
  - `iris_Normal` - 3 signed bytes, packed by `net.coderbot.iris.vertices.NormI8`
  - `at_tangent` - 4 signed bytes, `NormalHelper.computeTangent`
  - `mc_midTexCoord` - 2 unsigned shorts, sum of the four u/v divided by 4
  - one packed int above them: block offset (2 bits per axis), light (4 bits),
    render type (1 bit), block id (16 bits)
- Encoder: `IrisQuadRelativeChunkVertexEncoder.writePrimitive(ptr, material,
  ChunkVertexEncoder.Vertex[] vertices, int sectionIndex)` returns the new
  pointer. It needs a `BlockRenderContext` with `localPosX/Y/Z`, `lightValue`,
  `renderType` and `blockId`.

Consequence for us: the packing rules are known and the encoder is public. A
LoD quad can be written in exactly this layout by building four
`ChunkVertexEncoder.Vertex` values and handing them to that encoder. Block id
and render type decide which block model the pack samples, so they must come
from the LoD block data, not from a guess.

### 1b. Byte layout of the base vertex (Angelia 2.2.53, from the decompiled
`QuadRelativeChunkVertex`)

Per quad: an 8 byte header with two unsigned ints (`a_QuadData`), then four
vertices of 20 bytes each. Per vertex:

| offset | attribute | type |
| --- | --- | --- |
| 0 | `a_Position` | 3 x unsigned short, offset from the quad origin (normalized later by the vertex shader) |
| 6 | `a_LightCoord` | 1 x unsigned short, packed sky/block light |
| 8 | `a_TexCoord` | 2 x unsigned short, 20 bit fixed point 1/1048576 |
| 12 | `a_Color` | 4 x signed byte, vertex AO, 255 = unoccluded |
| 16 | `a_LowBits` | 1 x unsigned int, the low bits the 20 bit fields lost to the shift |

Position quantisation: `round(clamp(v, -8388608, 2.5165824E7) * 1048576)`.
Origin: `(min >> 18) + 32`, clamped to 0..127. A per-quad shift of 0..7 bits is
chosen so the largest offset from the origin still fits in 21 bits. Texture:
`round(clamp(u, 0, 1) * 1048576)`, clamped to 1048575.

Because the header mixes origin, shift, material and low bits, writing it by
hand is not worth it: call
`QuadRelativeChunkVertex.createEncoder(20)` (the Iris header size) and let
Angelica pack the header and the base vertices, then write the Iris extension
fields into the 20 byte header. That is the same path
`IrisQuadRelativeChunkVertexEncoder` takes.

## 2. Program and uniforms: reuse the chunk shader interface

`net.coderbot.iris.celeritas.IrisCeleritasChunkShaderInterface`

- Binds the pack program for a terrain pass and sets, per chunk:
  `u_ModelViewMatrix`, `u_ModelViewMatrixInverse`, `u_ProjectionMatrix`,
  `u_NormalMatrix`, `u_RegionOffset`, `u_LightmapTextureMatrix`, plus Iris
  samplers, images, custom uniforms and buffer blend overrides.
- Created by `net.coderbot.iris.celeritas.CeleritasTerrainPipeline` for an
  `IrisTerrainPass` (there is a pass for solid, cutout and translucent terrain),
  together with the pack's `GlFramebuffer`.

So the LoD does not need to know the pack's uniform names: create one more
instance of this interface for the same terrain pass, call
`setRegionOffset(sectionOrigin)` per LoD section, and draw. Everything else -
fog, sun, shadows, lightmap - comes from the pack.

## 3. Where to draw

The LoD must run while the pack still owns the frame:

- not in `renderWorld` RETURN (that is after Iris' final composite),
- not during the shadow pass (geometry there is the shadow pass' own),
- inside the pack's opaque terrain pass, before the translucent pass starts.

`DeferredWorldRenderingPipeline` exposes `getActivePassProgram()`,
`onModProgramOverride()` and `restorePassAfterModProgram(int)`, which shows that
a mod may borrow the pass program for its own draws. Whether a hook exists right
after the vanilla solid terrain section draw has to be checked in the pipeline
source; if not, a mixin on the Celeritas solid pass call is needed.

## 4. What has to be built in this repository

1. `IrisLoDPacker`: takes our LoD quad (position, uv, light, block id, render
   type) and writes the `IrisQuadRelativeChunkVertexType` layout. Needs
   `gtnhlib`'s `MemoryUtilities.memPutInt` (already a dependency).
2. `IrisTerrainDraw`: creates the chunk shader interface for the solid pass,
   binds the pack framebuffer, sets the region offset per section, draws with
   `glMultiDrawElements` or plain indexed draws.
3. Section streaming: LoD sections live far away, so vertices must be in
   section-relative coordinates like vanilla chunks, with a per-section offset.
4. Fog: drop our own fog for this path. The pack computes it from
   `u_FogStart`/`u_FogEnd` and the vertex distance.
5. Depth: keep drawing into the pack's color/depth attachments only. No
   framebuffer swap, no own composite.

## 5. Order of work

Step A (small, testable): pack a single LoD chunk into the Iris format and check
it with a debug draw that uses a fixed colour, without a pack. If the geometry
lands on the right blocks, the packing is correct.

Step B: draw it with the pack's solid pass program, next to vanilla chunks.

Step C: replace the old LoD path when a pack is active, delete the framebuffer
swap for this mode, and keep the no-pack path untouched.

## 6. Known risk

`IrisChunkVertexEncoderBase` and `CeleritasTerrainPipeline` are Angelica
internals, not API. They can change between Angelica releases, so all access has
to go through the reflective `bridge` package with clear failure logging, like
`AngelicaBridge` does today.
