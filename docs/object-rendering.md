# Single-object rendering

`primRender` (console) and `Prims.renderObject` (Java) draw **one rezzed static object** (its root prim and every linked prim the bot has seen) from fixed virtual cameras and write labelled PNGs. Its purpose is to answer, from pictures, *which way does the artwork face and which way is up*. The root rotation alone is not the artwork's forward direction: a mesh has its own front, so two objects with the same root quaternion can show different sides to the same compass direction. The renderer keeps the model fixed, moves only the camera, and labels every view with how it relates to the root axes and to the Second Life world axes (+X east, +Y north, +Z up).

It renders; it does not classify, pick a "correct" heading, edit, rez, or touch any NPC or spawn default. Interpreting the pictures (by a person or a visual model) is left to the caller.

A representative sheet (an asymmetric textured plate yawed 57° plus a pyramid pointer, built only from original synthetic fixtures) was produced for review through this command; see [Offline coverage](#offline-coverage-versus-live-verification).

## What it does

- Reads the root and its children through the same fresh-read path as `primRead` (`RequestMultipleObjects` + `ObjectSelect`, then deselect). Nothing is written to the region.
- Parses the mesh/sculpt extra parameter (type 0x30, or its legacy mesh alias 0x60 that viewers treat identically; `PrimTracking.Sculpt`) from `ObjectUpdate`/`ObjectUpdateCompressed`, and the face colours and texture ids from the already tracked TextureEntry.
- Fetches mesh bytes with ranged GETs through the region's `ViewerAsset`, else `GetMesh2`/`GetMesh`, and textures through `ViewerAsset`, else `GetTexture` (`CapsAssetSource`, `CAPS.fetchAsset`). Capability URLs are never returned, logged by the renderer or written to disk.
- Decodes LLMesh (binary LLSD header, zlib blocks, quantised positions/normals/UVs) and JPEG 2000 textures in-process (`LlMesh`, `J2cDecoder`, both pure Java; no native library, no external service).
- Applies the viewer's transform: `world = Rroot · (childPosition + Rchild · (scale ∘ meshVertex))`; child position and rotation are relative to the root frame and unscaled.
- Rasterizes with an orthographic z-buffer (so occlusion is real), per-face base colour, texture (with the face's repeat/offset/rotation), fullbright and a fixed light. Back-facing triangles are tinted **magenta** (the viewer would cull them) unless `backfaces false`.
- Annotates every tile and also writes a contact sheet.

## Console usage

The command is **local-console only** (it writes files) and the output directory must not exist. Nothing is written unless an image was produced.

```text
primRender target <root UUID | local:12345 | name:Exact name> dir "C:\renders\artwork-1"
primRender target name:Sample artwork dir "C:\renders\artwork-2" views north,top size 768
primRender target <root UUID> dir "C:\renders\artwork-3" frame both
primRender target <root UUID> dir "C:\renders\artwork-4" frame root views +x,-x,+y,-y,+z,-z,+x+y+z
primRender target <root UUID> dir "C:\renders\artwork-5" lod medium textures false backfaces false
```

| Parameter | Meaning |
|---|---|
| `target` | Root prim selector (same as `primRead`). A child prim or attachment is refused: neither has a standalone orientation. |
| `dir` | New local directory; receives one PNG per view, `sheet.png` and `report.json`. Existing paths are refused; nothing is overwritten. |
| `frame` | `world` (default), `root` or `both`. `both` cannot be combined with `views`. |
| `views` | World frame: `north,south,east,west,top,bottom` (`up`/`down` are aliases). Root frame: `+x,-x,+y,-y,+z,-z,+x+y+z`. Default: all six faces of the chosen frame. |
| `size` | Tile viewport 256..1024 pixels (default 512); the tile adds a 76 px header and 44 px footer. |
| `lod` | `high` (default), `medium`, `low`, `lowest`. A missing LOD falls back to the nearest available one and says so as a `mesh-note`. |
| `textures` | `true` (default) decodes face textures; `false` uses the base colour only. |
| `backfaces` | `true` (default) tints back-facing triangles magenta; `false` culls them. |

Output files:

- `<view id>.png`: `world-py` (from north), `world-my`, `world-px`, `world-mx`, `world-pz` (from top), `world-mz` (from bottom); `root-px`, `root-mx`, …, `root-pxpypz` for root-frame views.
- `sheet.png`: all tiles in one image with the object header, so a single file is enough for a visual model.
- `report.json`: status, root quaternion and Euler angles, the root axes in world coordinates, per-view camera/right/up vectors (world and root), pixels per metre, per-prim and per-face status, the visible pixel count per `(link, face)` in each view, the list of gaps, and the policy.

The report's per-view `visible` list is a machine-readable cue that does not need image understanding: for example "face 2 of link 1 covers N visible pixels in the north view".

## Java usage

```java
Prims prims=(Prims)bot.getHandler("Prims");
ObjectRenderer.Options options=ObjectRenderer.Options.defaults();   // world frame, all six views, 512 px, high LOD
ObjectRenderer.Result result=prims.renderObject("local:12345",options);
result.report().status();            // "complete", "partial" or "failed"
result.report().orientationEvidence();
result.views().get(0).image();       // BufferedImage of the labelled tile; result.sheet() is the contact sheet
```

`ObjectRenderer.render(scene,options,assetSource)` is the lower-level entry for an already assembled `Scene`; `AssetSource` is the single seam for mesh/texture bytes. The renderer itself never touches the network, which is what allows the offline tests.

## Reading a tile

Each tile has a title and a few small text lines above the image, and a status footer below it:

- **Title**: `VIEW 1/6: FROM NORTH (+Y)`: the camera sits on the named side of the object and looks at it.
- **CAMERA ON WORLD / ROOT**: the unit vector from the object to the camera, in world axes and again in the root prim's own axes (so you can tell which *root* face is being viewed).
- **IMAGE RIGHT / IMAGE UP**: what the image's right and up directions are in the world and the root frame. From north, image right is west (−X); from the top, right is east and up is north.
- **ROOT AXES IN WORLD** and **ROOT ROT EULER**: the root's +X/+Y/+Z expressed in world coordinates and the root rotation as degrees (the same convention as the build floater and `llRot2Euler`).
- **WORLD AXES**: the fixed reminder `+X EAST, +Y NORTH, +Z UP`.
- **Edge labels** (`EAST +X`, `WEST -X`, `UP +Z ROOT +Z`, `DOWN -Z`, …): the world direction at that edge of the image, plus the root axis that it matches when one does.
- **Gizmo** (bottom-left): solid arrows are the world axes (E/N/UP), dashed arrows are the root's RX/RY/RZ. A cross marks an axis pointing away from the camera, a dot one pointing toward it.
- **Scale bar** and the status footer: `COMPLETE`/`PARTIAL`/`FAILED`, how many prims were drawn, and how many textures decoded or were shown at reduced detail. The footer is green only for a complete render and amber for a partial one.

Because it is an orthographic view, the artwork has the same size from every direction; judge the front by the textured/lit face and by the top and bottom views, not by perspective.

The sample sheet shows the intended workflow. The textured face (an off-centre "F" and sun) is on the root's +Y side. At root Z 57° that axis is (−0.84, 0.54, 0) in world coordinates, mostly west and partly north, so the north tile shows the artwork upright and unmirrored while the south tile shows the plain back. In the top tile the plate runs along root +X (up and to the right) and the pointer prim's apex (also root +Y) points left and slightly up, matching the texture's front.

## Incomplete, unavailable and unsupported inputs

Nothing is invented. Whatever cannot be drawn is listed in `report.json` `gaps` and `prims[*].code`, and the status falls to `partial` (or `failed`, in which case no files are written):

| Code | Meaning |
|---|---|
| `not-mesh` | Parametric prim or sculpt map: path/profile and sculpt-map geometry is **not** implemented and is not replaced by a box or sphere. |
| `animated-mesh` | Animesh (rigged): not rendered. Rigged/weighted meshes (`skin`/`Weights`) are reported as unsupported. |
| `flexible` | Flexible prim: drawn **unflexed** and flagged. |
| `pbr-material-not-rendered` | The prim carries glTF/PBR render materials (extra parameter 0x80). They are not decoded; only the TextureEntry colour/texture is drawn, so the render is `partial` and its colours may differ from a PBR viewer. |
| `mesh-not-found`/`-denied`/`-unavailable`/`-unsupported`/`-malformed`/`-empty` | The mesh bytes were refused (HTTP 403/404/other), no capability was offered, the format is not supported, the data is corrupt or the LOD has no geometry. |
| `mesh-note` | The nearest LOD was used, or normals were generated because the mesh had none. |
| `texture-not-found`/`-denied`/`-malformed`/`-unsupported`/`-unavailable` | The face is drawn with its base colour only and a footer flag says so. |
| `texture-partial` | Only part of the JPEG 2000 codestream was received; the image is decoded at reduced resolution. |
| `texture-entry-unreadable` | The face data could not be parsed; its colours are unknown. |
| `prim-not-refreshed` | A child did not answer the fresh read, so its geometry is not drawn. |
| `not-prim`, `mesh-parameters-unknown` | A child that is not a prim, or whose mesh/sculpt parameters were never received. |

A permission denial stops that asset: the renderer does not retry another capability to get around it (only transient 5xx failures try the next offered capability), and it does not fall back to a different asset.

`status` is `complete` only when every observed prim was drawn from real mesh geometry and every referenced texture decoded fully. Even then it describes the prims the bot has *observed* in this region (see limitations).

## Privacy and policy

- Mesh and texture bytes are decoded in memory and discarded: no asset cache, no export, no external image service. The only files written are the PNGs and `report.json`.
- The report omits mesh asset ids and capability URLs. It does list the texture UUIDs referenced by each face, which are the same TextureEntry ids already visible through `primRead`.
- The renderer asks the region only for what a viewer could ask for with the bot's own session; denied assets stay denied.
- Console use requires the local console; a remote chat/IM commander cannot write local files.

## Limitations

- A root whose mesh/sculpt parameters were never received is refused outright (it cannot be told from a parametric prim); children in that state are reported as `mesh-parameters-unknown`.
- Only LLMesh geometry is drawn. Parametric prims, sculpt maps and animesh are reported, not rendered, so a linkset that mixes them is at best `partial`.
- Orthographic cameras only; no perspective, shadows, materials/normal/specular maps, glow, particles, projectors, rigged deformation or flexible motion. Alpha is a 0.5 cutout, not blending.
- Colour is base colour × texture; no sky, windlight or lighting from the region. Fullbright is respected.
- Face texture repeat, offset and rotation are applied from the TextureEntry; the transform order has not been compared against live viewer output.
- Link numbers in reports are render ordinals (root = 1, children by local id), **not** `llGetLinkNumber()` values.
- Membership is what the bot has observed (`ObjectUpdate` parent links, same as the rest of `Prims`); a linkset not yet fully streamed can be missing children. The status therefore never claims the *whole* in-world object is shown.
- The pure-Java JPEG 2000 decoder was checked against OpenJPEG on seven original fixtures (all progression orders, tiles, precincts, layers, reversible and irreversible transforms). It does not support region-of-interest (RGN), progression order changes (POC), packed packet headers (PPM/PPT), selective arithmetic-coder bypass, subsampled components, more than four components or more than 30 bit-planes; those textures are reported as `texture-unsupported`.
- Textures are clamped to 1024 px and 1 MiB of codestream by default (`Options.textureBytes`).
- HTTP redirects follow the JDK default; the exact query form used for `ViewerAsset`/`GetMesh2` (`mesh_id=`/`texture_id=`) follows the public viewer documentation and has not been confirmed against a live region.

## Offline coverage versus live verification

Everything here was verified **offline** only: no login, grid, real asset, rez, edit, database or push was involved.

- `LlMeshTest`, `J2cDecoderTest`, `ViewsTest`, `ObjectRendererTest`, `CapsAssetSourceTest`, `AssetFetchTest` and `PrimRenderTest` (all under `tests`) drive the real decode-to-render path with **original synthetic** assets: asymmetric box/pyramid LLMesh files written by the test, JPEG 2000 codestreams that OpenJPEG encoded from an arithmetic pattern, and a mock region that answers ranged GETs, refusals, failures and truncation.
- They cover the non-cardinal heading and tilt cases by comparing visible face areas with analytic projection (Euler 20/10/57, −35/70/200, …), the Z 57° plate that shows a different side to north than Z 0 or Z 180, child position/rotation composition, occlusion, back-face tinting, texture orientation, labels and the status banner, and every gap code above.
- `PrimRenderTest` feeds the real `Objects` handler with synthetic `ObjectUpdate`, compressed update and `ObjectProperties` packets, proving the tracked Sculpt/TextureEntry/transform state, the read-only request set, and the file-writing command contract.
- **Not live-verified**: real region capability URL shapes and responses, real Second Life meshes and textures (including unusual LLMesh headers, LOD behavior, texture coordinates), and visual agreement with a viewer. Treat the first live render as an acceptance test and compare it against the viewer before relying on it for placement.
