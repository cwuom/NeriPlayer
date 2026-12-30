# Synchronized LAN playback

The room must wait before first playback, track changes, seeking, resuming, and joining an active room. Playback stays at 1.0 speed. Per-device manual compensation remains part of the shared timeline.

## Start barrier

- A new revision holds all outputs before resolving or loading media
- Every current member that is not silent must confirm the matching media ID and load generation after buffering and clock synchronization
- The room then sends `LAN_ARM_PLAYBACK` to prepare the actual output while preserving the requested first music sample
- Each of these members must return `LAN_OUTPUT_READY` for that exact revision, generation, and media ID
- Only then does the room send a common future `SCHEDULED_ACTION`, with `loadGeneration` identifying a committed barrier
- A client must reject an unarmed or late commit and stay silent; it must never independently move its start deadline
- Load failure, timeout, membership loss, and cancellation stop the shared start rather than excluding a slow member
- Only a silent member is left out. A member whose sound was interrupted by a call or lost headphones refuses a start with `LAN_LOAD_FAILED` and `AUDIO_SUSPENDED`. It makes no sound, so it cannot be heard out of step. The host then skips it when loading, arming, and committing, and sends `LAN_PAUSED_STATE` so it shows the current track
- An iPhone cannot even load during a call. If it did not know about the interruption before, it refuses without `revision`. It is then skipped for that start only and asked again at the next one, because an older app version does not remember the interruption. A phone whose load was refused and that gets `LAN_PAUSED_STATE` when the room starts knows that it was left out and remembers it
- A silent member counts again after it sends `SYNC` or presses play. If the room is playing, everyone prepares again from the current position, as for a join. In a paused room `SYNC` never starts playback
- `SYNC` also clears the member's own record of a refused load, so a `LAN_PAUSED_STATE` that was already on its way does not silence it again
- A phone also sends `SYNC` by itself once its clock is ready after connecting, with the intent `CLOCK`. That one does not bring a silent member back, or the room would stop a second time for a phone that connects during a call. An older host does not know the intent and treats it like any other `SYNC`
- An interrupted host still pauses the whole room

The protocol uses version 9. Missing envelope versions continue to decode as version 2, so older peers are rejected explicitly. Queue edit results carry a request ID and committed queue revision; clients without these acknowledgments cannot join.

After all outputs are ready, the shared start lead is at least one second and at least 600 ms beyond the maximum compensation. The measured network budget can require a longer lead. Buffering, output readiness, and late-commit checks remain independent gates.

## Buffering

The host first tries a verified snapshot of its complete ordinary playback cache. It borrows that immutable file directly for local playback. Resource-limit errors while creating this optional snapshot fall back to the origin and leave the ordinary cache intact. Otherwise it publishes the opened origin immediately without waiting for EOF. Members prepare the authenticated host HTTP endpoint progressively, including when the host already holds a complete snapshot. A missing host file lease also falls back to progressive HTTP rather than a second complete download.

Network playback buffers at least two seconds beyond the fixed shared position, or the remaining media when near the end. This changes the buffering threshold, not the all-member barrier or the output deadline. Playback continues loading after the shared start. The first transition from actual playback into buffering requests a room-wide hold immediately; recovery waits for the same preparation and output barriers instead of letting one device resume independently.

Remote representations with a strong ETag share a bounded range window and validate reopened responses. Without a strong validator, one response is spooled to a private temporary file so later reads cannot mix representations. Unknown lengths can stream before EOF, but a forward seek beyond received data on a sequential source still waits for the missing bytes. The host snapshot SHA-256 identifies a verified file; progressive members do not claim whole-file hash verification before playback.

YouTube relay candidates use the platform's strict direct-stream policy. Captured player URLs pass the same gate as newly resolved URLs; a successful small-range probe alone is insufficient for a shared source. An upstream HTTP 403 triggers forced strict M4A recovery on the host. Members read only the host's authenticated media endpoint. HLS-only sources remain outside this progressive relay; the ordinary player's ability to use HLS does not establish that a source can be shared by this protocol.

## Output preparation

Use silent PCM to warm the AudioTrack and obtain stable hardware timestamps without consuming the first available music buffer. Count inserted frames separately and keep the public position at the requested position while armed. Freeze the silent AudioSink media position A and the requested position P; the first available PCM frame is placed at O + (A - P), where O remains the common origin including the local nudge. Lateness and the readiness budget are checked against O. This preserves the shared media timeline but cannot recover samples discarded by the decoder during a seek. Unknown, earlier, changed, or stale output anchors fail closed.

The audio port adds `armAudio(message, offsetMs, nudgeMs)` and `commitAudio(message, offsetMs, nudgeMs)`. Unsupported output preparation fails closed. Existing single-device scheduler tests may still exercise `scheduleAudio` directly; rooms use the barrier path.

The fixed commit phase reference validates the first music boundary. Once hardware timestamps confirm presentation, monitoring continues through the rolling timestamp window and output liveness checks. The original commit snapshot remains available for live compensation.

## Interface

Keep existing Material/Clean theme colors and surfaces. The main page presents room status, track, primary controls, and members. Permissions and advanced compensation/network details are collapsible. Never label network synchronization alone as verified acoustic synchronization.

Room previews use deterministic fixtures rendered by the app's composables:

<img alt="Material dark room" src="images/lan-room-material-dark.png" width="320"> <img alt="Clean dark room" src="images/lan-room-clean-dark.png" width="320">

Queue drags update local order immediately and submit an occurrence-based MOVE on release. Pending moves replay over incoming authoritative snapshots until both the matching edit result and its committed revision arrive. A rejected operation rolls back independently. Pending projections are not persisted. Playback taps publish waiting feedback immediately while the shared playback barrier remains authoritative.

Queue validation errors carry `intent=QUEUE_EDIT`; they do not cancel the current audio source or output. A confirmed selection updates displayed metadata and resets stale URLs and progress before persistence. Async source preparation checks the confirmed occurrence ID before and after loading, so an older task cannot restore a previous song or inject its progress into another occurrence of the same song.

## Paused connections

An active paused room keeps the playback service in the foreground. Temporary control loss retains the owned servers and room state, cancels stale source work and receiver jobs, and reconnects with capped exponential backoff. A host reconnect preserves room permissions and global volume. A paused room without a prepared source resolves it again after host recovery. Explicit destruction and an unavailable room ID terminate reconnection.

An unfinished initial queue handoff survives reconnection. Only the matching request result and its confirmed queue revision release the handoff. The host retains one successful initial result so a lost acknowledgment does not reapply an accepted queue. Initial playback is checked against the latest authoritative occurrence both before sending and when the server handles it, preserving newer selections made while the connection was recovering.

## Verification

Regression tests cover slow/failed members, output acknowledgments, stale generations, rapid track changes, joins, resuming, pauses, and late commits. Output tests cover silent-frame accounting, preserved intro, timestamp freshness, manual compensation, cancellation, and actual Media3 preparation on an emulator. Review the rebuilt UI on an emulator. Software timing evidence does not establish cross-device acoustic error; physical-device operations still require explicit permission.
