# Prim editing and bot-driven HUD interrogation

`Handlers.Prims` exposes console commands and `bot.api().prims()` for prim work. `Prims.Layout`, `PrimTracking`, `TextureEntry`, `PrimPackets`, `Capture`, `TaskInventory` and `InventoryHandoff` implement snapshots, explicit patches, protocol codecs, bounded readback and confirmed inventory/attachment handoff. This does not implement equipment gameplay or change GPHUD sources.

## Local runtime setup

Build offline with JDK 25 and Maven; the existing compilation/runtime target remains Java 17:

```powershell
mvn test
mvn package
java -jar ".\bin\JSLBot-Release-jar-with-dependencies.jar" "C:\bot\account.config" --console
```

The existing launcher creates a **serialized Java configuration**, not an INI file, and prompts locally if it does not exist. New configurations include both `Prims` and develop's `Auditor`. This branch includes develop's existing handlers and configuration behavior; it does not disable auditing or rewrite existing configurations.

For an existing configuration, preserve its full `handlers` list and append `,Prims` once using your existing `Configuration` integration, before constructing the bot. Retain `Auditor` and any custom handlers; keep `Objects`, `CnC`, `Agent`, `Regions` and `Inventory` loaded. Merely updating the jar does not add `Prims` to an existing serialized config. Optional `Prims.spacingMillis` defaults to 200 and must be 100..10000. `Prims.captureTimeoutMillis` defaults to 180000 and must be 1000..900000; increase it explicitly for unusually large linksets.

Fresh-read and helper-metadata timeouts default to 15000 ms each (`Prims.refreshTimeoutMillis`, `Prims.helperTimeoutMillis`, range 10..60000). Startup discovery observes up to 10000 ms (`Prims.discoveryTimeoutMillis`, range 500..30000); after startup it can finish when nonempty membership has been quiet for 750 ms. These are bounded observation windows, not proof that another auto-attachment cannot arrive later. No configuration changes are needed to use the defaults.

An offline packaged initialization check is also available after `mvn verify`:

```powershell
java -cp ".\bin\test-classes;.\bin\JSLBot-Release-jar-with-dependencies.jar" net.coagulate.JSLBot.InitializationTest
```

On Linux, use `:` instead of `;` between classpath entries. This uses a synthetic in-memory configuration, initializes `Auditor` and `Prims` from the jar, and never starts/logs in the bot or reads an account config.

Use the bot's normal locally configured account/grid login. Read-only discovery identifies the wearer by attachment parentage, independently of object ownership; an experience-attached HUD may still belong to another account. Editing generally requires ownership or simulator Modify rights, but foreign-owned worn attachments are read-only through this module. Use a separate bot-owned editable working copy before task/script inspection, edits or helper installation. Keep `CnC.authoriser=OwnerOnly` with its configured owner identity for remote commands. The local console is trusted, but still requires explicit write/destructive confirmations. File commands require actual local-console provenance, not a remote caller's name. The Java API is for trusted in-process callers.

No extra credentials are introduced. Never send account configuration, passwords, capability URLs, or complete chat/network logs to another agent. Share only the structured capture output. Tests never log into a grid. The module does not silently attach, detach, or rez an inventory HUD: normal login/auto-attachment must make the HUD available on the bot's avatar.

## Add prim next-owner bits and take a non-destructive inventory copy

`primFind` and fresh `primRead` expose unsigned `baseMask` and `nextOwnerMask`.
Missing full `ObjectProperties` fields are JSON `null` with explicit unknowns;
family/owner masks are never used to infer them.

```text
primNextOwner target <exact-standalone-root-UUID> permissions modify,copy,transfer
primNextOwner target <exact-standalone-root-UUID> permissions modify,copy,transfer execute true confirmPermissions true
primDerez target <exact-standalone-root-UUID> destination copy folder <owned-agent-folder-UUID>
primDerez target <exact-standalone-root-UUID> destination copy folder <owned-agent-folder-UUID> execute true
inventoryItem item <returned-new-inventory-item-UUID>
inventorySend item <returned-new-inventory-item-UUID> target <recipient-avatar-UUID>
```

The next-owner command previews with fresh reads by default. It uses the existing
running capture helper to prove **complete linkset membership**, then requires
fresh full properties and bot ownership/Modify on every member of an unattached,
unparented root. It does not install or start a helper. Missing capture evidence,
unknown masks, membership/identity drift or insufficient rights fail closed.
Fresh full `ObjectProperties` proves ownership. The separate `ObjectUpdate`
sound/particle `OwnerID` observation may be missing/zero on ordinary prims and
is not contrary evidence; an explicit nonzero conflicting update owner still
rejects both permission additions and take-copy.
Only comma-separated `modify`, `copy`, `transfer` additions are supported:
`ObjectPermissions` uses field `PERM_NEXT_OWNER` (`0x10`), `Set=1`,
`Override=false`, with at most 32 members per packet. No bits are cleared and
base/owner/group/everyone masks, geometry, inventory and script permissions are
not written. Fresh final readbacks report every prim's before/after next-owner
mask and missing requested bits; `partial-simulator-capped` is **not verified
permission success**. Lost readbacks or unexpected changes are errors, with
submitted local IDs and no automatic rollback or mutation retry.

`destination copy` uses `DRD_ACQUIRE_TO_AGENT_INVENTORY` (`1`), not take (`4`).
It requires an exact bot-owned standalone root with observed Base/Owner Copy,
an explicit cached owned Objects/custom folder, and `execute true`; it does
**not** require `confirmDelete`. It never detaches, deletes, changes permissions,
stops scripts, or sends an offer automatically. Initial inventory download must
be complete. A fresh folder baseline precedes the single DeRez request.

