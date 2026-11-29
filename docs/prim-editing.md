# Prim editing and bot-driven HUD interrogation

`Handlers.Prims` exposes console commands and `bot.api().prims()` for prim work. `Prims.Layout`, `PrimTracking`, `TextureEntry`, `PrimPackets`, `Capture`, and `TaskInventory` implement snapshots, explicit patches, protocol codecs and bounded readback. This does not implement equipment gameplay or change GPHUD sources.

## Local runtime setup

Build offline with JDK 25 and Maven; the existing compilation/runtime target remains Java 17:

```powershell
mvn test
mvn package
java -jar ".\bin\JSLBot-Release-jar-with-dependencies.jar" "C:\bot\account.config" --console
```

The existing launcher creates a **serialized Java configuration**, not an INI file, and prompts locally if it does not exist. New configurations include both `Prims` and develop's `Auditor`. This branch includes develop's existing handlers and configuration behavior; it does not disable auditing or rewrite existing configurations.

For an existing configuration, preserve its full `handlers` list and append `,Prims` once using your existing `Configuration` integration, before constructing the bot. Retain `Auditor` and any custom handlers; keep `Objects`, `CnC`, `Agent`, `Regions` and `Inventory` loaded. Merely updating the jar does not add `Prims` to an existing serialized config. Optional `Prims.spacingMillis` defaults to 200 and must be 100..10000. `Prims.captureTimeoutMillis` defaults to 180000 and must be 1000..900000; increase it explicitly for unusually large linksets.

An offline packaged initialization check is also available after `mvn verify`:

```powershell
java -cp ".\bin\test-classes;.\bin\JSLBot-Release-jar-with-dependencies.jar" net.coagulate.JSLBot.InitializationTest
```

On Linux, use `:` instead of `;` between classpath entries. This uses a synthetic in-memory configuration, initializes `Auditor` and `Prims` from the jar, and never starts/logs in the bot or reads an account config.

Use the bot's normal locally configured account/grid login. The account must own or have simulator Modify rights on the objects. Keep `CnC.authoriser=OwnerOnly` with its configured owner identity for remote commands. The local console is trusted, but still requires explicit write/destructive confirmations. File commands require actual local-console provenance, not a remote caller's name. The Java API is for trusted in-process callers.

No extra credentials are introduced. Never send account configuration, passwords, capability URLs, or complete chat/network logs to another agent. Share only the structured capture output. Tests never log into a grid. The module does not silently attach, detach, or rez an inventory HUD: normal login/auto-attachment must make the HUD available on the bot's avatar.

## Interrogate the HUD yourself through JSLBot

After normal login/auto-attachment, wait for a stable expanded HUD and use:

```text
hudDiscover
primRead target <HUD-root-UUID-returned-by-hudDiscover>
hudCapture target <HUD-root-UUID> file "C:\hud\expanded.json" state expanded
```

**The export is the output of bot interrogation, not a prerequisite the user must produce.** `hudDiscover` examines the bot avatar's actual parent/attachment relationships and HUD attachment points 31..38. It does not inspect another avatar's private HUD or assume that an attachment UUID survives login. Select by the current UUID when several HUDs are worn. Other selectors are `local:12345` and `name:Exact prim name`; ambiguous names are rejected. If exactly one worn HUD exists, `hudCapture` can omit `target`.

Viewer packets do not provide an authoritative link-number map. A complete capture therefore needs the approved helper **explicitly installed in the root**:

```text
primHelperInstall target <HUD-root-UUID>
primHelperInstall target <HUD-root-UUID> execute true confirmInstall true
hudCapture target <HUD-root-UUID> file "C:\hud\expanded.json" state expanded
```

The first command only previews. Installation creates a zero-cost source inventory item through `NewFileAgentInventory`, copies it into the prim stopped, and compiles/enables it through `UpdateScriptTask`. The source item remains in agent inventory; partial installation/compile failures are errors, not success. Paid uploads are rejected. The module does not install it during discovery, read or capture.

For an upload-free capture, install `resources\JSLPrimCapture.lsl` yourself using your existing viewer/task inventory setup. Its default authorized bot is the object's owner; for an editable object owned by another account, explicitly configure `BOT` and `OWNER` in the helper before installing. Installation through JSLBot binds both identities automatically. The capture path only reads; its separate floating-text path requires an explicit authenticated write request.

