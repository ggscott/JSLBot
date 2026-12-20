# JSLBot
Java Second Life Bot

A "from scratch" coded automated agent for Second Life written purely in Java.

See the Docs folder for various information.

With the `Agent` and `Objects` handlers, use `animations` to inspect the bot's currently signalled animation IDs, sequences and known source objects. `stand` stops poses attributed to the seat's linkset, not poses from attachments. `siton uuid <prim-uuid>` sends an immediate sit request.

With `homeseat` configured, login and a successful `home` wait for the destination handshake, the bot's own avatar, a self animation snapshot and at least one worn attachment root. The observed playbacks and attachment roots must then stay unchanged for `homeSeatQuietMillis` (default `5000`). This gives attachment scripts time to apply login-time overrides; it is not an acknowledgement from the scripts. At `homeSeatMaxWaitMillis` (default `30000` from the request), a handshaken destination gets one sit attempt even if there are no attachments, a signal is missing, or activity continues. Without a handshake the sit is cancelled after 15 seconds or the configured maximum, whichever is shorter. Both settings are top-level integer milliseconds: `1 <= homeSeatQuietMillis <= homeSeatMaxWaitMillis <= 300000`. The decision log includes counts, elapsed time and the observed quiet period. A manual `stand` or `siton` cancels a pending home sit.

For bot-driven HUD interrogation, measured JSON capture, guarded prim edits and task-script operations, see [Prim editing](docs/prim-editing.md). Load the `Prims` handler alongside `Objects`; writes require explicit execution parameters and layout apply defaults to preview.

To see which way a rezzed mesh object faces, `primRender` produces labelled orthographic PNG views (north/south/east/west/top/bottom or root-axis views) from the real mesh and texture data, read-only and with no asset export; see [Single-object rendering](docs/object-rendering.md).

At login, `Objects` and `Inventory` also reconcile the current outfit once, even without `homeseat` or `Prims`. Set the top-level `reconcileLoginAttachments=false` to disable this (default `true`). After the handshake, inventory download and a quiet period for the bot's own attachment roots, the bot resolves object links in its Current Outfit Folder. It compares exact target inventory IDs with worn `AttachItemID`s again just before sending. A missing owned object gets one reliable add request at the object's saved/default attachment point (including occupied points); it never detaches, replaces, edits a link or retries a rez. Names are not identities. Temporary roots without inventory IDs are left alone.

Reconciliation uses `homeSeatQuietMillis` and must make its decision within `homeSeatMaxWaitMillis` of login initialization; an unsettled or unavailable observation results in a skip, not a speculative attach. The `Login COF add-only:` line lists unique eligible candidates, the already-worn count, requested target IDs and skip reasons. A request is not proof of wear: use `outfitInspect` after login to verify. If any adds are requested, the pending login home sit gets a new bounded window: it waits for the requested IDs to appear **and** for animations and roots to go quiet, with the usual one-sit timeout fallback. Teleporting `home` does not run reconciliation again.