`BulkUpdateInventory` (including `GenericMessage` and `LargeGenericMessage`)
updates cached folders and items over UDP or EventQueue. `SimApproved=false`
on `UpdateCreateInventoryItem` is ambiguous, not a refusal: the bot checks
nonzero item IDs with `FetchInventory2` rather than trusting the notification.
Bulk items, approved creations and service-confirmed items can
correlate the new item by DeRez transaction, agent, session, region, folder,
identity, object types and labels. Identical repeated notifications are harmless;
conflicting/multiple items or incomplete evidence are errors. If that
notification is absent, one folder fetch allows only a sole matching new arrival,
preserved existing items and no contradictory known transaction. Subfolders in
Objects are allowed; exclusive script-backup folder checks remain unchanged.
The fallback cannot certify provenance amid an unseen concurrent identical
arrival: keep this folder free of concurrent operations. Current
[OpenSim's asynchronous derez queue](https://github.com/opensim/opensim/blob/master/OpenSim/Region/Framework/Scenes/AsyncSceneObjectGroupDeleter.cs)
does not carry the transaction into its inventory-copy work; the
[viewer reads inventory transaction IDs](https://github.com/secondlife/viewer/blob/develop/indra/newview/llinventorymodel.cpp),
but a server is not assumed to echo them reliably.

The delivery wait uses `Prims.handoffTimeoutMillis` and folder fetches use the
existing CAPS connect/read timeouts. **DeRez is never automatically repeated**:
a timeout/ambiguity reports outcome unknown with transaction/root/local IDs,
because the inventory copy may already exist. Success also requires fresh
readback that the original root retains the same UUID/local identity. The result
contains the new item UUID/name/folder/types, actual base/owner/next-owner/
everyone/group masks, group-owned state and flags, plus its correlation method.
That cached UUID is immediately usable by `inventorySend`.

`inventorySend` returns `offerTransaction=<UUID>`, exactly the outgoing inventory
offer's IM ID. Packet submission is **not recipient acceptance or delivery**.
Inspect actual inventory masks/flags before offering; requested prim bits are
not handoff eligibility evidence. Restricted contents remain restricted:
being a script's creator or previous owner is not proof of current Modify
permission or recompilable source. These commands never broaden protected
script/helper permissions, remove scripts, or publish their source/configuration.
Object Modify alone does not certify a fully editable set of contents.

For editable HUD handoffs, use the separate **opt-in checked offer**, not raw
`inventorySend`:

```text
inventorySendChecked item <actual-agent-inventory-object-UUID> target <recipient-avatar-UUID> permissions modify,copy,transfer
inventorySendChecked item <actual-agent-inventory-object-UUID> target <recipient-avatar-UUID> permissions modify,copy,transfer execute true confirmSend true
```

Default is read-only preview. Expected bits must be explicit; only Modify, Copy
and Transfer are supported. The exact owned nongroup object (asset type 6,
inventory type 6/17; never a link) is freshly fetched with `FetchInventory2`.
Every requested recipient bit must appear in **base AND owner AND next-owner**
on that actual inventory item. Effective sender base/owner **Copy and Transfer**
are separately required, even when not requested for the recipient; no no-Copy
move fallback exists. Execute requires both flags and a second fresh exact-item
read immediately before submission; metadata/session/identity drift or unknown
fields block the offer. Only metadata is read; no assets or script sources are
fetched, and no permissions or contents are changed.

`rights` reports unsigned observed masks, `missingExpected`, each mask's missing
bits, and `missingSenderPrerequisites`. Rejection sends nothing. For example,
base/owner `581632` with actual inventory next-owner `524288` lacks recipient
**Modify, Copy and Transfer**, irrespective of the source linkset's prim masks.
These are inventory-item rights, not in-world prim editing rights. Passing the
gate does not certify editable contained scripts, recipient acceptance/delivery,
or received permissions; success is only
`offer-submitted-recipient-unverified` with the outgoing `offerTransaction`.
Perform recipient-side readback separately. There is no automatic retry or
permission repair; private helper/test-script defaults remain unchanged.
Existing `inventorySend` and its Java APIs retain their raw, unchecked behavior.
Typed checked API: `sendInventoryChecked(item, recipient, expectedBits, execute,
confirmSend)` on `bot.api().prims()`.

Typed prim APIs are `addNextOwner(root, bits, execute, confirmPermissions)` and
`takeCopy(root, folder, execute)` (also `derezPrim(..., "copy", ...)`).
No new credentials or configuration are introduced; keep `Inventory`, `Objects`,
`Prims` and normal command authorization enabled.

### One-shot versioned warm-build handoff

For a currently registered **rezzed, unattached** owned root, use a new UUID
for each handoff. The registration UUID and build revision come from the warm
registration/apply receipt; the build revision is not the JSON schema version.

```text
hudWarmHandoff id <new-handoff-UUID> root <root-UUID> registration <registration-UUID> revision <build-revision> folder <owned-folder-UUID> target <recipient-UUID> permissions modify,copy,transfer
hudWarmHandoff id <new-handoff-UUID> root <root-UUID> registration <registration-UUID> revision <build-revision> folder <owned-folder-UUID> target <recipient-UUID> permissions modify,copy,transfer execute true confirmCopy true confirmSend true
```

The default is preview; it does not create a journal or perform live checks.
Execution requires both confirmations, revalidates the exact warm registration
and full recorded layout, takes one non-destructive copy, checks the actual
copied item's current permissions and submits at most one checked offer.
It does not rename anything by default. To rename the **working root** before
copying, explicitly supply `rename "new name" confirmRename true confirmRuntime
true`; this is an actual working-copy edit and may advance the build revision.
Scripts can redraw or override prim properties.

The append-only `handoff-<handoff-UUID>.jsonl` beside the warm build journal
records intent and transaction IDs before copy and offer submission, plus any
observed item and permission evidence. Reusing the ID in that journal directory
never retries; it reports the last journaled state. This is not a global ID
registry across different journal directories. Timeouts and lost acknowledgements are uncertain:
inspect the reported item/transactions and reconcile manually before deciding
on any new handoff ID. If the copied item is observed only through the
exclusive-folder-arrival fallback rather than the copy transaction, the wrapper
stops before offering. A receipt proves source-revision provenance and a
transaction-correlated inventory copy, not that complete copied asset contents
match the recorded layout, that scripts are editable, or that the recipient
accepted or received the offer. Cold-start/fresh-rez records require a new
registration; they are not trusted as warm bindings.

### Inspect inventory candidates without edit permission

```text
inventoryInspect item <exact-agent-inventory-item-UUID>
```

This separate read-only command performs a fresh `FetchInventory2` metadata read,
requires same-agent ownership and unchanged connection context, and does not
require Modify, Copy or object type. It reports item/folder UUIDs, types,
name/description, all unsigned permission masks and flags, creation date,
creator/owner/group, sale information and the observed asset UUID. Inventory
links (type 24) are inspected as links: their target UUID is reported in `asset`
without following it. No assets/source are fetched and nothing is mutated.
Missing/failed metadata is an error, not a cached success or automatic retry.
The typed API is `inspectInventory(item)`. Existing `inventoryItem`,
`inventoryObject` and edit/rez permission guards remain unchanged.

Use this path to inspect possible copies after an ambiguous take-copy; inspection
does not prove a candidate belongs to that transaction and does not repeat DeRez.
Fallback diagnostics distinguish missing arrival, multiple new candidates,
changed folder baselines and foreign transaction evidence. Candidate UUIDs are
for inspection only, not proof of attribution.
Single-packet DeRez requests use `PacketCount=1`, `PacketNumber=0` (zero-based).

### Move one inventory item to Trash

```text
inventoryDelete item <exact-inventory-item-UUID>
inventoryDelete item <exact-inventory-item-UUID> execute true confirmDelete true
```

The first command previews the item name, source folder and system Trash UUID.
The second moves that one item without renaming it. Use the **inventory item**
UUID, not a name, asset UUID, in-world prim UUID or folder. Like the viewer's
[Delete action](https://github.com/secondlife/viewer/blob/develop/indra/newview/llinventorybridge.cpp),
this is recoverable: the item remains in inventory and can be restored in the
viewer. An item already anywhere under Trash is refused; **there is no
permanent-delete or empty-Trash mode**.

The typed API is `Prims.deleteInventory(item, execute, confirmDelete)`.
It requires a completed inventory download, a fresh bot-owned item, a known
owned folder path and an unambiguous system Trash. It refuses links, worn
objects, unknown attachment mappings, clothing/body parts (wear state is not
tracked), and unsupported or inconsistent item types. No Copy or Modify
permission is needed. No attachments are removed.

Success requires a fresh `FetchInventory2` response for that exact item with
Trash as its parent; a sent packet or missing item is not proof. Only the
readback is polled, never the move. On an unverified result, use
`inventoryInspect item <UUID>` and check the folder before trying again.

## Receive and explicitly wear an editable working copy

Keep `Inventory`, `Objects`, `CnC` and `Prims` enabled and wait for the normal initial inventory download. No new handler/configuration or credentials are required. Have the owner offer a trusted, **modifiable object copy** to the bot through the viewer's agent-to-agent inventory offer. Existing scripts in an object may run when it is attached; this interface does not automatically install, inspect or pause them.

```text
inventoryOffers
inventoryAccept offer <offer-transaction-UUID> item <offered-inventory-item-UUID>
inventoryAccept offer <offer-transaction-UUID> item <offered-inventory-item-UUID> execute true confirmAccept true
inventoryItem item <delivered-inventory-item-UUID>
hudDiscover
primAttach item <delivered-inventory-item-UUID> point 37
primAttach item <delivered-inventory-item-UUID> point 37 execute true confirmAttach true
```

The first accept/attach invocation only previews. Choose **a currently vacant point**, not necessarily 37: allowed points are 31..38, never point 0/default or body points. Offers are only recorded, never automatically accepted or declined. `inventoryOffers` includes status/detail for retained offers without session credentials. Offers expire after 15 minutes and cannot be accepted across a session/circuit change. Acceptance requires both the selected transaction and exact item UUID; it defaults to the bot's Objects folder, or takes `folder <cached-owned-Objects-or-custom-folder-UUID>`.

Acceptance uses the transaction-correlated `InventoryAccepted` reply and destination-folder UUID. A fresh, ID-checked `FetchInventory2` response must confirm the item in that folder with bot ownership and Modify permission. A successful reply alone is not delivery. `inventoryItem` always refreshes rather than trusting stale cache metadata; bootstrap-incomplete, unavailable CAPS, absent items, wrong IDs/owners or insufficient permissions are errors. An unverified acceptance is not resubmitted automatically: inspect the item and request a new copy if needed. Acceptance **never attaches** anything.

A hidden/zero asset UUID is not a delivery/editability failure for these item-based operations. The nonzero inventory item UUID identifies the object, and `RezSingleAttachmentFromInv` carries no asset UUID. `inventoryItem` preserves the simulator-reported asset value without looking it up. Object Modify permission does not grant access to restricted contents; per-content permissions and asset-dependent safeguards remain unchanged.

`primAttach` independently refreshes the item, reads existing attachments and rejects an occupied point or an already worn item. It sends the protocol's **add-only** flag, not replacement, and requires `allowNoCopy true` additionally for no-copy objects. Completion requires a new root carrying the exact `AttachItemID` name-value, bot parentage/ownership/Modify permission, the requested point and preservation of previous attachment UUIDs/points. Name similarity is not sufficient. `primRead` exposes `attachmentItemId`; inventory IDs and in-world root UUIDs are different identities.

Do not silently remove the current LSCS HUD to make room. If you intentionally need its point, first confirm that the separate editable copy exists, then use this **separate** step:

```text
primDetach target <current-LSCS-root-UUID> replacement <verified-working-copy-inventory-item-UUID>
primDetach target <current-LSCS-root-UUID> replacement <verified-working-copy-inventory-item-UUID> execute true confirmDetach true confirmForeignDetach true
```

Detach targets one unambiguous root worn by the bot at a HUD point. The replacement is freshly verified before any removal, but is **not attached automatically**. Foreign-owned/temporary attachments require the additional `confirmForeignDetach` acknowledgment: removing one may make it disappear without putting a copy in the bot's inventory, and the owner may need to reissue it. This wearer-only, explicitly confirmed removal does not permit foreign script/task inspection or prim edits. Owned attachments do not require that extra flag. Other attachments must remain present at their original points.

The production LSCS HUD can be reissued on every login or region entry. Discover attachments again and explicitly detach the newly issued production root after verifying the working copy; do not assume an earlier detach persists or reuse its old UUID. The module does not automatically detach it. Select the copy by its known inventory item mapping rather than an ambiguous LSCS name.

An absent `AttachItemID`, or one equal to the in-world root UUID, is not a usable inventory identity. Such temporary/unmapped attachments are verified detached when the root disappears from the bot's attachments, without requesting inventory for the root UUID. The result reports no inventory return and does not promise recovery. Owned inventory-backed attachments retain the original-item inventory refresh after detachment.

Failures report selected inventory/root IDs, points, prior attachments and recovery limits; they never trigger automatic detach, replace, reattach, trash or retry. If attach times out, it may already have worn the copy: inspect `hudDiscover`, `primRead` and `inventoryItem` before repeating. If detach times out, the old HUD may still be worn. Saved original inventory identity is reported when available; no rollback or recovery of a foreign temporary HUD is promised.

**Protocol limits:** acceptance currently supports online agent offers of one object with the standard 17-byte bucket. Task-object offers and folder/non-object/offline/group-flagged agent offers are listed but cannot be accepted by this path; group-notice transfers are not captured. A grid that remaps the offered inventory UUID, omits `AttachItemID`, rejects add-only attachment or refuses a temporary HUD's detach yields an explicit unverified result, not a name-based guess or forced removal. Runtime attachment packets do not maintain Current Outfit Folder links or guarantee persistence across login. No inventory-offer or detach-completion acknowledgment is assumed; inventory refresh and avatar/object updates provide readback.

Optional `Prims.handoffTimeoutMillis` defaults to 15000 (range 10..120000) for delivery/attachment readback, in addition to existing CAPS HTTP timeouts. All waiting commands use the existing bounded prim worker; `inventoryOffers` is immediate. Typed equivalents are `pendingInventoryOffers`, `acceptInventory`, `inventoryObject`, `attachInventory` and `detachAttachment` on `bot.api().prims()`, using a separate API thread.

## Explicitly rez one separate inventory working copy

`inventoryRez` uses `RezObject`, not `ObjectAdd` or an attachment packet. It
previews by default and requires both confirmations to send one request:

```text
inventoryRez item <unworn-inventory-object-UUID> expectedLinks 78
inventoryRez item <unworn-inventory-object-UUID> expectedLinks 78 execute true confirmRez true
```

`expectedLinks` is mandatory: agent inventory metadata has no link count. Use the
verified source count, not a guessed count. The typed API is
`rezInventory(item, optionalRayEnd, expectedLinks, execute, confirmRez)`.
It independently refreshes the source before submission and after readback,
requiring bot ownership, object type, Copy and Modify. `RemoveItem` is false;
no-copy moves are never supported. Hidden zero asset IDs are preserved in the
viewer-compatible inventory checksum; no asset upload is involved.

**Worn source items are rejected**, including when attachment state changes
during preflight. This follows the official viewer's rez-on-land/object checks.
No automatic detach, reattach or inventory duplication is performed. Obtain an
unworn editable item or separately approve/manage unwearing through the viewer
or existing attachment commands. Missing/zero `AttachItemID` mappings prevent
proving the item is unworn and therefore still block the command. An explicit
nonzero `AttachItemID` equal to the attachment's root UUID is different: the
[official viewer's `isTempAttachment`](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/llviewerobject.cpp#L7580-L7583)
classifies that as a temporary attachment. Its
[identity extraction](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/llviewerobject.cpp#L7634-L7647)
leaves an absent mapping null; it does not invent the root-ID sentinel.
A verified unrelated temporary attachment does not block this source's rez
and remains preserved at its existing point, without requiring Modify rights.
Any mapping equal to the selected source item still rejects rez, including a
root-equals-source sentinel. Names, ownership and permission masks are not used
to infer temporary attachment status.

Placement refreshes the avatar and every seated-parent transform, rather than
using the bot's possibly seat-relative status position. The default vertical
ground ray is 2m east of the avatar, from 2m above its world Z to 2m below
(bounded by Z 0..4096). A fresh `AgentDataUpdateRequest` supplies the active group;
no group, land or account configuration is changed. To choose another nearby
ray end, supply **all** `x`, `y`, `z` in region coordinates:

```text
inventoryRez item <unworn-inventory-object-UUID> expectedLinks 78 x 130 y 139 z 900
```

The end must be within 5m of the freshly resolved avatar and below the ray
start. Only standard 256m regions are supported. Coordinates describe the ray,
**not a guaranteed root center**: the simulator chooses the surface placement
and may shift the root for the inventory object's bounds. Inspect the preview;
do not reuse stale chair coordinates after the avatar moves.

### Existing platform surface placement

A terrain-directed ray at sky-platform height may be rejected with
`RezPositionNotFound`; do not repeat it blindly or assume it targets the floor.
Use an explicitly identified existing surface instead. No platform, seat,
attachment or script is edited by this path.

Select the actual platform prim in the viewer and copy its UUID, then use the
read-only `primRead target <platform-prim-UUID>`. Do not substitute an old control
cube, a name guess, or a bounding box inferred from a screenshot. Check fresh
geometry: pcode 9, a complete standalone/linked in-world parent chain, and
`noExtraParams: true`. The target must be an uncut, unsheared, unhollowed
ordinary box, with its local +Z face facing world +Z. Mesh/sculpt/extra-parameter,
tilted, missing and attachment surfaces are deliberately unsupported. For a
linked child, `state.position` is local: inspect ancestors with
`primRead target local:<parentId>` until parent 0; do not treat child coordinates
as region coordinates. The command itself refreshes and composes this chain.
Surface ownership/Modify is not required to use it as a ray target; land rez
permissions still apply.

After separately managing/confirming that the inventory source is unworn:

```text
inventoryRez item <unworn-inventory-object-UUID> expectedLinks 78 surface <platform-prim-UUID>
```

This preview computes a contact **on that measured top plane** at 2m east of the
fresh avatar world position. It refuses a point outside the top or within 5cm
of an edge; it does not automatically choose another surface. The contact must
be within 5m and at least 0.5m horizontally from the avatar. If necessary,
explicit `x`, `y`, `z` select a different region contact on the verified top
(within 1mm plane tolerance), not arbitrary sky coordinates. For an upright,
unparented box its top Z is `position.z + scale.z/2`; linked/yaw-rotated boxes
require the composed world transform.

```text
inventoryRez item <unworn-inventory-object-UUID> expectedLinks 78 surface <platform-prim-UUID> x <contact-X> y <contact-Y> z <top-Z>
```

The preview includes `target`, `contact`, `start` and `end`. The packet matches
the [viewer's object-targeted drop](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/lltooldraganddrop.cpp#L2524-L2527):
`RayTargetID` is the chosen prim, `BypassRaycast=0`,
`RayEndIsIntersection=false`, and the ray extends through the contact
([packet construction](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/lltooldraganddrop.cpp#L1880-L1949)).
Here it starts 1m above the contact and ends 1m below. The simulator still
raycasts/positions the copied object; a preview is not live rez success.
Immediately before submission, source/worn checks and the surface's identity,
shape, size, pose, parent chain and extra-parameter status are rechecked. A
changed surface aborts; no bypass, automatic retarget or retry occurs.

Only after inspecting a successful preview and obtaining explicit live
authorization, repeat that exact selection with `execute true confirmRez true`:

```text
inventoryRez item <unworn-inventory-object-UUID> expectedLinks 78 surface <platform-prim-UUID> execute true confirmRez true
```

Use one live operator and inspect for any created copy before a separately
authorized retry. The API overload adds the surface UUID before the two
booleans: `rezInventory(item, optionalContact, expectedLinks, surfaceUUID,
execute, confirmRez)`. Omitting `surface` preserves the original ground path;
neither path edits existing surface objects.

Readback requires one newly selected standalone root within 5m of the ground-ray
end or verified surface contact,
new local/UUID identities, a fresh `ObjectProperties` owner/Modify/source-name
check and exactly the expected number of new linkset members, quiet for 750ms.
Zero owner fields in object updates are not treated as permission denials.
Previous attachments must remain unchanged. Success reports the source item,
new root UUID/local ID, ownership/mask and link count. This is bounded
viewer-style observation, not a transaction-ID acknowledgment from the
simulator; concurrent matching rezzes are ambiguous. Link numbers are verified
by subsequent helper capture, not inferred from update order.

The observation uses `Prims.handoffTimeoutMillis` (default 15000ms), in addition
to the bounded fresh-read and inventory HTTP requests. A timeout, count
mismatch or partial failure reports observed root UUID/local IDs and the source
item. **A copy may already exist: never retry blindly.** No automatic cleanup,
object move, script install/reset/enable, upload or layout apply occurs. Existing
scripts contained in the inventory object may naturally run on rez.

After a separately authorized successful rez, use only the returned new root:

```text
primRead target <new-standalone-root-UUID>
hudCapture target <new-standalone-root-UUID> file "C:\hud\rezzed-copy.json" state rezzed-editable-copy
```

Capture uses an already installed/running helper; if it is missing, stopped or
nonresponsive, stop for approval rather than installing/recovering it. Never
substitute the worn production HUD. Background texture upload (including its
actual fee quote) and any in-world layout/script changes require separate
approval. The equipment preview's floating-text clearance remains unverified:
invisible anchor footprints are not glyph bounds, and future timer text can
collide across the two FX columns depending on font/zoom/countdown length.

## Interrogate the HUD yourself through JSLBot

To check what the bot is actually wearing, run `attachments` (no arguments) in the local console. Unlike `hudDiscover`, this includes body points, e.g. **2 = Skull**, and lists each observed root directly parented to the bot, not child prims, inventory search hits or Current Outfit Folder links. The prim worker requests fresh geometry and full properties; it does not require Modify rights, query task contents, change the outfit or read scripts.

The compact JSON has `scope`, `observedAtMillis`, `complete`, `issues` and `roots`. Each root has `rootUuid`, unsigned `localId` and avatar `parentId`, decoded `attachmentPoint` and `pointName`, `name`, `attachmentItemId`, `geometryFresh`, `propertiesFresh` and `issues`. Inventory identity is the `AttachItemID` observed on that root, not an inventory lookup or a substitute root UUID. Unavailable fields are `null`; partial readback and unresolved parentage are flagged. An empty observation is **not** proof nothing is worn. A missing avatar or changed circuit returns an explicit error. Even a complete observation describes only the roots received in this circuit, not contents of the entire outfit or whether an observer rendered a mesh.

To compare those roots with inventory, run `outfitInspect` (no arguments, local console) after inventory download. It reads the bot's type-46 **Current Outfit** folder, not every folder named "Current Outfit". `objectLinks` lists each direct object link's `link` UUID, `target` inventory item UUID, `linkName`, `targetName`, `resolution`, and `matchingRoots` (in-world UUIDs). A direct object has a null `link`. Wearables, gestures and folder links are not listed; a link whose target cannot be identified stays visible with `wear: "unknown"`. Only exact owned target metadata is used. The command starts no additional target fetches after a 30-second budget; a request already in flight has its normal CAPS timeout.

`wear: "matched"` means one observed root reported the target's `AttachItemID`. `no-observed-match` means the target is in the outfit but no observed root reported that ID; it does **not** prove the item is unworn. Multiple matching roots produce `ambiguous-multiple-roots`; `duplicateCofLinks` flags links that share a target. Check `cofObservedAtMillis`, `folderVersion` (null if not supplied), `rootsObservedAtMillis`, `unmappedRoots`, `staleGeometryRoots` and `rootIssues`: these are successive observations, not an atomic snapshot. A missing, ambiguous or stale folder or a connection change yields an error, not an empty outfit. No matches use names, and neither a link nor a root proves the mesh rendered. This command never edits the COF, attempts restoration or exposes descriptions, ordinary asset IDs or script contents.

After normal login/auto-attachment, wait for a stable expanded HUD and use:

```text
hudDiscover
primRead target <HUD-root-UUID-returned-by-hudDiscover>
hudCapture target <HUD-root-UUID> file "C:\hud\expanded.json" state expanded
```

**The export is the output of bot interrogation, not a prerequisite the user must produce.** `hudDiscover` examines the bot avatar's actual parent/attachment relationships and HUD attachment points 31..38. It does not inspect another avatar's private HUD or assume that an attachment UUID survives login. Select by the current UUID when several HUDs are worn. Other selectors are `local:12345` and `name:Exact prim name`; ambiguous names are rejected. If exactly one worn HUD exists, `hudCapture` can omit `target`.

Packet-waiting console/IM commands return a queued command ID and deliver the result separately under that ID. Authorization is checked before dispatch; local-file provenance stays attached to the event and is checked before file access. One worker runs at a time with at most eight pending commands. This keeps waits off the brain, circuit and event-queue threads. Cached `primFind` and offline `hudDiff`/`hudCheck` remain immediate.

`primRead` requests full geometry and selects the prim to obtain a fresh `ObjectProperties` reply, then restores its temporary selection (module-managed manual selections remain selected). Both receive revisions must advance; a cached/family properties reply alone is insufficient. Errors identify the UUID/local ID and stale geometry or properties. Output separates simulator-reported `owner`/`creator`/`propertiesSource`/`propertiesAt` from `updateOwner` and `wearer`; a different owner is not a decoding error or permission grant.

Fresh reads, including whole-HUD reads, allow **two selective retry rounds**. Only stale geometry is re-requested with `RequestMultipleObjects`; only stale full properties trigger another selection request. Temporary selections are deselected/reselected for those retries. Manual selections are never deselected, including selections made during the read: only `ObjectSelect` is resent for them. The [official viewer sends `ObjectSelect` for existing selected nodes](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/llselectmgr.cpp#L5276-L5290), but public simulator documentation does not guarantee a fresh reply to every repeated select. Missing replies therefore still fail closed rather than dropping a manual selection. Original receive-revision baselines and identity/session/region checks remain unchanged.

`refreshTimeoutMillis` is divided across the three rounds, not multiplied per retry. Each refresh also has a fixed overall request/wait allowance of `refreshTimeoutMillis + spacingMillis * (9 * targetCount + 1)` milliseconds, including rate-limited request and selection-cleanup allowances; scheduling/transport calls can add overhead. Persistent failure retains UUID/local-ID/stale-field diagnostics and appends the retry count. No mutation or script-resume request is added by read retries.

The Auditor now requests distinct nonzero xfer IDs only for matching pending task-inventory replies during an active audit, bound to the requesting region/session. It processes and ACKs only those transfers; Prims' own inventory xfers and other foreign transfers are ignored without entering the Auditor's parser. Its own inventory parsing/report behavior is otherwise unchanged.

For a locked, foreign-owned HUD, `primRead` is the safe interrogation path. `hudCapture` first refreshes the root, then reports the working-copy requirement without requesting task inventory/scripts or a helper response. It does not fabricate a complete snapshot. Obtain a separate **bot-owned editable copy** before further inspection or construction, and leave the live attachment unchanged. A complete export of that copy describes the measured copy, not the original locked attachment.

Viewer packets do not provide an authoritative link-number map. A complete capture therefore needs the approved helper **explicitly installed in the working copy's root**:

```text
primHelperInstall target <working-copy-root-UUID>
primHelperInstall target <working-copy-root-UUID> execute true confirmInstall true
hudCapture target <working-copy-root-UUID> file "C:\hud\expanded.json" state expanded
```

The first command only previews. Installation uses the viewer's legacy Contents/New Script flow: `RezScript` creates a stopped default LSL task item with null item/asset/transaction IDs, then fresh task inventory supplies its assigned item UUID. `UpdateScriptTask` compiles the bundled helper as Mono and enables it. Running-state readback, a nonce-bound startup/listener acknowledgement, and a separate authenticated metadata probe must all succeed before installation is reported verified. No agent inventory source item or `NewFileAgentInventory` upload is needed. Only a single newly created, bot-owned, modifiable helper is uploaded; installation never overwrites existing same-named helpers. Partial failures report the root and created task item (if known) and do not automatically remove/retry anything. Inspect `primTaskList` and use the selected existing-helper recovery below instead of blindly reinstalling. Paid uploads are rejected. The module does not install it during discovery, read or capture.

A clean world-object control uses existing `primRez`: supply a local add-specification file with `action:"add"`, `link:1`, a unique name, explicit region-space center position, identity rotation and a small scale. Omitting shape selects a nonphysical box. ObjectAdd uses bypassed direct placement with `RayEndIsIntersection=0`, not a surface-hit position that adds half the object's height. Preview `primRez file <path>`, then explicitly execute once with `execute true`; keep its returned new UUID, and stop on timeout or ambiguous creation rather than retrying. Before any helper install, `primRead target <new-UUID>` must establish parentId 0, bot creator/owner and Modify permission, and `primTaskList target <new-UUID>` must return exactly `[]`. Use the same `primHelperInstall` preview/confirmed execution on that root only; it already performs one startup check and one normal probe. Verify the new helper's item/parent/creator/owner/permissions afterward with `primTaskList`. A standalone control's metadata has attachmentPoint 0 and count 1; its `wearer` field identifies the authorized bot, not an actual wearer. Do not attach/link the control, touch either HUD, or automatically delete/recover/reinstall it. Rez needs simulator/parcel permission. A positive control establishes that the clean world-object path works, but does not isolate ownership from attachment, other scripts or other HUD-specific differences.

After installing the helper on a **separate, single-prim test root containing
only that helper**, create one fixed-source blank control script:

```text
primBlankControlCreate root <exact-test-root-UUID>
primBlankControlCreate root <exact-test-root-UUID> execute true confirmCreate true
```

Preview performs no network or writes. Execute requires a fresh bot-owned Modify
standalone root, helper-verified one-prim membership, exactly one running root
helper and no other task items. It creates a unique `JSLBlank_...` task script
with `RezScript.Enabled=false`, verifies the new bot-owned private Modify item
and stopped state, then compiles only fixed `default { state_entry() { } }`
with `is_script_running=false` and explicit zero Experience. It rechecks helper,
inventory and stopped state. Only within this same fresh creation, an absent
metadata response or an empty metadata map permits the first compile with zero
explicitly requested; neither is evidence of an unbound association. Observed
nonzero, malformed, error, nonempty missing-field or failed metadata requests
stop the operation. This exception does not apply to a previously created item
or a later stopped upload. No source file, HUD source, existing script, permission
change, reset or start is involved.

Success returns exact root/item/name, the compile request's `experienceRequested`,
the before/initial-readback/final-readback metadata categories, final
`experienceObservation` and `experienceVerified`, compiled asset and
`assetReadbackVerified`. The final observation is `unknown` and verification is
false if final metadata is missing, even though zero was requested; `observed-unbound`
requires an explicit zero readback. A hidden asset means only the compile
acknowledgement binds it; source is not independently downloaded. Failure returns
a `Recovery` record with the unique name, phase, exact or candidate item when
observed (`itemVerified:false` means candidate only), stopped/running/unknown,
safe Experience metadata categories, acknowledged asset and inner upload phase when available.
The requested Experience in a failure record is intent, not proof that the
compile request was sent or accepted.
Creation or compilation may already have occurred: inspect before any decision;
never automatically retry, delete, start or reset. This command does not change
the fingerprint or stopped-upload checks used by a later separate test.

`GetScriptRunning` is a UDP request, but Second Life delivers `ScriptRunningReply` as an EventQueue LLSD `Script` array; older grids may send UDP replies. Both are correlated by object/item UUID and region. A timeout means the state is **unknown**, not stopped. A `compiled=true` CAPS result does not prove execution or listener response. Bundled helper BOT/OWNER bindings are canonical lowercase UUIDs, also normalized at script startup, without relaxing root/account authentication.

To diagnose or recover an already-created helper, first select the current working-copy root and the exact task item from `primTaskList`. Reads require no write confirmation:

```text
primScriptRunning target <working-copy-root-UUID> item <existing-helper-task-UUID>
primHelperProbe target <working-copy-root-UUID>
primHelperRecover target <working-copy-root-UUID> item <existing-helper-task-UUID>
primHelperRecover target <working-copy-root-UUID> item <existing-helper-task-UUID> execute true confirmRecover true
hudCapture target <working-copy-root-UUID> file "C:\hud\expanded-recovered.json" state expanded
```

The recovery preview only reads metadata. Its confirmed execution recompiles/enables **only the selected single bot-owned, modifiable JSLPrimCapture script** from the bundled source; it creates/removes no items and does not touch unrelated or restricted scripts. It verifies compilation, running state, startup/listener acknowledgement, then the authenticated probe. `primHelperProbe` is a one-shot metadata handshake, not a full capture or a source upload; older helper versions may not support it. Probe/capture timeouts do not prove absence or stopped state. A complete structured snapshot is produced only by successful `hudCapture`, never by the probe or compile result. Recovery is a write and requires its own explicit confirmation.

Each confirmed helper compilation embeds a fresh private nonce. JSLBot registers its root/source/region-bound acknowledgement receiver **before** upload, so an early startup reply is not lost while CAPS or running-state readback is pending. After ownership checks and `llListen` registration, the helper emits a `ready` frame for that compilation nonce. Old nonces and ordinary probe metadata cannot satisfy this startup check. All helper replies now use `llOwnerSay`, guarded to the same bot/object owner, instead of channel-zero `llRegionSayTo`; request authentication and explicit text-write gates remain unchanged. A successful startup acknowledgement proves that initialization reached listener registration and its private reply arrived, not that the listener heard a request: the separate new-token probe verifies that next. Neither proves a full capture. A missing startup acknowledgement reports its own bounded counters and leaves the existing task item in place; do not blindly recompile it again. This changes no unrelated scripts, root placement, account configuration or permissions.

The diagnostic helper version observes listener entry for 120 seconds after initialization. During that window only, its speaker prefilter is open on the same non-public channel so rejected sources can be counted; **the original source, owner, protocol, root, token and action authorization checks still run before prim capture or text writes**. The BOT speaker prefilter is restored automatically when the window ends. Unrelated messages, sender identities and payloads are never retained or echoed: private compilation-nonce-bound heartbeats report only bounded cumulative counters every five seconds. Counters saturate at 255; all diagnostic output is capped at 64 frames per initialization. Diagnostics only reach the bot/object owner. Source/root/region, nonce, owner-say type, sequence and JSON shape are verified by JSLBot; stale, missing, expired or malformed summaries are not treated as zero entry.

For a valid token from the authorized bot, private request-token-bound stages also report `entered`, `accepted` or the rejecting owner/protocol/root/action check. Token failures and foreign-source rejections are visible only in the aggregate heartbeat, without copying untrusted tokens. Timeout/rejection output distinguishes `requestListen{...}` from `compilationListener{...}`; the latter's counters are cumulative, not claimed to describe only this request. A fresh active heartbeat with zero entries means no callbacks were observed by that summary, not proof about simulator delivery. Entries plus rejection counters identify reached checks; an `accepted` stage means listener-level authorization passed, not per-action text/link validation or completed metadata. Ownership drift suppresses replies rather than leaking diagnostics to a foreign owner. **Neither a heartbeat nor an accepted stage can satisfy startup, metadata or full-capture verification.**

JSLBot registers the bounded compilation trace before the confirmed upload and carries it into the recovery's subsequent probe. Login/session/region changes invalidate it. To perform exactly one approved update and one probe, preview the exact existing helper, then run `primHelperRecover ... execute true confirmRecover true` once: recovery already performs its own single normal probe after compilation/running/startup checks. Return that result without another upload or standalone probe. Full capture is a separate later action. After the trace window expires, ordinary authenticated helper behavior continues without diagnostic heartbeats.

When recovery passes compilation, running-state and startup acknowledgement but fails its subsequent probe, the error explicitly lists those passed phases and `failed phase: probe`. Do not treat that as an initialization/private-reply failure or repeat recovery. **Negative-channel helper requests use ScriptDialogReply, not ChatFromViewer.** Linden's [protocol documentation](https://wiki.secondlife.com/wiki/ChatFromViewer) states that ChatFromViewer attempts on negative channels fail; an acknowledged packet does not imply chat dispatch. The [official viewer's negative-channel branch](https://github.com/secondlife/viewer/blob/develop/indra/newview/llfloaterimnearbychat.cpp) sends ScriptDialogReply with ObjectID equal to the agent UUID, ButtonIndex 0 and the message in ButtonLabel, even without a pending dialog. JSLBot follows that same route on -782190 for probe, capture and explicitly authorized text requests. Root/token/owner/source/region checks and the helper source remain unchanged; the intended root stays in the authenticated message, not the transport ObjectID.

`primHelperProbe target <working-copy-root-UUID>` still sends one read-only request, without upload, movement, public chat or retry. `speech normal` remains the compatible default; `speech shout`/`whisper` are rejected before sending because ScriptDialogReply has no volume field. Earlier normal/shout ChatFromViewer diagnostics could serialize valid bytes but used an unsupported negative-channel dispatch path. ButtonLabel has a **254 UTF-8-byte payload limit**, including the protocol framing. Oversized text requests fail during layout preflight and before any text write; they are never truncated or sent through a public-channel fallback.

If compilation and running-state readback succeed but metadata never arrives, do **not** repeat recovery or installation blindly. One read-only `primHelperProbe` now includes bounded `transport{...}` counters on timeout: `rootChatUDP`/`rootChatLLSD` count chat envelopes from the exact root in the request region; `rootOwnerSay` counts private owner-say envelopes (chat type 8); `rootProtocol` counts its `JSLPRIM` frames; `matchingToken` counts frames for this request; `wrongSource`/`wrongRegion` count rejected matching candidates. `rootDebug` counts debug-channel messages from the root, not necessarily from the helper (other scripts share that root). No unrelated chat, message bodies, or tokens are retained in diagnostics, and counters last only for that request window. Both UDP and template-shaped EventQueue `ChatFromSimulator` envelopes use the same source/token/region checks.

Probe failures also include a passive `packetTx{...}` receipt from the actual circuit send: wire message ID (ScriptDialogReply Low 191 is `0xffff00bf`), sequence, flags, extra-header length, byte counts, queued versus wire ACK count, destination peer, successful/failed socket sends, and whether that exact reliable sequence was acknowledged. Repeated attempts are the existing circuit retransmissions, not new probes or a diagnostic retry. A successful socket send only proves local submission; a matching circuit ACK does **not** prove chat-handler dispatch, script delivery or listener entry. Missing receipts and uninspectable encoded/extra-header message IDs are explicitly unknown. The receipt retains no packet bytes, message text, tokens, agent UUIDs or session IDs and does not enable broad packet logging. It changes only Java observation, so the existing helper needs no recovery/upload. After deploying, rediscover the exact editable copy and run at most one read-only `primHelperProbe target <current-copy-root>` for the requested measurement; do not infer zero callbacks from a diagnostic window that has expired.

Zero counters cannot distinguish an unheard avatar request, an inactive script/listener despite its running flag, or a reply that the simulator never delivered. They are not proof of a specific LSL failure. Positive `wrongSource`/`wrongRegion` counters identify a rejected envelope; root protocol frames with zero matching tokens identify stale/other requests. Share only the probe's bounded error output for diagnosis; do not enable full chat/network logging, download restricted scripts, or reupload the helper merely to gather evidence.

Helper requests use paced reliable UDP. Packet construction tests include actual loopback datagrams with appended ACKs, zero coding and retransmission: ACK bytes are appended once, and a resend without ACKs clears the ACK-present flag. The expected normal/shout message body is independently built from the published ChatFromViewer template, including UUID order, null-terminated UTF-8 length, type and signed little-endian channel, rather than mirroring the generated writer. A valid message-body-only test is not sufficient to verify that wire framing.

Script CAPS errors include bounded simulator state/error/message/compile-error fields, with capability/uploader URLs redacted. The unchanged `Auditor` handler can independently print XML parsing errors for legacy text task-inventory Xfers; Prims uses its separate correlated transfer and legacy-text parser, not Auditor's XML result.

For an upload-free capture, install `resources\JSLPrimCapture.lsl` on the bot-owned editable working copy using your existing viewer/task inventory setup. Its default authorized bot is the object's owner; installation through JSLBot binds both identities automatically. Do not install it or inspect scripts on the locked live HUD. The capture path only reads; its separate floating-text path requires an explicit authenticated write request.

Capture always refreshes the root first, waits separately for helper metadata, then reconciles helper UUIDs/link numbers with fresh full geometry/properties and circuit-local IDs. It requires all links and faces, matching root identity and actual prim count, with bounded source-checked chunk assembly. Incomplete updates, unavailable permissions, missing helpers, changed linksets or connection drift are errors. `primFind` reports explicit unknowns; it is not a complete HUD capture.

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
var helper = prims.probeHelper("<current-working-copy-root-UUID>"); // read-only metadata, not a snapshot
var measured = prims.captureHUD(null, "expanded"); // one worn, bot-owned helper-equipped working copy
Files.writeString(Path.of("C:\\hud\\expanded.json"), Layout.JSON.toJson(measured),
                  StandardOpenOption.CREATE_NEW);
var layout = Layout.parse(Files.readString(Path.of("C:\\hud\\layout.json")), Layout.Document.class);
var preview = prims.apply(measured, layout, Prims.Options.preview());
// Explicit operator intent is required for execute/topology/delete/script-pausing options.
```

Import `net.coagulate.JSLBot.Prims.Layout`, `net.coagulate.JSLBot.Handlers.Prims` and the Java NIO classes. Typed methods also include `resolve`, `selectPrim`, `setPrim`, `rezPrim`, `linkExisting`, `delinkExisting`, `derezPrim`, `taskList`, `taskAdd`, `taskRemove`, `scriptRunning`, `setScriptRunning`, `resetScript`, `uploadScript` and `installHelper`. Exceptions propagate to Java callers; command failures are reported by the existing command framework.

Run blocking typed API calls on a separate application thread, never the bot or packet-processing threads; those callers are rejected explicitly. The command interface handles worker dispatch automatically.

## Layouts, direct edits and safeguards

Layout JSON is `{ "version": 1, "root": "<captured root UUID>", "edits": [...] }`. Each edit explicitly says `action` (`update`, `add`, `remove`) and `link`. Updates/removals must include the captured `uuid`. Unmentioned fields/prims remain untouched; omission is never deletion. Unknown/duplicate JSON fields, invalid numbers, duplicate links/faces, incomplete shapes or identity mismatches are rejected.

An update may supply `name`, `description`, `position` (`x,y,z`), `rotation` (normalized `x,y,z,w`), `scale`, partial `shape`, `faces`, or `text` (`value,colour,alpha`). Each face patch supplies `face` and optional `texture`, `colour`, `alpha`, `glow`, `fullbright`, `repeatU`, `repeatV`, `offsetU`, `offsetV`, `rotation` (UV angle in radians). Face numbers start at zero. RGB/alpha/glow are 0..1, UV offsets -1..1, and scale is positive and at most 64 metres. Shape keys are the generated `ObjectShape_bObjectData` `v*` wire names; signed-byte values use their unsigned two's-complement representation.

```text
hudDiff baseline "C:\hud\expanded.json" layout "C:\hud\layout.json"
hudApply baseline "C:\hud\expanded.json" layout "C:\hud\layout.json"
hudApply baseline "C:\hud\expanded.json" layout "C:\hud\layout.json" execute true pauseScripts true
```

Direct geometry/name/description patches can use `primSet target <UUID> file "C:\hud\patch.json" execute true`. Face/text patches need the measured `baseline` parameter, or `hudApply`. Separate shape changes from face edits and recapture first, because shape changes can change the face count. `primSet` also accepts compact inline `patch` JSON for authorized non-file callers.

`hudBatchApply baseline "C:\hud\expanded.json" batch "C:\hud\batch.json"` previews a
batch; add `execute true confirmRuntime true` to execute. The batch is
`{"version":1,"root":"<captured root UUID>","items":[{"expect":<optional update patch>,"update":<update patch>}]}`.
Each patch uses the same link/UUID and fields as a layout update. Expectations compare
against the supplied baseline, not preceding batch items. Compatible patches on the
same link are combined; conflicting field values are rejected. This lets several
iterations share one full preflight and one full readback rather than applying each
separately. Requested fields are verified using `hudApply`; unrequested measured
properties are also checked for drift. Scripts may redraw or override edits, including
after readback or resumption: confirmation acknowledges this, not runtime correctness.

The JSON receipt reports the baseline, changes, verified targets, readback and
validation mode. Preview and no-change results are not fresh validation. Failures
include a JSON receipt in the exception; inspect before retrying because partial writes
may exist. Structural changes must use `hudApply`. This full-walk path does not use a
build cache or fresh-rez rebinding: current snapshots do not establish inventory asset lineage
or prove a new link-number mapping. A different root/UUID or stale baseline requires a
new full capture. Inventory copy and checked-offer confirmations remain separate.

For repeated updates on the **same connected instance**, `hudWarmRegister target
<root-UUID> journal "C:\hud\build.jsonl"` performs a full capture and creates a new
local append-only build record. The root helper must explicitly be updated to a
version supporting the `bindings` request; registration does not install or modify it.
`hudWarmApply root <root-UUID> batch "C:\hud\batch.json"` previews; add `execute true
confirmRuntime true` to execute. The batch format is the same as `hudBatchApply`.
Execution reads a fresh compact UUID/link/face-count map, refreshes the root and only
the targets, checks requested old values and any explicit expectations, then verifies
the targets and a second map. It does not enumerate task inventories. Shape and
topology edits, and targets with extra parameters that cannot be fingerprinted,
require the full `hudApply` path. No scripts are paused; the required
confirmation acknowledges that scripts may override edits.

The journal distinguishes schema version from build revision. Its snapshot is a
composite after scoped edits, not a fresh whole-HUD capture; its source item is present
only when actually observed and does not establish source-asset lineage. Journals
are not loaded as live authority: reconnect, restart, region or root identity changes,
binding drift, failed validation, and uncertain writes require a new full registration.
Concurrent external edits are not atomic with the checks and must be avoided. Receipts
record attempted and verified links and per-packet properties. `attempted-unconfirmed`
may mean no packet was sent; `submitted-unverified` is not simulator acceptance.
For multi-packet edits the guards accept only the old or requested values for a
previously submitted field, and reject a return to the old value once the requested
value has been observed. On any failure inspect before retrying.

Direct `primSet` preview resolves the target and checks any patch UUID against it
without writing; it therefore requires a connected bot and an unambiguous target.
UUID comparisons accept either letter case. After a successful `hudApply`, its
`snapshot` field is the verified final capture; save that JSON object as the next
baseline instead of invoking another capture solely to save it. For typed Java
callers, serialize `apply(...).snapshot()` with `Layout.JSON` to a new file.
The capture reflects verification before any paused scripts are resumed; runtime
changes afterward may require a new capture.

Structural apply additionally requires `confirmTopology true`; removals require `confirmDelete true`. It rejects structure changes on worn attachments: construct an explicitly rezzed editable copy. New layout prim positions/rotations are root-relative; `primRez` specifications are world-space. Stable mode uses consecutive requested link postconditions, not assumed packet-assigned numbers; reindex mode uses consecutive logical plan IDs.

**Protected append is blocked by default before any script pause, rez or topology send.** `hudApply` preview retains the declarative diff but exposes nonempty `executionBlockers` for additions to a multi-prim baseline or multiple sequential additions. `execute`, `confirmTopology` and `pauseScripts` cannot override this block. The separate, explicit reindex mode below permits changed indices, not protected append. `hudDiff` is only a declarative comparison, not proof that its topology is executable. Position-only updates are unaffected.

The [ObjectLink message](https://wiki.secondlife.com/wiki/ObjectLink) has agent/session and object local IDs, but no requested index. The pinned [official viewer sends only selected roots](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/llselectmgr.cpp#L5185-L5198); its [packet-splitting code repeats the first root](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/llselectmgr.cpp#L5834-L5877), not an ordered list of existing children. [llCreateLink explicitly inserts at link 2](https://wiki.secondlife.com/wiki/LlCreateLink#Specification). That LSL specification alone does not prove identical simulator handling of viewer ObjectLink, but no supported protected-index append is established. A post-send mismatch check would discover damage too late.

In stable mode the root UUID and existing source-addressed links are protected. Layout removal cannot touch links 1..78 (or all existing links in a smaller baseline); only trailing unprotected children may be removed. Every topology change re-reads the map before proceeding. `primLink baseline ... child <UUID> execute true confirmTopology true pauseScripts true` is supported only for one standalone child and a standalone single-prim root (resulting links 1/2), with fresh identity/permission checks and unchanged post-send verification. Multi-prim `primLink` previews explicitly say `BLOCKED`. `primDelink baseline ... link <final-child-link> execute true confirmTopology true pauseScripts true` is restricted to the final child and intentionally leaves runtime scripts paused for explicit review/recovery.

Apply checks the baseline against fresh measured state before writing. In stable mode, explicit script pausing records originally running task scripts, excludes the capture helper, and restores changed running states only after postconditions pass. Reindex mode never resumes runtime scripts. A mismatch/timeout/compile failure stops the operation; it is not atomic and there is no promised rollback. Partial errors report created UUIDs, observed link maps and scripts still needing recovery. Do not blindly retry rez, no-copy transfer, derez, or topology after a timeout.

### Explicit reindex-aware additions

Use `allowReindex true` only after approving a constants/runtime migration on a separate, bot-owned Modify copy. This path accepts **additions only**, consecutive logical plan IDs after the captured count, static boxes, at most 256 total prims, and no floating-text writes. It rejects worn roots, updates (even no-op updates), removals and mismatching baselines. Existing geometry must already be correct in the fresh capture; do not replay position/timer edits.

```text
hudApply baseline "C:\hud\post-timers.json" layout "C:\hud\equipment-additions.json" allowReindex true
hudApply baseline "C:\hud\post-timers.json" layout "C:\hud\equipment-additions.json" allowReindex true execute true confirmTopology true pauseScripts true migrationFile "C:\hud\equipment-migration-unique.jsonl"
```

Preview performs no grid access. Execute requires all four flags and a **new, nonexistent** journal file in an existing writable directory. Java callers use `new Prims.Options(execute, confirmTopology, confirmDelete, pauseScripts, allowReindex, migrationFile)`; the existing four-argument constructor retains stable behavior.

Execution authenticates a fresh snapshot and compares membership, root, region and old state by case-insensitive UUID, not stale indices. Names/descriptions are opaque state (including HP's saved-state description). Local geometry, shape, decoded face parameters, floating text and media must remain unchanged within measured numeric tolerances. It checks fresh ownership/Modify and ancestry before mutations. Each new owned UUID is journalled before labelling, linked root-first, captured, and configured using its **observed** identity/link. The post-link capture checks all previous identities/state; configuration is followed by a targeted, identity/parent-bound fresh geometry, full-label and requested-face readback of that new prim, with two bounded read-only retries. No helper protocol change or geometry tolerance relaxation is involved. A mandatory final authenticated whole-HUD capture checks both the original HUD and every configured addition before completion. Nothing unlinks, renumbers or rewrites old prims deliberately; simulator reordering is measured rather than predicted.

All existing prim inventories are inspected. The one running root `JSLPrimCapture` is excluded by root/item identity and must keep the same name/asset/running state. All other scripts, including child scripts with that name, are recorded; originally running scripts are stopped and verified before linking. Unexpected scripts/restarts stop the operation; observed running runtime scripts are stopped, but failures can leave incomplete stop work. The helper is never stopped, reset, replaced or resumed. **Runtime scripts remain stopped on success and failure.** Do not run concurrent edits, script resets or inventory replacements.

Inventory downloads occur during initial script discovery, the verified post-stop baseline, and final completion audit. Between those boundaries, a single batch fresh read precedes each link gate: inventories are reused only within this operation when a freshly received full `ObjectProperties.InventorySerial` matches the bound `ReplyTaskInventory.Serial` of a successful prior download for the exact object/local ID/region/session. This follows the [viewer inventory invalidation rule](https://wiki.secondlife.com/wiki/ObjectProperties#Official_Client_Behavior), not a TTL or zero-asset comparison. Changed, missing, or inconsistent serials require a real task-inventory read; missing fresh replies cannot fall back to cached success. The serial is a simulator 16-bit inventory version, not independent source/asset identity proof. Public read commands retain their fresh-read defaults and no cache survives the operation.

The gate queries every known runtime script and the helper's **actual running state**, never a cached Boolean, immediately before linking; the new prim also receives its own inventory/script check. A second known-script state gate runs immediately after linking, before waiting for the post-link capture. Fresh batch revisions are reused inside these read phases rather than refreshing each prim again for each inventory/state query. Normal additions therefore avoid seven whole-HUD inventory downloads and seven state walks: unchanged existing inventories incur no per-addition header/Xfer requests, and state queries run twice per addition. Forced final inventory/state verification is still required, including unexpected/missing items. External edits are not atomic with these checks; concurrent work remains prohibited.

`ApplyResult.migration` and the append-only JSONL journal contain the original and last authenticated snapshots, each created UUID keyed by logical `planLink`, observed `beforeLink`/`observedLink` bindings, script item/asset identities and original running states. The final record has `complete: true`, phase `complete-runtime-scripts-remain-stopped` and snapshot state `reindexed-awaiting-script-migration`. Logical equipment IDs 79..82 are **not final link numbers**. Regenerate constants from the actual final bindings and audit every constants consumer, hardcoded/cached index and runtime layout/minimization/fading behavior; constants alone do not establish safe runtime behavior. Separately approved preprocessed replacements must be compiled against that measured mapping before explicitly resuming the appropriate scripts. No migration, upload or resume is automatic.

On failure, keep the journal, inspect known created UUIDs and obtain a fresh authenticated capture before deciding recovery. A pending rez/link record is not proof of success or failure; the last authenticated snapshot may predate a successful link whose acknowledgement was lost. Read the last **complete JSONL line** if a crash truncates the file. Persistence failure halts further mutations and reports recovery state in the exception. Do not rerun the same plan or delete/rez blindly. This path is non-atomic, with no rollback or retry.

`configured-target-verified-plan` records retain the last **whole authenticated** capture, which precedes that configuration. Targeted readbacks form an internal expected composite for the next link/final comparison, not a claimed authenticated whole-HUD snapshot. A failure after configuration consequently still requires recapture; only the final successful record contains the fully configured authenticated snapshot.

Rez verification requires both fresh receive revisions **and requested values**, not merely a fresh reply that may contain pre-label defaults. The same two bounded readback retries and shared `Prims.refreshTimeoutMillis` budget apply; only mismatched/stale geometry is re-requested, and only mismatched/stale full properties retrigger selection. Full `ObjectProperties` labels are authoritative even if a later family reply changes legacy cache fields. ObjectAdd, name and description writes are sent once, never replayed by verification. Errors identify the UUID/local ID, each mismatched field with expected/observed values, and retry count. Position/scale/quaternion tolerances are unchanged; the requested/default box shape and unparented, nonattachment state are also verified. Appearance is deliberately configured **after linking**, so a failure at the initial rez-parameters stage is not a texture/colour failure.

**RayEnd is not a guaranteed prim center.** The [viewer sends ray placement fields](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/lltoolplacer.cpp#L399-L419); [OpenSim's fallback adds `scale.Z / 2`](https://github.com/opensim/opensim/blob/129310bdbd8e7ce1389caf4d6ab0e757ba1659cd/OpenSim/Region/Framework/Scenes/Scene.cs#L2521-L2529), with [one caller using the default 0.5 m scale](https://github.com/opensim/opensim/blob/129310bdbd8e7ce1389caf4d6ab0e757ba1659cd/OpenSim/Region/Framework/Scenes/Scene.cs#L2545-L2553). These explain placement offsets but do not establish Linden's closed simulator formula for every rotation/surface. After a unique new selected/unparented/nonattachment candidate receives fresh bot-owned Modify readbacks, its UUID is journalled and, only if its center differs, **one position-only `MultipleObjectUpdate`** requests the exact planned world center before labelling/verification. It does not alter rotation/scale, move an existing HUD, or retry a mutation. Lost/ignored correction still fails strict verification with the created UUID recoverable. Candidate discovery allows `max(0.25 m, half the requested scale diagonal) + 0.1 m` distance for default/rotated placement offsets; this is a discovery bound, **not** relaxed final geometry tolerance or proof of creation.

**Existing unlinked leftovers are not adopted.** Reindex execute checks cached candidates before stopping scripts and again before each new rez: an unparented prim with a planned label/description or within 0.1 m per axis of the planned world-space position is refreshed and blocks creation. Protected baseline UUIDs and parented prims are excluded. No candidate is automatically edited, linked or deleted; a same-name unrelated object is a review blocker, not permission to remove it. Cache coverage is not a global absence guarantee: always review prior journals' `created` identities before another run, including leftovers whose labels were never set.

Empty names/descriptions are not globally identifying collision labels. They remain exact required values in rez readback; nonempty descriptions and the position guard still detect an old differently named background leftover. Dots and spaces in command names are preserved without normalization.

If a recorded created UUID is still present and has been freshly verified as the bot-owned, Modify, unparented/nonattachment **single-prim, script-free leftover**, explicitly preview and confirm its removal using the existing command. Never remove an original/protected HUD UUID, a worn item, an unrelated candidate, a now-linked object, or a prim with unknown identity/contents. If these conditions cannot be verified, stop for review instead of adopting/delinking it.

```text
primRead target <exact-created-UUID-from-prior-journal>
primTaskList target <exact-created-UUID-from-prior-journal>
primDelete target <exact-created-UUID-from-prior-journal> folder <owned-trash-folder-UUID>
primDelete target <exact-created-UUID-from-prior-journal> folder <owned-trash-folder-UUID> execute true confirmDelete true
```

`primDelete` verifies disappearance; a deletion timeout is not authorization to repeat deletion or rez. Keep earlier journals/recovery records containing original running states, obtain a fresh authenticated HUD baseline, then use a **new** migration journal for an independently authorized run. These steps never restart runtime scripts, change the helper, upload anything or relax topology/permission guards.

Take/trash/return a rezzed unparented root with `primDerez target ... destination take|trash|return folder <folder-UUID> execute true confirmDelete true`. `primDelete` is the trash variant. Take/trash require an explicit destination folder; return does not. `objectReturn` now delegates to the guarded module and also requires both confirmations. No destructive default remains on that legacy path.

Take validates a bot-owned Objects/custom folder and its baseline before sending.
Success requires both root disappearance and a uniquely attributable inventory
arrival, returning the new item UUID, transaction and binding evidence. If the
root disappears but arrival cannot be verified, inspect the folder and any
reported candidates; do not repeat Take automatically. Trash and return retain
their disappearance-only verification.

## Task inventory and scripts

For isolated script diagnostics, the local console can send normal nearby say
on an explicit positive channel:

```text
channelSay channel 7421 message "status"
```

`channelSay` rejects remote IM/chat invocation, zero/negative/out-of-range
channels, blank or NUL-containing messages, and payloads over 1023 UTF-8 bytes.
It sends normal `ChatFromViewer` say, not shout, without truncation or fallback.
Submission does not prove script receipt or execution. Existing public
`say`/`shout`/`whisper` and negative-channel helper `ScriptDialogReply` transport
are unchanged.

`primChatRead target <exact-owned-prim-UUID> prefix "[Proof]"` is local-console
only. It returns up to eight matching recent OwnerSay/debug messages from that
exact currently bot-owned prim in the current connection/region. The explicit
prefix must be nonblank and at most 64 characters. The in-memory buffer retains
at most 64 entries for 60 seconds, each capped at 512 characters with a
`truncated` flag; connection changes clear it. Messages received before ownership
was known may be absent. This is a bounded observational buffer, not complete
history or proof of delivery; it adds no chat logging, sends, or files.

### Build one editable upload asset per HUD script

For both new migration items and later in-place updates, upload **the original
editor wrapper and its expansion as one Firestorm-format `.lsl` asset**. The
wrapper is the exact input to the HUD build, not the contents of the included
implementation file and not a filename inferred from the task item. For example,
the editor input for `LSHUD_Inventory` is:

```lsl
#include "GPHUD/LSL/LSHUD_Inventory.lsl"
```

1. Keep that wrapper unchanged. Preprocess it with the existing HUD build using
   the disk include root `Z:\src\SL-Lifestream\`, Firestorm's default optimizer,
   lazy lists and switch support. Repeat with the actual wrapper for each root
   or child script; for example the root `HUD` uses `LSHUD.lsl`, not `HUD.lsl`.
2. As the final local build step, pass **that same wrapper** and **its successful
   expansion from the same build** to the packager below. It does not resolve
   includes or verify your build settings. If the expansion is already native
   Firestorm output it checks the embedded wrapper and retains the file contents
   byte-for-byte; an already reviewed native asset can also be uploaded directly.
3. Use the resulting `.upload.lsl` as `file` in `primScriptUpload` /
   `primTaskReplace`, `primScriptUploadStopped`, `primExperienceTestCreate`,
   `hudRemainingScriptMigrate`, or each thorough/fast migration manifest entry.
   Where a SHA256 is required, **hash the finished upload file**, not either
   input. Rebuild and preview again if either changes.

Example offline final step (PowerShell, from a JSLBot checkout, JDK 17+).
Use UTF-8 files without BOM; choose a **new output path** in a private directory.
The packager does not log the asset, log in, send a request or overwrite a file:

```powershell
java .\src\net\coagulate\JSLBot\Prims\FirestormScript.java "C:\hud\Inventory.wrapper.lsl" "C:\hud\Inventory.expanded.lsl" "C:\hud\LSHUD_Inventory.upload.lsl"
if ($LASTEXITCODE -eq 0) { (Get-FileHash -Algorithm SHA256 "C:\hud\LSHUD_Inventory.upload.lsl").Hash.ToLowerInvariant() }
```

The [Firestorm encoder/decoder](https://github.com/FirestormViewer/phoenix-firestorm/blob/1c667e815b61786f8ae4c09018e4ba3163fe291b/indra/newview/fslslpreproc.cpp#L125-L205)
stores the escaped editor input in a leading LSL block comment, then
[appends the executable expansion](https://github.com/FirestormViewer/phoenix-firestorm/blob/1c667e815b61786f8ae4c09018e4ba3163fe291b/indra/newview/fslslpreproc.cpp#L1556-L1579).
With the **LSL preprocessor enabled**, [reopening in Firestorm](https://github.com/FirestormViewer/phoenix-firestorm/blob/1c667e815b61786f8ae4c09018e4ba3163fe291b/indra/newview/llpreviewscript.cpp#L1103-L1136)
shows the wrapper in **Script** and the asset in **Preprocessed**. The simulator
receives one source upload: the wrapper is a comment, so only the expansion is
compiled ([task upload](https://github.com/FirestormViewer/phoenix-firestorm/blob/1c667e815b61786f8ae4c09018e4ba3163fe291b/indra/newview/llpreviewscript.cpp#L3526-L3546)). Do not send a second save or upload the raw include. Other viewers
or Firestorm with preprocessing disabled can show the full asset. The header
does **not** hide expanded configuration from anyone with source access; keep
both build inputs and the finished upload out of logs, source control and shared files.
For configuration-bearing HUDs prefer the migration commands or `primScriptUploadStopped`
for updates; the generic `primScriptUpload` / `primTaskReplace` can report compiler diagnostics.
Ordinary already-expanded or handwritten LSL can still be uploaded unchanged.

```text
inventoryFolders
primTaskList target <prim-UUID>
primTaskAdd target <prim-UUID> item <agent-inventory-item-UUID> execute true
primScriptRunning target <prim-UUID> item <task-script-UUID>
primScriptRunning target <prim-UUID> item <task-script-UUID> running false execute true
primScriptUpload target <prim-UUID> item <task-script-UUID> file "C:\hud\LSHUD_Inventory.upload.lsl" execute true confirmReplace true
primScriptReset target <prim-UUID> item <task-script-UUID> execute true confirmReset true
primTaskRemove target <prim-UUID> item <task-item-UUID> execute true confirmRemove true
primHelperRemove target <root-UUID> execute true confirmRemove true
```

`inventoryFolders` is read-only and performs no grid requests: it returns JSON with a download `complete` flag and cached agent-owned `folders`, each containing `uuid`, `name`, `type_default`, and `parent`. Items and foreign categories are excluded; `type_default: -1` denotes a custom folder. Use an appropriate owned folder's `uuid` for `hudScriptMigrate backupParent`. This cached listing is not a fresh ownership/readiness guarantee; migration keeps its existing initialization and fresh folder checks.

Stopped-script migration uses phase-batched freshness and inventory-version reuse for unchanged child prims. Its deliberately changing root inventory is **always downloaded**, preserving fresh original Copy checks, pre-source private permissions, compilation/item binding, and stopped exact-name install checks. A validated warm fingerprint now avoids repeated deep scopes and captures as described below; unknown/cold fingerprints retain the thorough path. It never starts a script.

Deep scopes and warm operation boundaries overlap up to eight independent running-state requests while keeping normal packet pacing, exact connection/object/item binding, individual timeouts and conflict checks. Intermediate warm scopes query the helper and new/changed root scripts; each exact upload/install retains its own stopped-state checks. The success result and journal records include privacy-safe `performance` stage milliseconds, escalation reasons and aggregate request/capture counts; elapsed totals and scope/capture timings overlap and should not be added together. Counts are attempted requests, not simulator acknowledgements. Replies have no protocol request nonce: a delayed reply from an earlier query arriving after a new request cannot be distinguished conclusively. Concurrent edits remain prohibited, and a timeout or conflicting reply is not proof of a stopped script.

#### Warm script-migration fingerprints

`hudScriptMigrate` and root-target `primScriptUploadStopped` retain a bounded,
same-login/same-region, same-live-root fingerprint after a successful operation.
The first operation establishes the stopped script scope with the existing deep
read; thorough migration also verifies its supplied measured layout. No file,
CRC, restart or newly rezzed UUID alone authorizes warm reuse. Child-target
in-place uploads retain their existing full-scope path and invalidate the root's
warm migration cache. `hudScriptMigrateFast` already has targeted root reads and
keeps its existing explicit prior-backup/root-only contract; it does not acquire
a whole-linkset certificate from this optimization.
Full and compressed updates fingerprint the complete raw ExtraParams block,
including its count, type/length headers and every payload byte. Nonempty and
unknown parameter types remain eligible when the bytes match; they are not
silently treated as absent or semantically decoded. Missing/malformed observations,
an unknown/zero CRC or a missing serial prevent reuse.

For a **new cold root-target in-place upload only**, a mismatch before any upload
may trigger one additional full stopped-scope read, forcing fresh inventories
even when their serials match. Re-registration requires the same connection,
exact prim identities, ownership/permissions, link bindings, script items/assets,
non-script inventories and decoded properties as that operation's first read.
Only resolved observations or changed CRC/serial tokens with otherwise identical
evidence can be re-stamped; persistent geometry, texture, meaningful text, inventory
or nonempty ExtraParams changes still refuse. Empty ExtraParams encodings may
reconcile after this deep verification. Repeated drift, older warm caches and
post-upload uncertainty never receive this exception. No measured geometry
baseline is needed for this bounded cold in-place check. `coldFingerprintRevalidations`
counts accepted revalidations; escalation reasons and `deepScopeReads` show their
cost, and `fullCaptures` remains absent/zero.

Fingerprints ignore only the viewer's create-selected flag (`1 << 1`) and colour/
alpha styling on **empty** hover text. Full versus compressed updates can represent
the latter differently without changing rendered content. Other flags and all
nonempty text remain protected; snapshots and geometry-edit guards are unchanged.
These representation differences and the previous no-baseline refusal reproduce
offline, but do not establish which observation caused a particular live failure.

Full and compressed updates decode rotation from three F32 components and
reconstruct positive W; terse updates decode four U16 components in [-1,1] and
normalize. Fingerprints retain the observation's encoding and compare normalized
quaternions with at most the U16 quantization bound when either observation is
terse: each component's bin is `2/65535`, so four component errors have norm at
most `4/65535`; the normalized quaternion chord bound is
`2*sin(asin(4/65535)/2)` per terse observation. Full-to-full comparisons remain
exact, quaternion signs are not equated, and position, scale and other fields
are not relaxed. Numeric before/observed values for changed transform, flags,
attachment state, parent, pcode or shape are included in drift escalations; text
and other nonnumeric property values are not.

On a matching warm operation:

1. Preflight refreshes all prims' decoded fields and full properties/serials in
   batches of at most 32 local IDs per request/select/deselect, verifies compact
   helper link-order/face-count bindings, reads root inventory, and freshly queries
   every script's running state. It does **not** download all child inventories or
   enumerate every face through the helper.
2. Between mutations, compare observed per-prim fingerprints and identity bindings,
   refresh only the root, download root inventory, and check helper/new or changed
   scripts plus each touched item's explicit running/asset/permission readbacks.
   Geometry checks reuse only the exact previously validated measured baseline.
   Known fingerprint drift also blocks a pending task mutation after pacing.
3. Before completion, repeat the compact batched property/serial/binding and all-script
   state boundary checks. Verify expected script changes, then write a local tag:
   no mandatory closing full scope or full HUD capture.

A file-backed `hudCapture` also registers its exact emitted UTF-8 SHA-256,
measured snapshot and complete per-prim fingerprint in this process. Its response
includes `sha256` and `migrationBaselineCache`; only
`registered-same-process-not-cold-trusted` is eligible. A following thorough
migration with that `baselineSha256` reuses the measured capture after its
normal fresh property/serial/binding and stopped-scope checks, rather than
capturing the same HUD again. Snapshot/helper values must agree with the
complete-update observations, including legacy face values and floating-text
alpha (which is inverted on the wire). The command reports an explicit
`unavailable:<reason>` when registration is unsafe; writing the snapshot alone
is not a cache certificate.

This registration does not certify scripts stopped or skip their inventory,
backup, Experience or permission guards. If no stopped-scope cache exists,
the next migration still performs one deep scope, but no additional full
capture when the registered fingerprint matches. A matching existing stopped
cache avoids that deep scope too. Changed file bytes, root/connection identity,
properties, raw ExtraParams, CRC/serial or bindings cannot authorize a reuse.
Capture registration is bounded, memory-only and cleared on login; no baseline
file is trusted merely because it exists after restart. A returned JSON capture
without `file` does not register a file SHA.

The JSONL recovery records and successful receipts include `fingerprint` with
`schemaVersion`, a cache `buildRevision` and `parentRevision` (not the HUD's
semantic version), exact root, logical bindings, per-prim observed CRC/serial and
property hashes, each prim's `extraParams.sha256` and unsigned `extraParams.types`,
and a sanitized script identity/visible-asset hash. These tags
are evidence, **not cold-start trust**. Source/baseline/preview hashes remain in the
existing migration journal; source/configuration text is never added. In-place
uploads return their tag in the receipt, without creating a separate persistence
store. Failure discards reuse; it does not retry an upload or inventory mutation.

Receipt `performance.requests` distinguishes `scopeReads` (all checkpoints)
from actual `deepScopeReads`, `fullCaptures`, `cachedGeometryChecks` and
`fingerprintBoundaryReads`. A matching file-backed capture produces
`cachedCaptureReuses: 1` at the first geometry guard; subsequent geometry
guards stay cached. For a single-script migration, expect **zero full captures,
at most one deep scope**, and no mandatory closing full walk. With an already
warm stopped scope, expect two compact `fingerprintBoundaryReads` and zero deep
scopes. Counters with zero occurrences are omitted. `captureCacheEscalations`
and `performance.escalations` explain a rejected capture reuse. The original
external `hudCapture` time is outside the migration receipt.

**CRC coverage is deliberately not assumed.** The
[ObjectUpdate protocol notes](https://wiki.secondlife.com/wiki/ObjectUpdate)
describe CRC as an object-cache value; the
[viewer decoder](https://github.com/secondlife/viewer/blob/develop/indra/newview/llviewerobject.cpp)
stores it as `mTotalCRC`. Neither establishes a Second Life server checksum
contract for geometry, textures, names/descriptions, inventory or running state.
Full and compressed updates now retain the observed token; a differing cached
update invalidates its decoded-cache status and requests a complete update.

| Dependency | Independent fast-path evidence; CRC is not its proof |
|---|---|
| Geometry, raw textures, text, media, ownership and labels | Fresh batched complete updates/properties at boundaries; observed field hashes between steps |
| ExtraParams (including unrecognized types) | SHA-256 of exact raw bytes in full/compressed updates; fresh boundary observations and cached hash comparisons between steps |
| Link order, UUID membership and face count | Compact authenticated helper bindings at boundaries; cached object ancestry/identity checks between steps |
| Root task/source/permissions | Fresh root task inventory even when serial is unchanged; exact intended item/visible asset/permission comparisons |
| Child task inventory | Fresh boundary serials and matching cached identities; deep inventory read on changed/unknown serial |
| Script state | Fresh all-script replies at boundaries and helper/touched-state checks between steps; never a source/CRC inference |

Unknown/zero CRCs, missing serials, changed child CRC/serial, unexpected root token
changes at entry, property drift, missing/reordered bindings or uncertain identities
prevent reuse. Where the connection and measured baseline permit, scope anomalies
escalate to the deep scope and full layout verification; incompatible observations
still refuse. An in-place fingerprint mismatch without a measured baseline requires
full registration/revalidation rather than silently accepting a new base.
ExtraParams drift escalates to a deep read even if the CRC/serial are unchanged.
If the changed bytes persist, refuse rather than rebaseline them: the measured
layout does not semantically validate arbitrary extra parameters. An empty block
and an encoded zero count have distinct hashes; a wire-format change also escalates.
Missing/conflicting replies, connection changes or unrecognized root inventory
changes abort safely. They cannot be converted into a successful cache hit.
Hidden asset IDs remain unknown source identity, even after a deep walk.

These are discrete observations, not proof that another viewer never briefly
started a script or made an unreported edit between checks. All bot compile packets
still request stopped execution, and the bot sends no startup/reset packets.
Do not edit/reset/start scripts concurrently. Backups-before-removal, all-compiles-
before-removal, Experience checks, next-owner readbacks and recovery semantics are
unchanged.

The old `unsupported-extra-parameters:<uuid>` diagnostic retained only a boolean,
not the parameter type. A UUID or that diagnostic cannot identify the type
retrospectively. New receipts and `primFind`/`primRead` expose type IDs and the hash,
never the raw payload. The [viewer type definitions](https://github.com/secondlife/viewer/blob/develop/indra/llprimitive/llprimitive.h)
include flexible `0x10`, light `0x20`, sculpt `0x30`, projector `0x40`, mesh `0x60`,
extended mesh `0x70`, render material `0x80` and reflection probe `0x90`.
These observations do not prove the contents of referenced mesh/material assets.
This migration-only change does not broaden scoped geometry edits or rez-surface
checks that still require `noExtraParams`.

**Single root in-place recompile budget (estimates, not live timings):** the offline
82-prim/22-script fake performs 27 prim-read packets, 48 script-state method reads,
seven root inventory reads, two compact binding probes and zero child inventory
reads on a warm recompile. Actual inventory transport and helper state replies add
requests; normal 200 ms send pacing is unchanged.

| Phase | Before, using the reported ~63 s deep scope | Healthy warm budget |
|---|---|---|
| Preflight and stopped barrier | At least one deep scope, ~63 s | 7-12 s, compact batches plus all-script state |
| Pre-upload guards | Another deep scope, ~63 s | 2-5 s, root/item checks |
| CAPS compile and Experience | Compiler/network-dependent | 1-10 s reserved |
| Asset/stopped/boundary readback | Another deep scope, ~63 s | 8-15 s |
| New cache tag | External full-scope/capture tagging could add ~196 s | Local hashing/receipt or journal, under 1 s budget |

The planned healthy total is roughly 20-45 s, within the requested one-minute
target, not a simulator latency guarantee. A cold read, mismatch, retry/timeout,
large inventory transfer or slow compiler can exceed it and is reported, not
hidden by skipping checks. For staged migration the previous two-script fake made
22 scopes and six full captures; the fingerprinted equivalent uses one cold full
capture, then **zero** full captures/deep child inventory walks on a subsequent
matching operation. Copy, folder and permission network costs are additional.

Legacy task-inventory header reads allow **two read-only retries** of `RequestTaskInventory`, only while the exact target reply is still missing. The existing `Prims.refreshTimeoutMillis` now also governs this header wait (default 15000 ms), divided across three rounds rather than multiplied. The header request/wait allowance is `refreshTimeoutMillis + 4 * spacingMillis` milliseconds; the initial geometry/properties refresh and unchanged 30000 ms xfer timeout are separate. Pacing is retained, and a header arriving during a pacing wait prevents the next resend. Terminal header timeouts include the target UUID, unsigned local ID and retries actually sent.

Every header request/reply is bound to its original region, agent/session, prim UUID/local ID and cache identity. Replies for other targets/circuits, or before any request is issued, cannot satisfy it. One pending request per UUID remains enforced and is removed on all outcomes. The first accepted filename/serial is fixed; identical duplicates are harmless, conflicting headers fail closed, and a context/identity change aborts instead of yielding inventory. A matched, explicit empty filename still means genuinely empty inventory; missing/malformed headers, invalid or zero-byte files and xfer failures do not become `[]`. No header retry repeats an xfer, topology operation, script write or upload.

The [official viewer's legacy request](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/llviewerobject.cpp#L3061-L3088) sends `RequestTaskInventory` reliably. Its [reply handling](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/llviewerobject.cpp#L3358-L3422) documents unsolicited inventory notifications and serial-based delayed re-fetches: the reply has task UUID/serial/filename, **no request nonce**. [OpenSim also marks the reply reliable](https://github.com/opensim/opensim/blob/129310bdbd8e7ce1389caf4d6ab0e757ba1659cd/OpenSim/Region/ClientStack/Linden/UDP/LLClientView.cs#L2809-L2833); this is implementation evidence, not a guarantee about Linden's simulator. Transport ACKs do not prove that a matching application reply was generated or delivered to the waiter. A missing/exhausted/delayed reply or a rejected context can explain a one-shot timeout, but the live cause cannot be established without packet evidence. JSLBot dispatches the header to all handlers; Auditor does not consume it on Prims' behalf. A late or unsolicited reply for the same task cannot be distinguished by a wire nonce, so conflicting bindings are rejected rather than assumed fresh.

Scripts copied from inventory start stopped. A no-copy item move additionally needs `allowNoCopy true`. Same-name replacement is never implicit. `primTaskReplace` aliases task-script source replacement through `primScriptUpload`; non-script replacements use separately confirmed removal and addition. Raw `#include`/`#define` directives are rejected in compiler input; the encoded Firestorm editor comment is not compiler input. Upload defaults to stopped; add `running true` only intentionally. Reset is reported as submitted because the protocol has no reset-completion response.

### Stopped migration uploads and protected originals

`primRuntimeScriptCreate` creates one new `LSHUD_EquipPanel` (default),
`LSHUD_EquipPanelData`, `LSHUD_Bestiary`, `LSHUD_MainPanel`, or
`LSHUD_MainPanelData` (explicit `name`) item,
never replaces an existing item, and leaves every runtime script stopped:

```text
primRuntimeScriptCreate root <root-UUID> reference <existing-root-script-UUID> experience <authorized-experience-UUID> file "<private-upload-file>"
primRuntimeScriptCreate root <root-UUID> reference <existing-root-script-UUID> experience <authorized-experience-UUID> file "<private-upload-file>" execute true confirmCreate true
primRuntimeScriptCreate root <root-UUID> reference <existing-root-script-UUID> experience <authorized-experience-UUID> name LSHUD_EquipPanelData file "<private-upload-file>"
primRuntimeScriptCreate root <root-UUID> reference <existing-root-script-UUID> experience <authorized-experience-UUID> name LSHUD_EquipPanelData file "<private-upload-file>" execute true confirmCreate true
primRuntimeScriptCreate root <root-UUID> reference <existing-root-script-UUID> experience <authorized-experience-UUID> name LSHUD_Bestiary file "<private-upload-file>"
primRuntimeScriptCreate root <root-UUID> reference <existing-root-script-UUID> experience <authorized-experience-UUID> name LSHUD_Bestiary file "<private-upload-file>" execute true confirmCreate true
```

Both operations validate the owned standalone root, authenticated helper,
complete stopped scope, unique name, fresh nonzero reference Experience and
authorization. Creation uses `RezScript.Enabled=false`; source is compiled only
after exact private-item/stopped verification. The new item's next-owner mask
must match a freshly observed root reference with Modify/Copy/Transfer and zero
group/everyone masks. Only the new item is updated, after compilation and
positive Experience readback; permission, identity, scope, stopped state and
Experience are checked again. Failures report phase and new-item identity or
observed candidate IDs where available; never blindly retry, delete, start or
reset after an uncertain creation/upload. Asset visibility can be unavailable.
The `primExperienceTestCreate` command remains restricted to its diagnostic
namespace and private permissions.

Normal `primScriptUpload`/`primTaskReplace` already send `UpdateScriptTask` with `is_script_running=false` unless `running true` is explicitly requested; CAPS requires `state=complete` and `compiled=true`. This is a **compile-stopped request**, not upload-then-stop. The [official viewer request](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/llviewerassetupload.cpp#L831-L849) sends that same running flag together with exact `task_id`/`item_id`; [UpdateScriptTask](https://wiki.secondlife.com/wiki/UpdateScriptTask) returns the compiled source asset UUID. Neither command changes permissions; both refuse source uploads when the task script lacks Modify.

For an **existing Modify script** on the standalone copy, use the additional migration-only command:

```text
primScriptUploadStopped root <standalone-root-UUID> target <exact-containing-prim-UUID> item <exact-task-script-UUID> file "C:\hud\State.upload.lsl"
primScriptUploadStopped root <standalone-root-UUID> target <exact-containing-prim-UUID> item <exact-task-script-UUID> file "C:\hud\State.upload.lsl" execute true confirmReplace true
primScriptUploadStopped root <standalone-root-UUID> target <standalone-root-UUID> item <exact-task-script-UUID> file "C:\hud\HUD.upload.lsl" experience <authorized-experience-UUID> execute true confirmReplace true
primScriptUploadStopped root <standalone-root-UUID> target <standalone-root-UUID> item <exact-task-script-UUID> file "C:\hud\Layout.upload.lsl" experience <authorized-experience-UUID> confirmExperienceAssignment true execute true confirmReplace true
primScriptUploadStopped root <standalone-root-UUID> target <standalone-root-UUID> item <exact-unbound-script-UUID> file "C:\hud\Layout.upload.lsl" confirmUnbound true execute true confirmReplace true
```

Preview makes no grid requests. Execute requires bot-owned Modify root/target, script Modify, complete helper-confirmed root/child membership, and **every runtime script already stopped** (only the unique root capture helper may run). It checks this scope before and after compilation; a running root controller blocks even when the target is stopped. It refuses helper replacement and never sends start, reset, or stop-after-upload commands. Read-only helper metadata probes do not install, replace or reset the helper.

Optional `experience` selects an explicit authorized nonzero Experience.
Omission freshly reads and **explicitly resends** the current association
(including an observed unbound UUID), rather than assuming an omitted field
preserves it. Any nonzero association requires fresh creator/contributor
authorization; changed/unknown pre-send metadata or mismatched postcompile
`GetMetadata` refuses success. Receipts include requested, before and observed
Experience plus `experienceVerified`. Explicit zero is not a clearing shortcut.

When the pre-upload association is not independently observable, an explicit
nonzero `experience` may be assigned only with
`confirmExperienceAssignment true`. This opt-in accepts only a fully read
top-level `<undef/>` response with diagnostics `complete`,
`no-read-error-observed`, and `undefined`; the prior association remains
`null`/unknown in the receipt, never inferred as zero. The selected Experience
must still appear in the fresh authorized creator/contributor list, and the
postcompile metadata must positively report that exact nonzero UUID.
No-values/empty, non-map, multiple-value, malformed, error, interrupted,
transport, or read-error responses remain refusals. The flag requires an
explicit Experience and cannot be combined with `confirmUnbound`. Without the
flag, the existing unknown-association refusal is unchanged.

Successful empty `GetMetadata` maps are retried at most twice (three reads total,
100 ms between reads); requests, retries and all other failures remain bounded.
Transport, malformed, error, invalid or nonempty field-missing responses
are not inferred to mean unbound and do not receive these retries.

`confirmUnbound true` is a separate explicit opt-in for a known unbound script.
It sends zero Experience and refuses any observed nonzero association; it cannot
be combined with `experience` or used to clear a binding. With this consent only,
a persistently successful empty metadata map or a fully read top-level `<undef/>`
response can stand for operator-confirmed unbound state. The undefined response
must have diagnostics `complete`, `no-read-error-observed`, and `undefined`;
no-values, non-map, multiple values, failed or interrupted reads remain refusals.
An inferred readback has `experienceVerified:false` and respectively
`experienceReadbackObservation:"confirmed-unbound-metadata-field-missing"` or
`"confirmed-unbound-metadata-undefined"`, not an independently verified
association. Observed zero still reports verified.
Before/readback observation categories and `confirmUnbound` appear in the receipt.
Without this flag, persistent empty or undefined metadata remains a refusal.
Preview performs no reads or uploads.

The [viewer task upload](https://github.com/secondlife/viewer/blob/develop/indra/newview/llviewerassetupload.cpp)
always sends `experience`; publicly available client/protocol evidence does not
establish whether Second Life preserves or clears an existing binding when that
field is absent. This path no longer depends on that undocumented server behavior.

Success checks compiler acknowledgement, non-null `new_asset`, unchanged exact item/name/permissions/membership, and stopped running-state replies. A visible asset ID must match `new_asset`. Hidden/null/zero task asset IDs are **unknown**, including helper IDs: they are not evidence of identical source. A hidden readback returns phase `compiled-stopped-item-verified-asset-hidden`, `assetReadbackVerified:false` and explicit `identityLimitations`; asset binding then rests on the targeted CAPS acknowledgement, not an independent asset readback. No protected asset source is fetched or hidden identifier guessed. The known-asset phase is `compiled-stopped-exact-item-verified`.

Failure returns root/prim/item, sanitized original/observed identities, acknowledged asset when available, phase, error class, safe `errorMessage`, performance/escalation evidence and stopped/running/unknown readback. Guard messages identify the failed invariant and may include the numeric drift values described above, not text or property values. Arbitrary dependency exception text is withheld because it may contain source/configuration. Descriptions are SHA256 hashes; raw compiler/source/configuration text and exception causes are not returned. Failed compilation may still update stored source; do not assume rollback. No automatic retry/reset/start occurs. A failed root-target upload invalidates its process fingerprint; the next operation performs a fresh deep scope registration automatically, not a separate `hudCapture`. This does not resolve an uncertain prior upload: inspect exact item, running state and acknowledged asset limitations before deciding on another write. If the simulator reports running despite the false request, the operation reports a **startup barrier violation**: callbacks may already have run. A later stop cannot undo them. No concurrent viewer saves, resets or root-controller starts are safe.

**A Modify object does not make its no-Modify scripts editable.** The in-place command cannot migrate protected HUD/FX/State/etc. Use the separately confirmed `hudScriptMigrate` workflow below instead; no protected source is read or compiled in place and no old masks are changed.

### Experience-bound private stopped compile tests

This is **new test creation only**, not migration, replacement or permission repair.
Use an exact original **task item UUID**, not its asset UUID or an agent inventory
link, as the Experience reference:

```text
primExperiencePreflight root 61f41e66-87cd-1467-9b6f-c2bf4c904f7a item <original-root-task-script-UUID>
primExperienceTestCreate root 61f41e66-87cd-1467-9b6f-c2bf4c904f7a reference <original-root-task-script-UUID> experience <authorized-public-Experience-UUID> name JSLExpTest_State_01
primExperienceTestCreate root 61f41e66-87cd-1467-9b6f-c2bf4c904f7a reference <original-root-task-script-UUID> experience <authorized-public-Experience-UUID> name JSLExpTest_State_01 file "<private-upload.lsl>" execute true confirmCreate true
```

Read-only preflight uses fresh owned standalone root/task metadata; **the reference
script needs no Modify/Copy** and its source is never fetched. The viewer's
[GetMetadata association request](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/llmessage/llexperiencecache.cpp)
POSTs `object-id`, `item-id`, and `fields: ["experience"]`. An explicit zero UUID
means observed unbound; an absent/malformed field means unknown, never unbound.
The [script editor's Experience selection](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/llpreviewscript.cpp)
GETs `GetCreatorExperiences`, using its `experience_ids` as the authenticated
agent's creator/contributor compile list. Membership, not script creator identity,
group membership or Experience-use permission, supplies compile authorization.
This does not infer a particular administrative role.

Public names are resolved using `GetExperienceInfo` at
`id/?page_size=1&public_id=<UUID>`, validating one exact non-invalid,
non-disabled, non-suspended record. Only public UUID/name are returned, never
`private_id`, descriptions or complete Experience records. `status` is
`reference-authorized`, `reference-not-authorized`, `reference-unbound`, or
`no-authorized-experiences` for an affirmative empty authorized list. Missing
capabilities, transport failures, malformed responses, or changed observations
report **unknown** instead of an empty list or assumed permission.

Creation preview reads the complete helper-confirmed script scope but neither
reads the source file nor writes anything. Execute requires both flags, an
unattached bot-owned Modify root/linkset, the unique running root capture helper,
and all other scripts already stopped. Names must match
`JSLExpTest_[A-Za-z0-9_-]{1,80}` and not exist in **any** root inventory item.
Choose eight distinct names and submit each approved compilation separately;
there is no automatic batch, retry or cleanup. The explicit nonzero Experience
must match the original's freshly observed, authorized association.

Each complete preview/create/compile/verification call participates in one
operation-local read context: properties are batch-refreshed once per scope and
unchanged child inventories are reused only against matching fresh full-property
and successfully observed task-inventory serials. Unknown/changed serials require
real reads; running-state replies are never cached. The changing root's inventory
is always downloaded, and the required full final inventory/state audit forces
downloads for every member. The context is cleared on success/failure; no cached
success carries into another command. Scope safety checks remain mandatory.

Packet-emitting pre-send validation temporarily suspends its outer guard and
transmission observer; nested reads keep their own identity/connection checks.
The outer mutation is revalidated after pacing, with pacing also applied after
its guard reads and a final read-free ownership/identity/connection gate before
new-script submission. A creation failure, including a validation stack overflow,
returns sanitized phase/item recovery guidance, not a null diagnostic. Inspect
the unique name/exact item and never blindly retry an uncertain creation.

One `RezScript.Enabled=false` creates a new task item. Its assigned UUID,
creator/owner, exact name/description, private observed permissions, and stopped
state must be verified before source upload. The existing private stopped upload
barrier is reused. Authorization is queried again immediately before upload.
**The official [UpdateScriptTask upload body](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/llviewerassetupload.cpp)
uses `experience`, not `experience_id`**, alongside `task_id`, `item_id`,
`target: "mono"` and `is_script_running: false`. No unbound fallback is sent.

Success requires the compiler's complete/compiled/nonzero-asset acknowledgement,
independent fresh `GetMetadata` association readbacks on the exact new item,
unchanged private item identity, stopped-state replies, and unchanged
original/helper identities and runtime states. Hidden task assets remain
explicitly `assetReadbackVerified: false`; association and stopped state must
still be independently verified. No original/helper source or permissions are
written; no script is replaced, removed, reset, started or run by this command.
If the simulator ignores the false flag, the reported startup barrier violation
means callbacks **may already have run**; the command does not silently stop it.

Failures identify a safe phase and the new item UUID when uniquely observed.
Ambiguity/timeout means unknown and leaves the item for inspection, never automatic
retry/removal. Command parameters are omitted from JSLBot's invocation log;
source, file paths, description/configuration hashes, raw compiler diagnostics
and nested exception causes are excluded from this command's results/errors.
The source is supplied only from the local console/API and necessarily reaches
the trusted simulator compiler. Do not enable external console recording or raw
transport logging. Existing standalone upload commands keep their behavior.

### Protected Copy-original replacement

#### Remaining root and child scripts

`hudRemainingScriptMigrate` replaces **one** explicitly identified script per
command. It only accepts `UI` or `Attacher` on the root, or `Floating text` on
an exact direct child. It never selects the nine HUD replacements or other items.
Provide the authorized source's SHA256, exact prim and original task-item UUID,
and an existing owned folder for the backup:

```text
hudRemainingScriptMigrate root <root-UUID> target <root-or-child-UUID> item <original-task-item-UUID> name "Floating text" file "<private-upload.lsl>" sourceSha256 <upload-file-SHA256> backupFolder <owned-backup-folder-UUID>
hudRemainingScriptMigrate root <root-UUID> target <root-or-child-UUID> item <original-task-item-UUID> name "Floating text" file "<same-private-upload.lsl>" sourceSha256 <same-upload-file-SHA256> backupFolder <same-backup-folder-UUID> execute true confirmReplace true confirmNextOwner true previewHash <preview-SHA256> migrationFile "<new-private-journal-path>"
```

For root scripts, use the root UUID for `target` and the exact `UI` or
`Attacher` name. Preview reads the selected prim/item, reports its observed
Experience UUID, observation category and `confirmUnbound`, and requires the
original to be stopped and Copy-permitted. Without opt-in, the all-zero UUID
means explicitly observed unbound; missing or invalid metadata blocks replacement.
For child `Floating text` only, if independent evidence confirms a successful
missing response or missing field means unbound, add `confirmUnbound true` to
**both** preview and execute. These
two categories then use the zero UUID as an inferred unbound association, compile
without an Experience key, and accept zero or those same missing categories in
the replacement readbacks. Request failures, error responses and invalid fields
always block. The confirmation and exact original observation category are
bound into the preview hash; obtain a new preview if either changes. For a bound Experience,
fresh creator/contributor authorization is required before compilation. Execute
checks the preview again, verifies a new Copy backup in the chosen folder,
compiles a private stopped replacement preserving the observed association,
then removes the original and installs the exact name and M/C/T permissions on
the **new item only**. Association, permissions and stopped state are read back
after installation. Source and paths are excluded from command logging and the
recovery journal. Source may become visible to recipients under these permissions.

To diagnose Experience metadata without compiling, granting permissions or
requiring Modify/Copy, use the exact root, direct-child (or root) prim, task-item
UUID and case-sensitive name:

```text
primExperienceInspect root <root-UUID> target <root-or-child-UUID> item <task-script-UUID> name "Floating text"
```

`associatedExperience` is non-null only when explicitly observed; `status` is
`bound`, `unbound`, or `unknown`. For unknown metadata, `observation` reports
whether the request failed, response was missing, returned an error, lacked the
field, or contained an invalid field; raw server errors are not returned.
`metadataDiagnostics` provides only fixed transport phase, stream-read and
top-level LLSD shape categories for that request. `complete` plus
`no-read-error-observed` and `no-values` or `undefined` means the parser
returned no map from a response read without a reported scanner error; `map`
is distinct. An opening/reading phase indicates a transport/read failure or
empty body, and `parsing-response` indicates parser failure. A scanner can
suppress a read exception, so `read-error-observed` leaves even a completed
parse uncertain. No response body, endpoint, exception text or Experience
identifier is included in these diagnostics. They do not change the observation
or any upload guard, and earlier receipts cannot reveal these categories.
`authorizationStatus` distinguishes an observed `authorizedExperiences` list,
including an empty list, from an unknown authorization list (`null`). Both
target ownership/membership and item identity/name are checked again after the
read; changing them rejects the result. The original root-only
`primExperiencePreflight` behavior is unchanged.

The command refreshes only the root and selected target, not the entire linkset;
do not make concurrent inventory or geometry edits. Folder arrival must be
unambiguous, so do not concurrently add inventory to the backup folder. Hidden
asset IDs cannot independently prove source equivalence. On any failure, inspect
the new journal, backup and selected prim before recovery: pending mutations may
have succeeded and are never automatically retried. Repeat preview for every
item. Successful script permission readbacks do not establish the containing
inventory object's recipient rights or clear its no-Modify label.

#### Fast root-only replacement using existing backups

`hudScriptMigrateFast` is an opt-in alternative using the same root runtime-script
allowlist as the thorough command below.
It requires the original thorough migration's private JSONL journal and its existing
owned backup folder. The last journal record must bind each selected original to
one backup whose fresh folder metadata still matches. Hidden asset IDs cannot
independently establish identical source. The fast preview reads the root and backup
folder and checks Experience authorization; it binds the manifest, folder, complete
prior-journal bytes, Experience and requested permissions to the returned hash.

```text
hudScriptMigrateFast manifest "<private-manifest-path>" backupFolder <existing-backup-folder-UUID> priorJournal "<prior-private-journal-path>" experience <authorized-experience-UUID> nextOwner modify,copy,transfer
hudScriptMigrateFast manifest "<private-manifest-path>" backupFolder <existing-backup-folder-UUID> priorJournal "<prior-private-journal-path>" experience <authorized-experience-UUID> nextOwner modify,copy,transfer execute true confirmReplace true confirmNextOwner true previewHash <fast-preview-SHA256> migrationFile "<new-private-journal-path>"
```

Omit `nextOwner` and `confirmNextOwner` for the private default. Granting script
permissions can expose their source and embedded configuration. The command stages
one private stopped script, uploads it with the freshly authorized Experience,
checks compilation and association, removes its backed-up original, then installs
the exact name and optional next-owner bits in one metadata update. It verifies
the root task inventory after each mutation and once at the end; it never starts
or resets scripts. Delayed readback may cause bounded read-only polling, never
retransmission of a mutation. It does **not** audit linkset geometry, child inventories,
unrelated scripts or whether originals are stopped. Stop the runtime scripts
beforehand and avoid concurrent edits. Simulator timing is not guaranteed.

The new journal records pending operations and completed item IDs without source,
descriptions, paths or compiler diagnostics. On failure inspect the exact root,
stage and journal before any recovery; a pending operation may have succeeded.
There is no automatic retry or rollback. After resolving any uncertain item,
create a new manifest containing only still-original remaining items and obtain
a new preview and journal. Never blindly repeat the original manifest. The prior
backup journal and folder remain unchanged. A successful script permission
readback does not establish recipient rights on the containing inventory object.

#### Thorough replacement

```text
hudScriptMigrate manifest "<private-manifest-path>" backupParent <owned-agent-folder-UUID> experience <authorized-experience-UUID> nextOwner modify,copy,transfer
hudScriptMigrate manifest "<private-manifest-path>" backupParent <owned-agent-folder-UUID> experience <authorized-experience-UUID> nextOwner modify,copy,transfer execute true confirmReplace true confirmNextOwner true previewHash <preview-returned-SHA256> migrationFile "<new-private-journal-path>"
```

Preview reads local files only. Omit `nextOwner` and `confirmNextOwner` for the private default. The opt-in grants the listed bits to the next owner **only on newly installed replacement scripts**, so it can expose their source and any compiled-in configuration to recipients. Use it only with explicit authorization; permissions on the containing inventory object also determine whether the handoff is possible. Preview binds the Experience UUID and permission bits as well as the final measured standalone snapshot, original root script UUID/name pairs, separately built source bytes and backup parent; changing any requires a new preview. All manifest paths are relative to the bot's working directory unless absolute. The manifest has this shape (placeholders are not executable):

```json
{
  "version": 1,
  "root": "<standalone-root-UUID>",
  "baseline": "final-measured-reindexed-snapshot.json",
  "baselineSha256": "<exact-file-SHA256>",
  "scripts": [
    {"name": "HUD", "item": "<original-task-item-UUID>", "file": "HUD.upload.lsl", "sha256": "<upload-file-SHA256>"},
    {"name": "LSHUD_State", "item": "<original-task-item-UUID>", "file": "LSHUD_State.upload.lsl", "sha256": "<upload-file-SHA256>"}
  ]
}
```

Use the actual post-topology capture tagged `reindexed-awaiting-script-migration`, not the pre-link 78-prim capture or guessed indices. Rebuild and audit every affected constants consumer against its measured UUID/link map. Entries may select only root `HUD`, `UI`, `Attacher`, `LSHUD_Avatar`, `LSHUD_FX`, `LSHUD_Inventory`, `LSHUD_Layout`, `LSHUD_Materia`, `LSHUD_State`, `LSHUD_Stats`, and `LSHUD_Zone`; select every consumer requiring replacement. The helper and child items cannot be replacement entries. All unselected scripts remain in the complete inventory/running-state barrier and are not written.

Execute requires an initialized agent inventory, bot-owned Modify standalone root and children, exactly one running root helper, all other runtime scripts already stopped, and fresh Copy on every selected bot-owned original. A new exclusive owned child folder is created under `backupParent`. Each [MoveTaskInventory](https://wiki.secondlife.com/wiki/MoveTaskInventory) request copies one original: the [viewer retains Copy items](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/llviewerobject.cpp#L2953-L2978). The module verifies one attributable folder arrival, all permissions/metadata preserved, and the original still present. Hidden asset IDs are unknown: the explicit request, exclusive folder and unchanged original bind the copy, not `zero == zero`. No no-Copy fallback exists.

Results and recovery journals report `copyOutcomes` per original (`copyOutcome`
for `hudRemainingScriptMigrate`). `submitted` means a successful local socket
send; `circuitAckObserved` means a matching transport ACK. Both are `null` if
the sender provided no transport evidence. Neither proves inventory delivery.
Only a matching new folder item sets `inventoryObserved` and `inventoryItem`.
Until then `outcomeUnknown` is true, even after an ACK. Missing or ambiguous
readback stops the migration without inferring refusal or submitting a new copy.

**All backups finish before staging; all compilations finish before any removal.** The viewer Contents/New Script path creates uniquely named `!!migration_<UUID>` bot-owned task items with `RezScript.Enabled=false`. An explicit nonzero `experience` is required; the authenticated creator/contributor list is freshly checked before each upload. When replacing `UI`, the original item's observed Experience must also match the selected Experience before backup and again before removal; unknown, unbound or different associations stop the migration. Supplied preprocessed source is compiled onto those exact items using `UpdateScriptTask.experience` and `is_script_running=false`, acknowledged `compiled=true`/non-null `new_asset`, unchanged task identity, and stopped readback. Independent `GetMetadata` must report the exact Experience after compile and again after rename; missing, unbound, invalid or mismatched results stop the migration and never fall back to an unbound compile. Failures after journal creation retain recovery evidence; preflight failures send no writes. The fast path applies the same original-UI and installed-UI Experience checks. This creates new task-inventory scripts directly; it does not need `NewFileAgentInventory`, agent source asset uploads, texture uploads, or a paid-upload fallback.

Without an eligible fingerprint, complete layout captures run initially, before
every original removal, after every installation, and finally; staging each
stopped script does not add a separate full capture. A two-script fallback batch
uses six full captures and a one-script fallback uses four. Once a full scope,
measured geometry and usable CRC/serial/binding observations establish a warm
fingerprint, subsequent guards use the compact checks above instead. A matching
same-process file-backed `hudCapture` supplies that measured geometry without
the initial internal capture, so all four single-script geometry guards can be
cached. Detected
staging drift blocks removal or triggers deep revalidation; existing recovery
records retain staged items and backups. No wall-clock success is guaranteed.

For **new migration items only**, the observed permissions must affirmatively be private before any source upload: non-null bot ownership, not group-owned, effective owner Modify, exactly zero group/everyone masks, and next-owner mask containing only Move (`0x80000`) or no bits. Any next-owner Copy/Modify/Transfer or unknown bits block upload. Sale type must explicitly be `not`; a known nonnegative inactive price is allowed because it grants no sale while type is `not`. Initial simulator normalization of owner/base masks or removal of next-owner Move is allowed only within these constraints. The same private gate runs at the final source pre-send readback, after compilation, and at exact-name installation; existing exact-identity checks still reject later permission drift, even between two otherwise private profiles. After installation and Experience verification, the separately confirmed opt-in sends one exact-item metadata update adding only requested next-owner bits, as in the [viewer task item properties path](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/llsidepaneliteminfo.cpp#L1011-L1033), then requires fresh stopped-item, unchanged-other-fields, exact-mask and complete-scope readback. Capped/unknown masks stop and record the observed candidate; no automatic retry. Originals, backups, helpers and other runtime items never have permissions changed.

Task inventory requires explicit valid owner/group IDs, all five permission masks and sale fields; missing, malformed or duplicate permission fields cannot default to private. The [pinned viewer's legacy export](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/llinventory/llpermissions.cpp) omits `group_owned` when false: that omission is accepted with affirmative bot owner identity, but unknown explicit ownership tokens are rejected. A simulator that forces next-owner Transfer when Copy is absent does **not** satisfy this policy: stop for review before uploading, without relaxing the gate or changing any existing item's permissions. **Inventory permissions do not prevent the simulator/compiler receiving uploaded source**; they restrict inventory access, not the trusted compilation service. Treat source, manifest, journal and local configuration as private; opt-in recipient permissions intentionally broaden access. Command invocation parameters are redacted; don't enable external console recording or raw transport logging.

Only after every backup and compilation passes does the module remove each backed-up original and rename its already compiled, stopped replacement to the exact old name/description. The [viewer rename](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/llpanelobjectinventory.cpp#L308-L323) updates existing-item metadata with [UpdateTaskInventory](https://github.com/secondlife/viewer/blob/cf5868712b8a6cad93f7bdca550206a318f6c7fa/indra/newview/llviewerobject.cpp#L3733-L3764); this path uses the exact staged item UUID, null asset transaction and acknowledged compiled asset CRC, not a script start. Correct-name identity, unchanged script scope, stopped states and the complete measured prim geometry/state are checked again. A visible task asset must match the compiler acknowledgement; hidden readback records `assetReadbackVerified:false`, never independent source proof.

The new JSONL journal persists each pending/verified phase, root/baseline/preview hashes, backup folder, original/backup/staged identities, source hashes, compiled acknowledgements, Experience verification, requested next-owner bits, before/after observed masks and installed status. Descriptions are hashes, never source/configuration text. Lost or ambiguous responses stop all further mutations; observed unverified candidates, or the unique pending stage name and folder when no candidate could be read, remain recoverable. Persistence failure also halts work. Originals/backups/stages may remain at different phases: inspect them before deciding recovery, never blindly rerun. There is **no automatic resume, retry, cleanup, rollback, unconfirmed permission alteration or helper write**. A lost state reply or simulator startup-barrier violation means state is unknown, not safely stopped.

On verified success, phase is `complete-all-runtime-scripts-remain-stopped`. Keep replacements and all other runtime scripts stopped until separately approved startup/resume sequencing and the root controller's reset/login behavior have been audited in rebuilt GPHUD code. This workflow does not supply that runtime audit or resume command. Viewer/protocol semantics and offline tests do not replace the operator's first grid readbacks. The equipment background remains an unuploaded placeholder and floating-text glyph clearance remains unverified. **The `!!equip_*` names are not application-wide inactive:** legacy `LSL\UI.lsl` routes `!!` names through dialog selection/processInput before its SHUTDOWN check, even though HUD dispatch ignores them; `legacymenu` is also actionable after startup. Do not restart runtime scripts under an assumption that either naming convention is inert. Any separately approved safer naming (including empty names) requires actual readback and touch-route review before restart.

Wait for the normal initial inventory download to finish before task-add and inventory handoff operations. Helper creation is task-local and does not depend on an agent inventory source item. Inventory searches intentionally reject use during bootstrap; incoming item metadata is cached without invoking those readiness-gated searches.

## Provisional equipment-strip example

These approved names are prim metadata; JSLBot does not implement equipment server commands:

| Logical plan ID | Intended final touch name | Prim |
| --- | --- | --- |
| 79 | `""` (empty) | Panel background |
| 80 | `Equipment.menu Weapon` | Weapon plate |
| 81 | `Equipment.menu Armor` | Armor plate |
| 82 | `Equipment.menu Accessory` | Accessory plate |

Four `add` edits with those logical IDs, `uuid: null`, and **measured** root-relative transforms express a design; default stable mode blocks adding them to the existing 78-prim HUD. Only the separately approved reindex mode can execute them, with runtime scripts left stopped for migration. Do not execute an old geometry-only preflight or interpret consecutive link numbers as an insertion mechanism. The approved names-only layout replaces the old `!!equip_*` labels; the operator confirms that the menu names route to the deployed server when running and touches are inert in standby. Those runtime claims are not established by this Java module or authorization to restart scripts. Empty background and menu names must be read back before any separately approved startup. For example, the Weapon edit has this deliberately unbound planning form:

```json
{"action":"add","link":80,"uuid":null,"name":"Equipment.menu Weapon",
 "position":null,"rotation":null,"scale":null,"shape":null,"faces":[],"text":null}
```

It intentionally fails validation until measurements replace all required null transforms/scale. Analogous background/Armor/Accessory design entries use logical IDs 79/81/82. Category labels, hex outlines and honeycomb detailing can be baked into manually uploaded texture art. The example neither uploads textures nor applies geometry automatically.

Preserve the identities/state of all 78 old prims, including popup prims formerly at 62..78. In reindex mode their link numbers may change and must be migrated. `Equipment.menu` and equipment item/texture state remain GPHUD-side contracts, not APIs supplied by JSLBot. Runtime layout, minimization/fading and popup anchoring still require separate HUD work.

A separately authorized disposable linkset control could observe the current grid's viewer ObjectLink behavior; it is not authorization to test on the HUD or a universal append guarantee. Reindex mode is a separately approved script-reference migration, never an automatic fallback or a claim of protected append. Rebuilding/delinking old children or using a separate equipment object remain different approaches requiring review.

## Verification boundary

The test suite is offline and covers layout validation/diff, packet bytes, full/compressed/terse state, face preservation, helper chunk assembly, inventory transfers, compilation response handling and preview safeguards. Actual Second Life login/auto-attachment, helper LSL compilation, simulator permissions/link ordering, task transfers and visual HUD results still require a later operator-controlled grid check on a copy. No actual existing HUD snapshot is claimed until `hudCapture` completes against a configured bot.