Capture refreshes full geometry and object properties, then reconciles helper UUIDs/link numbers with circuit-local IDs. It requires all links and faces, matching root identity and actual prim count, with bounded source-checked chunk assembly. Incomplete updates, unavailable permissions, missing helpers, changed linksets or connection drift are errors. `primFind` reports explicit unknowns; it is not a complete HUD capture.

The JSON contains actual prim count; link numbers/UUIDs/local IDs/names; root placement or attachment transform; root-relative child transforms; scale; raw shape fields; face count; texture UUIDs, RGB/alpha/glow/fullbright and UV repeat/offset/rotation; floating text; and the original texture-entry bytes/media URL. Record minimized, popup-open, or other runtime states in **separate labelled captures**. It is a sequential measured snapshot, not a claim that animated/runtime geometry is frozen atomically.

Existing output files are not overwritten. Use a new file name for each capture. Current source constants and historical builder exports are expectations, not current measurements:

```text
hudCheck file "C:\hud\expanded.json" constants "C:\references\LSHUDConstants.lsl"
```

Aliases at a link number are allowed. Numeric coverage is checked; a constant such as `HUD_HP_BAR` is not assumed to be the literal prim name. The captured UUID-to-link map provides that binding.

## Java API

```java
var prims = bot.api().prims(); // bot is already normally logged in; this does not start a login
var candidates = prims.discoverHUDs();
var measured = prims.captureHUD(null, "expanded"); // only when exactly one HUD is worn
Files.writeString(Path.of("C:\\hud\\expanded.json"), Layout.JSON.toJson(measured),
                  StandardOpenOption.CREATE_NEW);
var layout = Layout.parse(Files.readString(Path.of("C:\\hud\\layout.json")), Layout.Document.class);
var preview = prims.apply(measured, layout, Prims.Options.preview());
// Explicit operator intent is required for execute/topology/delete/script-pausing options.
```

Import `net.coagulate.JSLBot.Prims.Layout`, `net.coagulate.JSLBot.Handlers.Prims` and the Java NIO classes. Typed methods also include `resolve`, `selectPrim`, `setPrim`, `rezPrim`, `linkExisting`, `delinkExisting`, `derezPrim`, `taskList`, `taskAdd`, `taskRemove`, `scriptRunning`, `setScriptRunning`, `resetScript`, `uploadScript` and `installHelper`. Exceptions propagate to Java callers; command failures are reported by the existing command framework.

## Layouts, direct edits and safeguards

Layout JSON is `{ "version": 1, "root": "<captured root UUID>", "edits": [...] }`. Each edit explicitly says `action` (`update`, `add`, `remove`) and `link`. Updates/removals must include the captured `uuid`. Unmentioned fields/prims remain untouched; omission is never deletion. Unknown/duplicate JSON fields, invalid numbers, duplicate links/faces, incomplete shapes or identity mismatches are rejected.

An update may supply `name`, `description`, `position` (`x,y,z`), `rotation` (normalized `x,y,z,w`), `scale`, partial `shape`, `faces`, or `text` (`value,colour,alpha`). Each face patch supplies `face` and optional `texture`, `colour`, `alpha`, `glow`, `fullbright`, `repeatU`, `repeatV`, `offsetU`, `offsetV`, `rotation` (UV angle in radians). Face numbers start at zero. RGB/alpha/glow are 0..1, UV offsets -1..1, and scale is positive and at most 64 metres. Shape keys are the generated `ObjectShape_bObjectData` `v*` wire names; signed-byte values use their unsigned two's-complement representation.

```text
hudDiff baseline "C:\hud\expanded.json" layout "C:\hud\layout.json"
hudApply baseline "C:\hud\expanded.json" layout "C:\hud\layout.json"
hudApply baseline "C:\hud\expanded.json" layout "C:\hud\layout.json" execute true pauseScripts true
```

Direct geometry/name/description patches can use `primSet target <UUID> file "C:\hud\patch.json" execute true`. Face/text patches need the measured `baseline` parameter, or `hudApply`. Separate shape changes from face edits and recapture first, because shape changes can change the face count. `primSet` also accepts compact inline `patch` JSON for authorized non-file callers.

Structural apply additionally requires `confirmTopology true`; removals require `confirmDelete true`. It rejects structure changes on worn attachments: construct an explicitly rezzed editable copy. New layout prim positions/rotations are root-relative; `primRez` specifications are world-space. New links must be consecutive requested postconditions, not assumed packet-assigned numbers.

