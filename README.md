# JSLBot
Java Second Life Bot

A "from scratch" coded automated agent for Second Life written purely in Java.

See the Docs folder for various information.

With the `Agent` and `Objects` handlers, use `animations` to inspect the bot's currently signalled animation IDs, sequences and known source objects. `stand` stops poses attributed to the seat's linkset, not poses from attachments. `siton uuid <prim-uuid>` sends an immediate sit request.

With `homeseat` configured, login and a successful `home` wait for the destination handshake, the bot's own avatar, a self animation snapshot and at least one worn attachment root. The observed playbacks and attachment roots must then stay unchanged for `homeSeatQuietMillis` (default `5000`). This gives attachment scripts time to apply login-time overrides; it is not an acknowledgement from the scripts. At `homeSeatMaxWaitMillis` (default `30000` from the request), a handshaken destination gets one sit attempt even if there are no attachments, a signal is missing, or activity continues. Without a handshake the sit is cancelled after 15 seconds or the configured maximum, whichever is shorter. Both settings are top-level integer milliseconds: `1 <= homeSeatQuietMillis <= homeSeatMaxWaitMillis <= 300000`. The decision log includes counts, elapsed time and the observed quiet period. A manual `stand` or `siton` cancels a pending home sit.

For bot-driven HUD interrogation, measured JSON capture, guarded prim edits and task-script operations, see [Prim editing](docs/prim-editing.md). Load the `Prims` handler alongside `Objects`; writes require explicit execution parameters and layout apply defaults to preview.
