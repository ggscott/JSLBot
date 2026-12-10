# JSLBot
Java Second Life Bot

A "from scratch" coded automated agent for Second Life written purely in Java.

See the Docs folder for various information.

With the `Agent` and `Objects` handlers, use `animations` to inspect the bot's currently signalled animation IDs, sequences and known source objects. `stand` stops poses attributed to the seat's linkset, not poses from attachments. `siton uuid <prim-uuid>` sends an immediate sit request. With `homeseat` configured, login and a successful `home` instead wait for the destination handshake and the bot's own avatar object. After 15 seconds they try once without the avatar object if the handshake succeeded; without a handshake, they log the timeout and skip the sit. A manual `stand` or `siton` cancels a pending home sit.

For bot-driven HUD interrogation, measured JSON capture, guarded prim edits and task-script operations, see [Prim editing](docs/prim-editing.md). Load the `Prims` handler alongside `Objects`; writes require explicit execution parameters and layout apply defaults to preview.
