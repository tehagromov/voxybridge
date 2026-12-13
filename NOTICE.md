# Provenance and licence

This repository is a port, not an original project. Read this before you copy,
publish or redistribute anything from it.

## Voxy (upstream, All Rights Reserved)

The LoD renderer in `com.voxybridge.client.core` (mesher, section storage, GL
abstraction, render pipelines) is derived from **Voxy** by `MCRcortex`:

- Source: https://github.com/MCRcortex/voxy
- Licence: https://github.com/MCRcortex/voxy/blob/dev/LICENSE.md
- Modrinth: https://modrinth.com/mod/voxy

That licence is **All Rights Reserved**. It says, among other things, do not
redistribute the software and do not use unofficial backports. Voxy is **not**
open source, so no open source licence can be applied to the derived files.

Consequence: this repository may be kept and used privately, but publishing it,
releasing builds of it, or bundling it into a modpack is **not permitted**
without written permission from the Voxy author. A public licence file would not
change that.

The port is done with the author's permission only if the author says so. A
request for exactly this port exists at
https://github.com/MCRcortex/voxy/issues/200. Until the author agrees in
writing, treat this repository as private.

## Angelica (LGPL-3.0)

The 1.7.10 renderer this port targets is **Angelica** by the GTNH team:

- Source: https://github.com/GTNewHorizons/Angelica
- Licence: GNU Lesser General Public License 3.0

Angelica is reached reflectively (`com.voxybridge.bridge`,
`com.voxybridge.client.core.util.IrisUtil`). No Angelica code is copied into this
repository.

## Files written for this port

These are original work:

- `com/voxybridge/bridge/*` - Angelica and Iris bridges
- `com/voxybridge/glshim/Gl3Compat.java` - LWJGL3 style GL calls on LWJGL2
- `mixins/minecraft/MixinEntityRenderer.java` - frame hooks
- `mixins/voxybridge.json`, build files, README, NOTICE

They are not covered by Voxy's licence, but they are useless without the derived
renderer above, so the whole repository follows the same restriction: no
publication without the author's permission.

## Minecraft

Minecraft is property of Mojang. No Minecraft code or assets are included here.
