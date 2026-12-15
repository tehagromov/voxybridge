# LoD inside a shader pack: plan

Goal: with a shader pack active, draw the LoD inside the pack's terrain pass
with the pack's own program and vertex format. The old mode (draw after Iris
composited the frame, `-Dvoxybridge.lodWithShaders=true`) cannot look right and
stays off.

## Checklist

- [x] 1. Vertex format of Angelica 2.2.53 documented (section "Format" below).
- [x] 2. `bridge/IrisQuadWriter`: writes one quad in that format
      (20 byte header + 4 x 20 byte vertices), unit tested.
- [x] 3. `bridge/IrisLoDQuad`: decodes one 8 byte Voxy LoD quad into corners,
      face, axis, model id, light, biome. Compiles.
- [ ] 4. Per-quad inputs for Iris: block id for the pack's block model and UV.
      Our quads carry only `modelId`; take the block id from the model's
      source block and the UV from the model atlas tile (`ModelStore.tileX/Y`,
      atlas 16 px per block). Solid path: face UV 0..1 of the tile.
- [ ] 5. A second geometry buffer in Iris format, built next to the normal one
      when a pack is active. Keep the same per-section offset table so the
      existing section lookup works.
- [ ] 6. Debug draw: render that buffer with a fixed colour and no pack.
      Check corners land on the same blocks as the normal LoD. This proves
      steps 2-5 without Iris.
- [ ] 7. Draw with the pack: bind the pack's solid terrain program, pack
      framebuffer and samplers the way `IrisCeleritasChunkShaderInterface` does
      (reflective, in `bridge`), set the region offset per section, draw.
- [ ] 8. Timing: inside the pack's opaque terrain pass, before translucent.
- [ ] 9. Turn off the old pack path and the framebuffer swap for this mode.
- [ ] 10. Update README (remove the "broken" note for the new mode) and log
      lines for diagnosis.

## Format

Base vertex (`QuadRelativeChunkVertex`, 20 bytes) and Iris extension (20 byte
quad header, 28 bit extension value). Full table and the quantisation rules are
in the comments of `IrisQuadWriter`; source of each value is the decompiled
`QuadRelativeChunkVertex` and `IrisQuadRelativeChunkVertexEncoder`.

Header, 20 bytes: 2 ints base header, `iris_Normal` 3 bytes, `at_tangent`
4 bytes, `mc_midTexCoord` 2 shorts. Extension value: block offset 2 bits per
axis, light 4 bits, render type 1 bit, block id 16 bits.

## Program and uniforms

`IrisCeleritasChunkShaderInterface` binds the pack's terrain program and sets
`u_ModelViewMatrix`, `u_ProjectionMatrix`, `u_NormalMatrix`, `u_RegionOffset`,
`u_LightmapTextureMatrix`, samplers, images and custom uniforms, and binds the
pack's framebuffer. One instance per terrain pass is enough; the region offset
changes per section. `DeferredWorldRenderingPipeline` has
`onModProgramOverride()` / `restorePassAfterModProgram(int)`, so borrowing the
pass program is allowed.

## Risk

These are Angelica internals, not API. All access goes through `bridge` with
reflection and clear failure logging, like `AngelicaBridge`.

## Dead ends (do not retry)

- Swapping the vanilla framebuffer for our own under a pack: NPE in Iris
  `prepareRenderTargets`, and the pack's lighting never sees our pixels.
- Drawing after `renderWorld` RETURN: the pack already composited the frame;
  symptoms were quarter-screen lighting, then black-and-white shapes, then
  transparent chunks.
- `LodRendererEvents`: only fires for Distant Horizons' own geometry.
- `ShaderPacks.beginBlockEntity`: sets a material only, gives no draw hook.