The root UUID and existing source-addressed links are protected. Layout removal cannot touch links 1..78 (or all existing links in a smaller baseline); only trailing unprotected children may be removed. Every topology change re-reads the map before proceeding. Safe standalone linking uses `primLink baseline ... child <UUID> execute true confirmTopology true pauseScripts true`. `primDelink baseline ... link <final-child-link> execute true confirmTopology true pauseScripts true` is restricted to the final child and intentionally leaves runtime scripts paused for explicit review/recovery.

Apply checks the baseline against fresh measured state before writing. Explicit script pausing records originally running task scripts, excludes the capture helper, and restores changed running states only after postconditions pass. A mismatch/timeout/compile failure stops the operation; it is not atomic and there is no promised rollback. Partial errors report created UUIDs, observed link maps and scripts still needing recovery. Do not blindly retry rez, no-copy transfer, derez, or topology after a timeout.

Take/trash/return a rezzed unparented root with `primDerez target ... destination take|trash|return folder <folder-UUID> execute true confirmDelete true`. `primDelete` is the trash variant. Take/trash require an explicit destination folder; return does not. `objectReturn` now delegates to the guarded module and also requires both confirmations. No destructive default remains on that legacy path.

## Task inventory and scripts

```text
primTaskList target <prim-UUID>
primTaskAdd target <prim-UUID> item <agent-inventory-item-UUID> execute true
primScriptRunning target <prim-UUID> item <task-script-UUID>
primScriptRunning target <prim-UUID> item <task-script-UUID> running false execute true
primScriptUpload target <prim-UUID> item <task-script-UUID> file "C:\hud\preprocessed.lsl" execute true confirmReplace true
primScriptReset target <prim-UUID> item <task-script-UUID> execute true confirmReset true
primTaskRemove target <prim-UUID> item <task-item-UUID> execute true confirmRemove true
primHelperRemove target <root-UUID> execute true confirmRemove true
```

Scripts copied from inventory start stopped. A no-copy item move additionally needs `allowNoCopy true`. Same-name replacement is never implicit. `primTaskReplace` aliases task-script source replacement through `primScriptUpload`; non-script replacements use separately confirmed removal and addition. Source must be preprocessed LSL; `#include`/`#define` input is rejected rather than silently compiled incorrectly. Upload defaults to stopped; add `running true` only intentionally. Reset is reported as submitted because the protocol has no reset-completion response.

Wait for the normal initial inventory download to finish before task-add/helper-install operations. Inventory searches intentionally reject use during bootstrap; incoming item metadata is cached without invoking those readiness-gated searches.

## Provisional equipment-strip example

Only document these proposed links/names; they are not implemented equipment commands:

| Link | Exact proposed touch name | Prim |
| --- | --- | --- |
| 79 | `!!equip_bg` | Panel background |
| 80 | `Equipment.menu Weapon` | Weapon plate |
| 81 | `Equipment.menu Armor` | Armor plate |
| 82 | `Equipment.menu Accessory` | Accessory plate |

Create four `add` edits with those links/names, `uuid: null`, and **measured** root-relative `position`, `rotation` and `scale`. Use a box shape (default for new prims), then face texture/UV patches from real art UUIDs. For example, the Weapon edit has this deliberately unbound planning form:

```json
{"action":"add","link":80,"uuid":null,"name":"Equipment.menu Weapon",
 "position":null,"rotation":null,"scale":null,"shape":null,"faces":[],"text":null}
```

It intentionally fails validation until measurements replace all required null transforms/scale. Build the analogous background/Armor/Accessory entries at 79/81/82; append any extra measured panel prims after them. Category labels, hex outlines and honeycomb detailing can be baked into manually uploaded texture art. No texture upload, invented dimensions or actual equipment geometry is performed by this module.

Keep links 1..78 and popup links 62..78 unchanged. `Equipment.menu` and equipment item/texture state are proposed GPHUD-side contracts, not implemented server APIs. Runtime layout, minimization/fading and popup anchoring still require separate HUD work.

## Verification boundary

The test suite is offline and covers layout validation/diff, packet bytes, full/compressed/terse state, face preservation, helper chunk assembly, inventory transfers, compilation response handling and preview safeguards. Actual Second Life login/auto-attachment, helper LSL compilation, simulator permissions/link ordering, task transfers and visual HUD results still require a later operator-controlled grid check on a copy. No actual existing HUD snapshot is claimed until `hudCapture` completes against a configured bot.
