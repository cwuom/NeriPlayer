[English](./data-sync_EN.md) | [中文](./data-sync.md)

# Conflict-tolerant data synchronisation over GitHub and WebDAV

> **Summary** NeriPlayer runs no sync server. It synchronizes playlists, favourites, play history, play statistics and lyric edits between frequently offline devices through a GitHub repository or WebDAV directory supplied by the user; the storage only holds files, and all merging happens on the clients. Playlist members carry causal tokens (corresponding to an OR-Set), play statistics are sharded per device (corresponding to a G-Counter), and other conflicts are resolved by modification time with a fixed total order. An archive consists of content-addressed ZSTD blocks and a manifest; replacing the manifest is the only commit action, protected against lost updates by a branch-head precondition, an ETag or a timed lock. Archive version 5 (V5) stores a base plus a patch and append-only lyric groups; on a library of about 2,900 songs, the upload caused by playing one song drops from 544 KB to less than 1 KB. As of 2026-12-21, V5 has been tested only on a development computer against simulated servers; V4 passed 9 tests against three locally deployed WebDAV servers.

| Item | Content |
|---|---|
| Document version | 1.0, 2026-12-21 |
| Code covered | Android master `24621b0b3`, archive format V5 (envelope magic `NPSYNC05`). V5 was merged by [#1041](https://github.com/cwuom/NeriPlayer/pull/1041) as `4b89c317c` on 2026-12-20; the sync code is identical between `c20c97121` and `24621b0b3`. The desktop counterpart [#162](https://github.com/cwuom/NeriPlayer-Desktop/pull/162) was merged on the same day |
| First implemented | GitHub: 2026-01-08, commit [`d1cdbd2a5`](https://github.com/cwuom/NeriPlayer/commit/d1cdbd2a5); WebDAV: 2026-03-27, commit [`23e9a0458`](https://github.com/cwuom/NeriPlayer/commit/23e9a0458), [#85](https://github.com/cwuom/NeriPlayer/pull/85); statistics shards: 2026-07-12, commit [`dbee135f6`](https://github.com/cwuom/NeriPlayer/commit/dbee135f6); causal tokens: 2026-07-14, commit [`134e54267`](https://github.com/cwuom/NeriPlayer/commit/134e54267); V4 archive: 2026-10-03, [#475](https://github.com/cwuom/NeriPlayer/pull/475); V5 archive: 2026-12-20, [#1041](https://github.com/cwuom/NeriPlayer/pull/1041) |
| Public releases | GitHub sync first shipped in `NeriPlayer-8c2d9aa.01080055`, V4 in `NeriPlayer-ce75d95c.10031414` and V5 in `NeriPlayer-3a1efb048.12210310` (published 2026-12-20 20:36 UTC), after a Nightly pre-release built from `c20c97121`. The desktop release `NeriPlayer-26.12.28931` is built from the merge commit of #162 |
| Main code | [`modules/sync`](../../modules/sync/), shared models in [`modules/model`](../../modules/model/), Android adapters in [`modules/local`](../../modules/local/) |
| Authors | cwuom; TheSmallHanCat (#85, first version of WebDAV sync); zhoualex2011 (the dislike list and its records, commit [`9c0cc6fdb`](https://github.com/cwuom/NeriPlayer/commit/9c0cc6fdb)) |

## Abstract

This report describes how NeriPlayer synchronises playlists, favourites, play history, playback statistics and lyric edits among intermittently connected devices without operating a server of its own, using a GitHub repository or a WebDAV directory supplied by the user. The storage provider only holds files; all merging is performed by the clients. Playlist membership is represented by causal tokens composed of a device identifier and a per-device counter, and a deletion record removes only the tokens it has observed, so that a concurrent addition survives an older deletion. Playback statistics are partitioned into per-device shards. Copies of the same shard are combined by maximum and distinct shards are summed, which keeps repeated synchronisation free of double counting. The remaining conflicts are resolved by modification time, with a fixed total order over record content as the tie-breaker.

An archive consists of content-addressed ZSTD blocks and a single manifest. Replacing the manifest is the only commit action, and lost updates are prevented by the branch-head precondition on GitHub and by ETags or time-limited locks on WebDAV. The fifth archive version (V5) stores the main records as a base plus one patch and the lyric bodies in append-only groups, which reduces the upload for a small change to a few KB.

Membership tokens and counter shards correspond closely to the observed-remove set (OR-Set) and the grow-only counter (G-Counter) of the CRDT literature [1][2]. Merkle trees, content addressing, delta encoding and conditional writes are likewise established techniques. The contribution of this work is the application of these techniques to plain file storage while remaining compatible with legacy data that carries no tokens. The data model as a whole is not a formal CRDT; Section 4.9 states which components are commutative, associative and idempotent and gives counterexamples for those that are not. No systematic survey of comparable systems was carried out, and no claim of novelty is made.

As of 2026-12-21, V5 has been tested only on development computers against simulated servers. Its verification has included neither a phone nor the real GitHub and WebDAV services.

## 1. Problem and constraints

### 1.1 Design premise

The project operates no synchronisation server, and the maintainer does not intend to hold users' listening records. The storage that users can provide with almost no deployment effort is a private GitHub repository or a WebDAV directory on a cloud drive or NAS. Neither can execute project code: neither merges two playlists, assigns global sequence numbers to operations, or notifies clients of changes. Each device therefore reads the complete state, merges it locally and writes the result back conditionally. The storage only has to answer one question, namely whether the state has been modified by another writer since it was read.

The following constraints result from this premise.

- Devices may be edited offline for days, and their clocks may be inaccurate. No trustworthy global time is available during a merge.
- Lyric edits and long-term playback statistics cannot be re-acquired. When the order of two versions cannot be established, both are retained instead of one being selected by guesswork.
- Every playback modifies the statistics. Uploading the entire library after each change would be prohibitive in mobile data and in repository size.
- Data written by early versions carries no causal tokens, and older clients may continue to write older formats.
- A phone frequently grants a single app a heap of only a few hundred MB, so the merge cannot assume that all data can be expanded in memory at will.

### 1.2 Guarantees of the two storage types

Optimistic concurrency control records the version at read time and attaches to the write the precondition that this version is still current. The table lists the guarantees on which the client relies and the cases they do not cover.

| Storage | Guarantee relied on | Not guaranteed, or not relied on |
|---|---|---|
| GitHub | Commits are immutable, so the tree and contents read at one commit are mutually consistent; `createCommitOnBranch` requires the expected branch head `expectedHeadOid` [6]; `updateRefs` accepts the pre-update value `beforeOid` and is documented to update either all refs or none [7] | The official documentation does not state which error is returned when the branch head differs, so the client inspects both the error type and a fresh read of the branch head; requests are rate-limited; old commits and objects remain in the history |
| WebDAV: conditional requests | HTTP requires strong comparison for `If-Match` and forbids performing the method when the condition is false, precisely to prevent lost updates; `If-None-Match: *` lets a PUT succeed only if the resource does not exist [3] | A weak ETag cannot be used with `If-Match`; some servers return no ETag; rclone was observed to ignore both condition headers ([#495](https://github.com/cwuom/NeriPlayer/pull/495)) |
| WebDAV: locks | Once an exclusive write lock with `Depth: infinity` has been granted on the directory, writes that do not submit the lock token must fail [4] | Lock support is optional; the client can only request a timeout, the server decides it, and a lock may disappear at any time [4] |

No transaction spans several files. On WebDAV the sequence "write ten blocks, then write the manifest" may be interrupted at any point; Section 6.3 shows how every interruption point is rendered harmless.

### 1.3 Failure model

The failures listed below are considered. The storage is assumed to retain files faithfully but to perform no merging. Any party with write access to the repository or directory can forge a well-formed archive, because archives carry hashes and no signature; such malicious writes are outside the scope of this design.

| Failure | Consequence if unhandled | Handling | Section |
|---|---|---|---|
| Crash or disconnection during an upload | Other devices read a partly new, partly old state | Blocks are named by content and uploaded first; the manifest is replaced last | 6.3 |
| Two devices publish concurrently | The later write overwrites the earlier one | The conditional write fails; the client re-reads and merges again, with at most 3 retries | 4.1, 6 |
| Clock skew | An older edit is taken for a newer one | Token membership and statistics do not depend on time; lyric revisions never decrease; the remaining parts are still affected | 4.2, 4.5, 4.6 |
| A device returns after a long offline period | Old deletions erase additions, or deleted songs reappear | Deletion records cover only tokens that were observed | 4.2 |
| An old client continues to write | New fields are lost and the manifest is bypassed | The upgrade requires user confirmation, bound to the remote content | 6.5 |
| Incomplete or corrupt download | Missing data is interpreted as "the user deleted everything" | SHA-256 is verified for every block and for the complete record stream; nothing is applied unless all checks pass | 5.8 |
| The user edits during a sync | The merge result overwrites the new edit | A local mutation number is compared before the upload and again before applying | 4.1 |

## 2. Foundations and related work

A CRDT (conflict-free replicated data type) allows replicas to be updated independently without coordination and guarantees equal states once all replicas have received the same updates [1][2]. The state-based variant requires the merge function to be commutative, $a\sqcup b=b\sqcup a$, associative, $(a\sqcup b)\sqcup c=a\sqcup(b\sqcup c)$, and idempotent, $a\sqcup a=a$, and requires every local update to be monotone, that is, to move the state upwards in the order induced by the merge. Under these conditions the result is independent of the order and the multiplicity of state exchanges. This property matches file storage, in which one archive is read and merged repeatedly.

Three building blocks from this literature are used. An OR-Set tags every addition with a unique token, and a removal applies only to the tokens it has observed, so a concurrent addition prevails. A G-Counter keeps a separate count per replica, merges by element-wise maximum and reports the sum. A last-writer-wins (LWW) register selects one value by timestamp.

The commit side uses HTTP conditional writes [3], WebDAV locks [4] and GitHub GraphQL preconditions [6][7]. Blocks are compressed with Zstandard [5]. Naming blocks by hash, verifying them through a Merkle tree, cutting at content-defined boundaries and storing a base plus a difference are common techniques in backup and version-control software, and this report does not count them as contributions.

## 3. Data model

### 3.1 Record types

The complete state is one `SyncData` object. Field numbers are assigned through Kotlin `@ProtoNumber` annotations; no separate `.proto` file exists. The definition is in [`SyncDataModels.kt`](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/sync/SyncDataModels.kt). In the archive the object is serialised as a record stream in which each kind of record has a type number. The column "Key" gives the value by which the merge pairs records.

| Type | Record | Key | Main fields | Merge rule |
|---:|---|---|---|---|
| 1 | Playlist | Playlist ID | Name, creation time, modification time, deleted flag, order version | 4.3, 4.4 |
| 2 | Playlist song | Membership token, then song identity | See 3.2 | 4.2, 4.3 |
| 3, 4 | Favourite online playlist and its songs | ID and source | Name, cover, track count, time added, modification time, deleted flag, sort value | 4.7 |
| 5 | Recent play | Song identity | Play time, device ID, resume position | 4.7 |
| 6 | Sync log | Timestamp | Action, playlist, song, details | Deduplicated, newest 100 kept |
| 7 | Recent-play deletion | Song identity | Deletion time, device ID | 4.7 |
| 8 | Cumulative song statistics | Statistics key | Total duration, count, first and last play time, legacy base, shard list | 4.5 |
| 9 | Daily song statistics | Date and statistics key | As above, plus local date and hourly durations | 4.5 |
| 10 | Playlist song deletion | Playlist ID and song identity | Deletion time, device ID, removed tokens | 4.2 |
| 11, 16 | Playlist open count and its deletion | Playlist key | Count, legacy base, shards, observed deletion tokens | 4.7 |
| 12, 13 | Local playlist play count, cumulative and daily | Playlist ID, plus date for daily records | Count, legacy base, shards | As 4.5 |
| 14 | Bilibili video skip ranges | Video and part ID | Range list, modification time, deleted flag | 4.7 |
| 15 | Lyric edit or restoration | Song identity | Six lyric fields, source, matched ID, revision, edit state | 4.6 |
| None | Dislike list and its deletions | Kind (song or artist) and key | Suppression count, expiry, permanent flag, creation and update time | 4.7 |

The dislike list has no record type of its own. When [`SyncArchiveRecords.header`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/archive/SyncArchiveRecords.kt) builds the manifest header, it empties every other list but leaves these two, so they are stored in the header. The uncompressed manifest is limited to 1 MiB, whereas the list holds at most 1,000 songs and 200 artists with normally no more than 2,000 deletion records, so it fits within the limit. As a consequence, every published manifest carries the entire list.

### 3.2 Song records

A song record has 33 fields, which fall into five groups.

| Group | Fields | Use |
|---|---|---|
| Identity | Song ID, album string, media address, channel and audio IDs | Deciding whether two records denote the same song |
| Display | Title, artist, cover, duration, and the user-defined and original title, artist and cover | Follow the side selected by the merge |
| Lyrics | Matched original text, translation and romanisation, and the original version of each | Stored in the archive as references only, see 5.7 |
| Lyric state | Revision, three-valued edit flag, source, matched ID, time offset | 4.6 |
| Membership | Time added `addedAt`, legacy time added `legacyAddedAt`, membership tokens, metadata version | 4.2, 4.3 |

Local file paths never enter the sync data. A media address that refers to a local file is removed during mapping and sanitisation, and purely local songs are excluded from synchronisation.

### 3.3 Causal tokens

A causal token is a pair $(d, c)$, where $d$ is a random UUID generated on the device at first use and $c$ is an integer that starts at 1 and increases monotonically on that device. Every addition of a song to a playlist is assigned a new token. [`SyncDeviceStateStore`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/store/state/SyncDeviceStateStore.kt) commits the new counter bound to the encrypted preferences and returns the token only after this write has succeeded. With the reverse order, a crash after the token had been returned but before it had been persisted would cause the same token to be issued to another song after the restart, and deleting either song would delete both. Persisting first wastes at most a few counter values after a crash.

A token uniquely identifies one addition. It is not a version vector: the system does not record which updates each device has observed, so tokens cannot establish the order of two arbitrary edits.

### 3.4 Checkpoint

Two snapshots alone cannot distinguish "the other side has just added this song" from "this side has just deleted it". Tokens and deletion records resolve most cases, but legacy data without tokens, playlist order and renames additionally require knowledge of the state at the last sync. Retaining a full copy of the previous library would be too costly, so the checkpoint stored for each sync address contains only the following items.

- The instant at which the last read of the remote began, and the remote version at that time (the GitHub commit ID or the manifest fingerprint).
- The SHA-256 of the local name and of the remote name of each playlist.
- The SHA-256 of each playlist's member list, computed over the ID, time added, album, channel ID, audio ID and media address of each song in turn.
- For each playlist at this address, the SHA-256 of the last four names and member lists replaced, along with the playlist modification time at each replacement (Section 4.4). Unchanged items have no history. Reserved keys `@names` and `@members` in the `publishing` map let older versions with song details support read the current snapshot.
- For each song whose details the user has edited: the first 12 hexadecimal digits of the SHA-256 of its custom title, custom artist, custom cover and lyric offset, together with at most 4 values it had before. Songs without such edits take no space.
- The song details being published: noted in the same form before an upload starts, and cleared after the next successful upload or sync.

A hash can only indicate whether one side has changed since the checkpoint; it cannot restore the earlier content. The merge is therefore intermediate between a two-way and a three-way merge. The checkpoint is kept in the encrypted preferences and bound to the address, so changing the address clears it; if an older app version advances the sync time independently, the fingerprints no longer correspond to the time and are discarded. The implementation is in [`SyncPlaylistBaseline.kt`](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/sync/SyncPlaylistBaseline.kt).

The recorded instant is taken before the read begins. If the completion time were used instead, a change published by another device after the read but before its completion would be treated as already observed.

## 4. Merge rules

### 4.1 Sync procedure

```mermaid
flowchart TD
    A[Record local mutation number and take a snapshot] --> B[Read the remote archive]
    B --> C[Merge]
    C --> D{Real difference from the remote?}
    D -->|No| G
    D -->|Yes| E{Local still unchanged?}
    E -->|No| H[Defer and schedule another sync]
    E -->|Yes| F[Conditional publication]
    F -->|Remote changed| B
    F -->|Success| G{Local still unchanged?}
    G -->|Yes| I[Apply locally and advance the checkpoint]
    G -->|No| H
```

The execution order is given below. The entry point is [`SyncSession.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/runtime/SyncSession.kt), the retries are in [`SyncUploadRetryExecutor.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/retry/SyncUploadRetryExecutor.kt) and the commit in [`SyncSessionCommitter.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/runtime/SyncSessionCommitter.kt).

```text
sync(backend):
  wait until the local repositories are loaded, otherwise fail
  if another sync is running, return "busy" at once
  m0 = local mutation number
  local = local snapshot
  checkpoint = checkpoint of this address (the same copy for all retries)
  observedAt = now                          # must precede the read
  remote = backend.fetch()                  # on failure the sync fails, local state untouched
  for attempt in 0..3:
      known = not the first sync, and remote version == last recorded version
      merged = remote is empty ? initial(local) : merge(local, remote, checkpoint, known)
      if merged has no real difference from remote and no migration is needed: no upload, break
      if local mutation number != m0: schedule a follow-up sync, return "deferred"
      result = backend.upload(merged, remote.version)
      break on success
      if this is not a version conflict, or attempt == 3: fail
      remote = backend.refetch()            # read again, then merge again
  if something was uploaded: confirm in the checkpoint the playlist names and song details that now agree
  if local mutation number == m0:
      apply in order: deletions and lyrics -> playlists -> write playlist checkpoint -> favourites
               -> history -> playback statistics -> other statistics -> skip ranges -> dislike list
  if everything was applied and local mutation number is still == m0:
      save the remote version; save sync time = observedAt
  otherwise: schedule a follow-up sync
```

The local mutation number is a persistent counter that every edit increments. It removes the need to lock the playlists for the duration of a sync. If the user likes a song while an upload is in progress, the merge result is not applied locally, and the next sync recomputes the merge with that edit included. Content that has already been uploaded need not be withdrawn, because the same tokens and shards do not take effect twice when merged again.

A "real difference" disregards session fields such as timestamps and the device name. Without this exclusion every sync would produce an empty commit, and two devices would trigger each other's uploads indefinitely.

During a conflict retry `known` is always false. This rule originates in [#981](https://github.com/cwuom/NeriPlayer/pull/981). Device B adds a song offline before the checkpoint but uploads it much later. If device A considered only modification times, it would conclude that the remote had not changed since the last sync and would treat B's song as deleted. Any remote version that has not been observed before is now permitted to contain edits older than the checkpoint.

### 4.2 Playlist membership

#### Rule

Let $T_l$ and $T_r$ denote the token sets of the same song on the local and the remote side, and let $D$ denote the union of the tokens listed by all deletion records (tombstones) of the playlist on both sides. After the merge,

$$T = (T_l \cup T_r) \setminus D$$

and the song is retained if $T$ is non-empty. When device A deletes a song, it records only the tokens it observed at that time. If device B concurrently adds the same song again, B's addition carries a new token that is not in $D$, and the song is retained. Undoing a deletion likewise assigns a new token, for the same reason.

$D$ applies to the whole playlist and is not partitioned by song identity. Consequently the tokens still match when A deletes a song and B subsequently switches that song to another audio source, which changes its identity string.

Legacy songs without tokens can only be compared by time: such a song is retained if its time added is later than the most recent deletion of its identity. The time used here is `legacyAddedAt` where present, because the migration from the old format rewrites `addedAt` to encode the order. Comparing the rewritten value would invalidate all old deletion records at once, and every deleted song would reappear.

#### Pairing

The two sides may describe the same song differently. Pairing therefore tries the following criteria in turn: a shared token; an identical identity; identical channel, audio and sub-audio IDs; and finally the ID, title and artist together with a source hint. A single song may link several entries that were previously unrelated. The implementation joins them with a union-find structure, takes the union of their tokens and keeps the earliest position.

#### Pseudocode

The implementation is in [`SyncPlaylistSongMergePolicy.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/song/SyncPlaylistSongMergePolicy.kt), [`SyncSongMergeSelection.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/song/SyncSongMergeSelection.kt) and [`SyncPlaylistDeletionPolicy.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/playlist/SyncPlaylistDeletionPolicy.kt).

```text
mergePlaylist(L, R, deletions):
  make the user's song details in L and R agree (Section 4.3); skipped without a record of them
  (cl, cr) = compare with the checkpoint's member hash: did each side change? none without a checkpoint
  if exactly one side changed:
      P = the side that changed, S = the other     # P decides order, additions and removals
      songs = songs of P
      for each song of S: paired -> join tokens, other metadata from the side with the newer modification time;
                          unpaired with tokens -> append; unpaired without tokens -> drop
                          (append those too if there is evidence of an explicit clear)
  else if one side is empty and the other is not:
      non-empty side has tokens, or unseen remote version with clear evidence -> non-empty side; deletions decide
      both sides are legacy data -> clear if the empty side is newer, otherwise the non-empty side
      first sync of "Liked songs" with an empty local list -> remote
  else compare modification times with the last sync time:
      only one side is newer         -> that side first, same rule as above
      both newer, different times    -> the newer side first, append every unpaired song of the other
      otherwise                      -> local first, then remote; song metadata by the fixed total order (Section 4.8)
  apply deletions to songs:
      with tokens: remove the tokens in D; delete if none remain
      without tokens: delete if effective time added <= latest deletion time
```

An explicit clear is evidenced by an empty playlist together with a deletion record in the same snapshot whose time is later than the last sync and not later than the playlist's modification time. This evidence is required because an old client expresses a clear only as an empty playlist, while "clear, then rename" also advances the playlist time, so the two cases cannot be distinguished by time alone.

Merging $n_l$ and $n_r$ songs uses hash lookups and a union-find structure with path compression. The total cost is approximately proportional to $n_l+n_r$, and the memory requirement is linear as well.

#### Worked example: concurrent addition, removal and reordering

The figures below were derived from the rules above with a script; they are not measurements and can be verified by hand. At the checkpoint the playlist contains X, Y and Z, with times added 300, 200 and 100 and tokens A1, A2 and A3. All times are fictitious integers.

Device A, while offline, removes Y (time 1100, recording $D=\lbrace A2\rbrace$) and then adds W (time 1200, token A4). Device B, while offline, reorders the playlist to Z, X, Y (time 1300, times added rewritten to 1300, 1299 and 1298) and then adds V (time 1400, token B1).

A synchronises first; since the remote has not changed, A publishes directly. When B synchronises, both sides have changed, and B's modification time of 1400 is the newer one, so B's side takes precedence.

| Step | Playlist (time added) |
|---|---|
| B's songs first, then A's unpaired W | V(1400), Z(1300), X(1299), Y(1298), W(1200) |
| Y's token A2 is in $D$; no token remains | V, Z, X, W |
| Display order: time added, descending | V, Z, X, W |

A's removal and addition and B's reordering and addition are all preserved. Exchanging the order in which the two devices synchronise yields the same result, because the newer side is determined by modification time and not by which side is local.

For concurrent deletion and re-addition of a single song, suppose A deletes Y and records $\lbrace A2\rbrace$, while B deletes Y and adds it back, so that its token becomes B2. The merge yields $\lbrace B2\rbrace\setminus\lbrace A2\rbrace=\lbrace B2\rbrace$, and Y is retained. Had B not modified Y, the result would be $\lbrace A2\rbrace\setminus\lbrace A2\rbrace=\varnothing$, and Y would be deleted.

### 4.3 Order and song metadata

Playlists are displayed in descending order of `addedAt`, so reordering is implemented by rewriting the times added. After a drag operation, [`stampSongsForDisplayOrder`](../../modules/local/src/main/java/moe/ouom/neriplayer/data/local/playlist/editing/LocalPlaylistSongOrdering.kt) sets the time added of the song at position $i$ (counting from 0) to $t-i$, where $t$ is the time of the operation in milliseconds. The membership tokens are unchanged, so reordering does not affect membership.

This design requires no additional ordering structure but has two drawbacks. First, a single drag changes the time added of every song in the playlist, so at record level the entire playlist changes. #1041 reports about 4 KB for "move" in the same row as "like, remove and rename", without specifying whether a song or a playlist was moved or how long the list was; the upload caused by one drag in a long playlist therefore cannot be inferred from that figure. Second, when both sides reorder concurrently, only the side with the newer modification time takes effect. If A arranges the list as Z, X, Y (time 1100) and B as Y, Z, X (time 1400), the result is Y, Z, X, and A's ordering is lost. Sequence CRDTs described in the literature can preserve local moves from both sides; the project did not adopt one.

Songs in the old format are stored oldest first and have no reliable time added. The migration reverses the list and assigns decreasing times, anchored at the playlist's own modification time (or at the largest existing time added). The current time is not used as the anchor, since each device would then produce different migrated data, with times above all old deletion records. The implementation is in [`SyncPlaylistOrderPolicy.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/playlist/SyncPlaylistOrderPolicy.kt).

Song details set by the user (custom title, artist, cover and lyric offset) are decided for each song separately, before the membership merge. Dragging any playlist refreshes the modification time of all playlists, so a later playlist time does not show that the details of a particular song were edited. Earlier versions chose by playlist time and lost edits as follows. Two devices agree at time 100. A changes a song title at 200 and has not synchronised yet. B only drags a playlist at 300 and synchronises first. When A synchronises, the remote side is newer, and A's title is reverted.

Three fingerprints are now compared for each song: the local one, the remote one, and the one the checkpoint of this address recorded after the last sync.

- If only one side differs from the checkpoint, that side is adopted.
- If both sides differ, the side with the later playlist modification time is adopted. If the times are equal, a fixed order decides, so that all devices choose the same value: lyric offset, cover, title and artist are compared in turn. This is the order in which older versions compare whole songs when the times are equal, so mixing versions does not cause repeated uploads either.
- When two sync addresses are enabled, a local "edit" may merely have arrived from the other address. If the current value in the checkpoint and the local value have both occurred before and the playlist times are equal, there is no new edit, and the same fixed order decides. This prevents two values from replacing each other indefinitely through the two addresses.
- An upload may have taken effect although this side never received the answer; the checkpoint then still holds the old value. If the remote value is one that this side published and that has not been confirmed, it is taken as the value after the last sync: a local value that differs from it is a later edit by the user, and the local side is adopted. The playlist times are not compared here, because any device that has received the value and then drags a playlist makes the remote time later.
- If the checkpoint contains no such record (the first sync after the update), or if either side's entry was written by an old version, these comparisons are skipped and the rule in the next paragraph applies.

Both sides then hold the same details, and the result does not depend on the side chosen by the membership merge. The desktop application uses the same rule and the same fingerprint. Two exceptions remain when two addresses are enabled. If a device receives an old title from one address, then drags a playlist and synchronises with the other address, both sides count as edited, and the old title can prevail over the newer title that had already replaced it, because its playlist time is later. If a new title reached only one of the two addresses and the user then changes it back, the other address shows no sign of that change, and the restored title can be undone. In both cases all devices still end up equal and stop uploading. Avoiding this entirely would require a modification time for each song, which would change the archive format; the project did not adopt this. The implementation is in [`SyncSongDetails.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/song/SyncSongDetails.kt).

All other song metadata follows the side selected by the membership merge. If the members of only one side have changed while the other side has the newer modification time, members are taken from the former and metadata from the latter, so that "A added a song" does not erase "B chose another match for a different song". If the selected record has metadata version 1, an empty field denotes a deliberate clear by the user and is adopted unchanged; empty fields of older records are filled from the other side.

### 4.4 Playlist names and playlist deletion

Names are handled separately, because changes to the songs also advance the playlist's modification time, which would give a wrong answer to the question of which side renamed the playlist. [`SyncPlaylistNamePolicy.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/playlist/SyncPlaylistNamePolicy.kt) compares the hash of each side's name with the checkpoint. If only one side has changed, that side's name is adopted. If both sides have changed, or neither has changed but the names differ, no automatic choice is made: the local side continues to display the local name, the remote side retains the remote name, the songs are synchronised as usual, and a manual sync reports the first conflicting pair of names and the number of pending conflicts. Renaming the playlist again on either side resolves the conflict. The previous implementation reported the conflict but still overwrote the remote name; this was corrected in [#982](https://github.com/cwuom/NeriPlayer/pull/982).

Each sync address has its own checkpoint. When GitHub and WebDAV are both enabled, content received from one address therefore looks like a local edit at the other. If an edit from each of two devices once reached only one of the addresses, the two versions could overwrite each other through both addresses: every device published its own version to GitHub and then took the other version from WebDAV, so that each round uploaded and the process never ended. Reordering the member list had the same effect. When only the local side has changed, the merger treats the two versions as a loop only if both modification times match and this address has already replaced each version at that same modification time. The name that is larger by UTF-8 byte order is then chosen, and the members are merged by the rule of Section 4.2 for two unchanged sides, whose result does not depend on the side that performs the merge. This prevents earlier history from undoing a rename back to an old name when reordering playlists on another device brings the timestamps into agreement.

Playlist deletion is represented by a flag with a timestamp. If the deletion time is not earlier than the other side's modification time, the playlist remains deleted and its songs are removed. Otherwise the playlist is restored with the content of the side on which it was not deleted, after the song deletion records have been applied. Playlists carry no tokens comparable to those of songs, so this step depends on device clocks.

### 4.5 Playback statistics

#### Failure of plain summation

Suppose a song had accumulated 100 plays before shards were introduced, and both devices hold this record. The phone then plays the song 5 more times and the tablet 3 more times, so the true total is 108. The two snapshots record 105 and 103. Their sum, 208, counts the shared 100 plays twice. The operation is moreover not idempotent: the phone stores 208, merges it at the next sync with an old file that still records 103 and obtains 311, then 414, so the count grows without any playback. Taking the maximum gives 105, which is stable but omits the tablet's 3 plays.

A correct result requires knowing which part of each number originates from which device.

#### Rule

Each statistics record carries a legacy base $b$ and a set of shards. The key of a shard is (device ID, start of the counting epoch), and its value comprises that device's cumulative duration, count, and first and last play time within the epoch. Each device increments only its own shards, so of two copies with the same key one is necessarily older, and the larger copy is the newer one. The merge is

$$b = \max(b_l, b_r),\qquad n_k=\max(n_{l,k},\ n_{r,k}),\qquad N = \max\Big(b+\sum_k n_k,\ N_l,\ N_r\Big)$$

where $k$ ranges over all shard keys present on either side and $N_l$, $N_r$ are the totals stored in the two records. Durations are measured in milliseconds, and additions saturate at the integer maximum on overflow. The first play time is the smallest positive value and the last play time the largest. Display data such as the title are taken from the side with the more recent last play.

```text
mergeCounter(L, R):
  shards = group by (device, epoch), maximum within each group
  if shards is empty: N = max(N_l, N_r), b recorded as 0, return
  # if one side is a legacy record without shards, its total is its base
  b_x = (x has no shards and b_x == 0) ? N_x : b_x          # for x = L and R
  b = max(b_l, b_r)
  N = max(b + sum(shards), N_l, N_r)
```

#### Worked example

The following values are computed, not measured.

| Step | $b$ | Phone shard | Tablet shard | $N$ |
|---|---:|---:|---:|---:|
| Phone, local | 100 | 5 | none | 105 |
| Tablet, local | 100 | none | 3 | 103 |
| Merged | 100 | 5 | 3 | 108 |
| Merged again with the tablet's old file | 100 | 5 | 3 | 108 |
| Merged after 2 further plays on the phone | 100 | 7 | 3 | 110 |

The test `merge sharded counters sums independent device deltas once` asserts the same property with different numbers: a base of 10 with increments of 2 and 3 on the two sides yields 15, and a repeated merge still yields 15.

#### Known counting errors

Three cases produce incorrect counts. First, two legacy records without shards can only be combined by maximum, which may undercount. Second, the rule assumes that a device ID belongs to exactly one device. If the app data, including the device ID, is cloned to another device, both devices increment the same shard, and the maximum discards the smaller increment: with a base of 100 and increments of 5 and 3, the result is 105. Third, an old client discards unknown shard fields during decoding. If such a client reads a total of 105 (base 100 plus a shard of 5) and writes 105 back without shards, a new client interprets 105 as the base, adds its own shard of 5 and obtains 110. This case is derived from the code; no corresponding report has been received. The upgrade confirmation introduced with V5 (Section 6.5) pauses synchronisation and asks again when an older format is written to the remote, but it cannot correct counts that are already wrong.

#### Daily and hourly statistics

Daily records are merged in the same manner, separately for each date and song. The date is stored both as the instant of local midnight and as the local calendar date at that time, so the original date survives a change of time zone. [#719](https://github.com/cwuom/NeriPlayer/pull/719) added hourly durations keyed by (device, epoch, start of hour, local hour), which are likewise combined by maximum. Only the total per hour is synchronised; exact playback intervals remain on the device. Finally, the cumulative value is raised to at least the sum of the daily values, which repairs legacy data that contains only daily records.

Ten million statistics records cannot be held in memory at once. [`SyncDatasetMerger.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/dataset/SyncDatasetMerger.kt) therefore performs a paged merge over two files sorted by key, with at most 256 records and 1 MiB per page. Daily records are merged first, followed by cumulative records.

#### Clearing

If "clear statistics" merely set the numbers to 0, the next merge by maximum would restore the old values. A clear therefore records an instant $c$; the later of the two sides' instants is used, and the device begins a new counting epoch. Only shards whose epoch start and first play are both not earlier than $c$ are retained, the base is set to zero, and records whose last play precedes $c$ are discarded. A shard from an old epoch mixes plays from before and after the clear and cannot be split, so it is discarded entirely; plays that an offline device had not yet synchronised at the time of the clear are lost. The implementation is in [`SyncPlaybackClearPolicy.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/stats/SyncPlaybackClearPolicy.kt).

### 4.6 Lyrics and the ledger

The difficulty with lyrics lies in their uncertain origin. Early versions stored automatically matched lyrics and lyrics pasted by the user in the same field, and the latter cannot be recovered once deleted. The edit flag therefore has three values.

| Flag | Meaning | Handling |
|---|---|---|
| True | An edit confirmed by the user, or an old lyric retained conservatively | The full text is synchronised |
| False | An automatic cache, or a restoration of the original by the user | The text is not synchronised; with a revision above 0 the record takes part in the merge as a restoration |
| Null | Legacy data of unknown origin | If text is present, treated as an edit with revision 1 |

Each edit or restoration by the user sets the revision to $\max(\text{current time in ms},\ \text{highest known revision}+1)$. For example, if the local time is 1,000,000 and another device with a fast clock has written revision 1,200,000, the new revision is 1,200,001. Even when the local clock is behind, a change made after the user has seen the earlier edit is therefore guaranteed to prevail. When two devices edit concurrently while offline, the outcome is still decided by their clocks: if A's clock is 5 minutes fast, its edit at 10:00 prevails over B's edit at 10:03.

The merge selects the highest revision; among equal revisions a restoration prevails; if the tie persists, a fixed total order over the content decides. The selected version is written to a separate registry and then projected onto every occurrence of the song in playlists, favourites and history, since otherwise one song could display different lyrics in different lists.

Several legacy versions of unknown origin all carry revision 1, and nothing indicates which of them the user intends. The registry can hold only one. The others are moved to a device-local ledger, which does not participate in playback but allows recovery. The ledger maintenance rules are in [`SyncLyricCandidates.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/song/SyncLyricCandidates.kt) and are summarised below.

```text
compact(candidates, registry):
  seen = keys of registry entries that have revision 1 and actual lyric text
  scan the candidates: keep one if its key is not in seen, and add the key to seen
key = song identity + six lyric fields + lyric source + matched ID
when a registry entry is about to be replaced: if its revision is 1,
  write its full text back to the ledger in the same commit
```

The last step guarantees that every legacy text is stored in at least one place at every moment. The previous implementation also included the title, cover and timestamps in the key, so every change to these fields stored another copy; this was one of the causes of the V4 failure described in Section 5.3. The complete rules are documented in [LYRIC_SYNC.md](../../modules/sync/LYRIC_SYNC.md).

### 4.7 Other records

| Record | Winning side | Equal times | Lifetime of deletion records |
|---|---|---|---|
| Playlist songs | 4.2 | Without tokens: deletion prevails | With tokens: kept permanently; without tokens: cleared once the song is added again with a token |
| Playlists | Modification time | Deletion prevails | Kept as a playlist; cleared on restoration |
| Favourite online playlists | Newer modification time; songs united if not deleted | Deletion prevails; if neither is deleted, the side merged first | As above |
| Recent plays | Latest play of each song, compared by time, resume position and device ID | Deletion prevails | Cleared after a later play |
| Playlist open counts | Shard counters as in 4.5 | Decided by deletion tokens | Kept permanently |
| Bilibili skip ranges | Modification time | Not deleted prevails; if neither is deleted, union of the ranges | Kept as a rule; at most 2,000 rules including those not deleted |
| Dislike list | Update time | The list entry prevails | At most 2,000, up to 2,400 during a merge |

The tie rules are not uniform: playlists and favourites favour deletion, whereas skip ranges and the dislike list favour retention.

Deletion of playlist open counts differs from deletion of songs. Each statistics record notes which deletion tokens it has observed, and a candidate is retained only if it alone has observed all of them. If two candidates that had each observed half of the tokens were allowed to qualify jointly, a device that never observed deletion 1 and a device that never observed deletion 2 could together reconstruct a record that should have been removed.

When the dislike list exceeds its capacity, the oldest entries are evicted, and each eviction produces a deletion record whose time is one unit later. Without these records another device would immediately reintroduce the evicted entries.

### 4.8 Determinism

Suppose the two sides hold different metadata for the same song and nothing establishes an order between them. If each side preferred its local version, A would upload A's version, B would read it and upload B's version, and every sync would produce a commit. In the absence of ordering evidence the decision must therefore be a function of the content alone.

[`SyncPayloadOrder`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/song/SyncSongPayloadKey.kt) compares fields one by one in a fixed order. Previously released versions concatenated all fields into a single string of "length:content" segments and compared those strings. The current implementation compares the fields directly to avoid the concatenation, but it must reproduce the same order. One counter-intuitive consequence is that lengths are compared as decimal text, so length 10 sorts before length 9. The test `SyncPayloadOrderTest` generates 400 songs with a fixed seed and confirms for all 160,000 ordered pairs that both methods agree. Strings are compared by UTF-16 code units. The desktop client, implemented in Rust, reproduces this deliberately, because a comparison by UTF-8 bytes would invert the order between supplementary-plane characters and characters in the range U+E000 to U+FFFF.

The record encodings of the two clients are also byte-identical: fields equal to their default value are omitted, and optional text retains leading and trailing whitespace. Otherwise identical content with different bytes would be detected as a change and uploaded again.

### 4.9 Algebraic properties

Let the membership state be $(T, D)$, with the merge $\big((T_1\cup T_2)\setminus(D_1\cup D_2),\ D_1\cup D_2\big)$. Merging any number of states in any order yields $\big(\bigcup T_i\setminus\bigcup D_i,\ \bigcup D_i\big)$, because a token subtracted at an intermediate step is also subtracted at the end. The merge is therefore commutative, associative and idempotent. The argument rests on two premises: tokens are never reused, and $D$ is never pruned. If a single deletion record with tokens were discarded, an old offline device would reintroduce the corresponding song. In addition, all 27 states over three tokens were enumerated with a script, and all three properties held; this enumeration verifies the formula, not the program.

| Component | Commutative | Associative | Idempotent | Note |
|---|---|---|---|---|
| Membership with tokens | Yes | Yes | Yes | Provided the playlist itself is not deleted |
| Statistics shards, hourly durations | Yes | Yes | Yes | When both sides have shards |
| Total $N$ | Yes | Yes | Yes | As above; fails once legacy records without shards are involved |
| Lyric revisions | Yes | Yes | Yes | Maximum over a total order; identical lyric states count as equal |
| Clear instant, sets of deletion tokens | Yes | Yes | Yes | Maximum and union |
| Favourite online playlists | No | No | Yes | Counterexamples below |
| Playlist deletion and restoration | Yes | No | Yes | Counterexample below |
| Playlist order and song metadata | No | No | Yes | Depends on the checkpoint and modification times |
| Playlist names | No | No | Yes | Each side keeps its own name on a conflict |

Counterexample to associativity. A favourite playlist exists in three states: D is deleted (time 100), P is not deleted and contains song a (time 90), and Q is not deleted and contains song b (time 110).

- Merging D with P first: the deletion is newer, so the songs are removed. Merging the result with Q, which is newer and therefore restores the playlist, yields {b}.
- Merging P with Q first: the songs are united to {a, b} with time 110. Merging the result with D leaves the playlist undeleted and yields {a, b}.

Whether song a survives thus depends on the order of synchronisation. Deletion and restoration of local playlists exhibit the same problem, because the members are discarded upon deletion.

Counterexample to commutativity. Two undeleted favourites both have modification time 100 and are named u and v. On equal times the code selects the first argument, so $u\sqcup v$ yields u and $v\sqcup u$ yields v. Each device then displays its own name, and because change detection does not compare the names of favourites, no further upload occurs. The case requires both sides to modify the same favourite within the same millisecond, which is unlikely in practice.

This report does not claim convergence of the system as a whole. The following weaker statement holds: if the playlist itself has not been deleted and all songs carry tokens, then after all devices stop editing and each synchronises a few more times, the member sets and shard counts agree. Order and song metadata usually become uniform with the last published archive, but this has not been proved. Unresolved rename conflicts remain divergent.

### 4.10 Relation to CRDTs

| Component | Closest concept | Difference |
|---|---|---|
| Playlist members with tokens | OR-Set | Legacy data has no tokens and is handled by time; order is not part of the set and is decided by the side with the newer time |
| Statistics shards | G-Counter grouped by epoch | Carries a legacy base and takes the maximum with both legacy totals; clearing relies on timestamps |
| Lyrics, favourites, playlist metadata | LWW register | Times come from device clocks; some fields use union or maximum |
| Playlist renames | Multi-value register | The two values remain on their respective sides and the user decides |
| Deletion of playlist open counts | Observed remove | A single candidate must have observed every deletion |

## 5. Archive format

### 5.1 Format history

| Format | Content | Uploaded per publication | First appeared |
|---|---|---|---|
| Single JSON file | `backup.json`; on WebDAV `neriplayer-sync.json` | Whole state | 2026-01-08 and 2026-03-27 |
| Single compressed file | `backup.bin`: Base64(GZIP(Protobuf)); later `backup-raw.bin` without Base64 | Whole state | 2026-01-08; 2026-07-29 |
| V3, magic `NPSYNC03` | Manifest plus ZSTD blocks cut by content | Changed blocks and the manifest | Entered the main branch together with V4 in #475 |
| V4, magic `NPSYNC04` | Column-encoded records, separate pool of lyric bodies, three Merkle trees | Changed blocks, affected indexes and the manifest | 2026-10-03, #475 |
| V5, magic `NPSYNC05` | Base plus patch, append-only groups of bodies | Patch, new body groups and the manifest | 2026-12-20, #1041 |

Numbering begins at 3. The code defines no formats named V1 or V2; the upgrade logic groups all single-file formats as the legacy payload, with protocol number 0. The current program reads every format in the table but writes only V5. Single files are recognised by their leading bytes: `1F 8B` denotes GZIP, `{` denotes JSON, and any other content is decoded as Base64. An earlier Protobuf layout used a different field numbering, for which the decoder keeps a separate structure. The implementation is in [`SyncDataSerializer.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/codec/SyncDataSerializer.kt).

V3 cuts the record stream into blocks of 64 KiB to 1 MiB at content-defined positions. A rolling value is updated for each byte as $h\leftarrow 2h+G[x]$, where $G$ is a fixed table of 256 entries, and a block ends as soon as it is at least 64 KiB long and the low 18 bits of $h$ are zero. For data that behaves randomly, a cut point occurs on average 256 KiB after the minimum length; taking the 1 MiB cap into account, the expected block length is $64+256\thinspace(1-e^{-960/256})\approx 314$ KiB (calculated). When content is inserted in the middle of the stream, the subsequent cut points realign, so the hashes of later blocks are unchanged. With fixed-length blocks, a single insertion would alter every subsequent block.

### 5.2 Objects, Merkle trees and the manifest

Each data block is compressed and then named by the SHA-256 of the compressed content, for example `neriplayer-sync-v4-<hash>.zst`. V5 reuses V4's object format, which is why the file names still contain v4. Files with the same name have identical content, so uploads can be retried safely and unchanged blocks need not be transmitted again.

References to many blocks are collected in index blocks of at most 512 references each. Index blocks can themselves be indexed, up to a depth of 8 levels. The hash of the root is stored in the manifest, and verifying block by block from the root confirms that no part of the tree is missing or has been replaced.

The manifest is always named `neriplayer-sync-v3.manifest`. The name has been retained from V3 to V5, so an old client that supports V3 or V4 reads the new manifest, encounters an unknown magic and stops.

| Parameter | Value | Defined in |
|---|---|---|
| ZSTD level | 6 | [`SyncArchiveCodec.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/archive/SyncArchiveCodec.kt) |
| ZSTD window | $2^{22}$ bytes (4 MiB) | [`SyncArchiveV4Format.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/archive/v4/SyncArchiveV4Format.kt) |
| Uncompressed block limit | 4 MiB (1 MiB in V3) | [`SyncArchiveModels.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/archive/SyncArchiveModels.kt) |
| Uncompressed index limit | 128 KiB | As above |
| Uploaded object limit | 2 MiB; incompressible blocks are split further | As above |
| Manifest | 1 MiB uncompressed, 2 MiB as a file | As above |
| Parallel downloads | 4 objects | [Sync module notes](../../modules/sync/README.md) |
| Local object cache | 256 MiB | [`SyncArchiveModels.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/archive/SyncArchiveModels.kt) |

According to the module notes, compression level 6 replaced the earlier level 19 to reduce local compression time; cached objects written at level 19 are still reused after their raw-content hash has been verified. The ZSTD window equals the uncompressed block limit of 4 MiB.

### 5.3 Capacity failure of V4

For a user-reported library of about 2,900 songs and 930 lyrics, the archive was smaller than 2 MB, yet synchronisation failed with the report that retained data exceeded the safe capacity. When reading, V4 applied a 32 MiB limit to the expanded size. Each body is stored once in the archive, but the reader restored it into every record that referenced it and charged the device's own ledger of legacy lyrics against the same allowance.

The path to 32 MiB can be estimated as follows. The backup is known to contain about 10 MB of distinct text and 1,225 distinct lyrics. Assuming that nearly all of this text consists of lyrics, the mean size of a lyric is about 8.2 KB. The ledger's 2,248 entries then occupy about 18.4 MB and the registry's 924 entries about 7.5 MB, together about 25.9 MB. Of the limit of 33.55 MB (32 MiB), only about 7.7 MB remain, sufficient for about 940 further full copies. Every lyric referenced from a playlist, favourite or history entry requires another copy, so the limit is easily exceeded. This estimate is extrapolated from averages and is not a memory measurement.

Of the 2,248 ledger entries, only 374 were distinct lyrics not stored elsewhere. The remainder were copies of the same text, stored again whenever a title, cover or timestamp changed. Because the ledger only grew, a library could stop synchronising abruptly at some point, and the app could no longer read back an archive written by the same version.

### 5.4 Upload volume of V4 per change

V4's columnar encoding places a large number of records into one block, and each block carries its own dictionary and character table. A change to any record in a block causes the whole block to be re-encoded and its hash to change. A block boundary is placed once at least 1 MiB of raw data has accumulated, at the next record whose CRC32 has its low 10 bits equal to zero, an event that occurs on average once per 1,024 records. The upload volume is therefore determined by the number of blocks touched and not by the size of the change.

The measurements are consistent with this explanation. For the library in question, V4 uploaded 1,881 KB initially, 544 KB after 1 song was played and 540 KB after 10 songs were played. A playback modifies the history, the cumulative statistics, the daily statistics and the log, which are located in different parts of the stream. 1 play and 10 plays touch approximately the same set of blocks, and both cost about 29% of the archive. Liking or moving a song touches only the block that contains the playlist, about 295 KB or 16%.

Lyrics are more expensive. The body pool was sorted by hash and then grouped, with one character table per group and at most 4 MiB and 4,096 bodies per group. The hash of a new lyric falls into an effectively random group, which is then re-encoded in full, and the body references in the records change as well. Adding 1 lyric uploaded 1,663 KB, or 88%. No per-object breakdown was recorded for this case; the explanation is inferred from the encoding rules.

### 5.5 V5 manifest and byte layout

The manifest file consists of a fixed 44-byte header followed by ZSTD-compressed data.

```text
offset  length  content
0       8       "NPSYNC05"
8       4       uncompressed length, big-endian
12      32      SHA-256 of the compressed data
44      rest    ZSTD(Protobuf manifest)

manifest {
  1 protocol = 5      2 schema = 1
  3 header            # a SyncData with most lists emptied, see Section 3.1
  4 main {
      1 base   { 1 stream  2 records  3 rawBytes  4 rawHash }
      2 patch  stream
      3 records  4 rawBytes  5 rawHash        # result after applying the patch
  }
  5 legacy            # legacy lyric source, same structure as base
  6 pool { 1 stream  2 bodies  3 bodyBytes }
  7 publicationId     # WebDAV only, random for each publication
}
stream { 1 root  2 rawBytes  3 chunks }
ref    { 1 hash  2 rawHash  3 rawBytes  4 compressedBytes  5 index }
```

Everything outside `header` is a record stream. A record stream is a sequence of frames, each consisting of a 1-byte type number, a 4-byte big-endian length and a Protobuf message; a single record may be at most 64 MiB. Patches and hashes operate on this uncompressed record stream, so the record order is part of the format. Statistics are emitted sorted by key; `SyncArchiveStatisticsOrderTest` shuffles 100,000 statistics records, regenerates the archive and asserts that the data objects are identical.

Before the record stream is cut into blocks, it passes through a reversible columnar encoding: values of the same field are stored together, text is placed in a sorted dictionary, and increasing numbers are stored as differences. A block holds at most 2 MiB, 32,768 rows and 262,144 fields, with nesting up to 8 levels. The encoding affects only the size and not the semantics; decoding must reproduce the record stream byte for byte.

### 5.6 Base and patch

#### Operations

A patch describes how the current record stream is obtained from the base record stream, in units of whole records. It begins with the 8-byte magic `NPPTCH01`, followed by a sequence of operations. Each operation is a variable-length integer $4n+k$ with 7 bits per byte, least significant group first.

| $k$ | Operation | Meaning |
|---:|---|---|
| 0 | Copy | Copy the next $n$ records from the base |
| 1 | Skip | Discard the next $n$ records of the base |
| 2 | Add | $n$ complete frames follow |

A patch is always computed against the base; patches of patches do not occur. The cost of reading is therefore bounded, at the expense of re-uploading the content of the previous patch with every publication.

#### Generation

```text
write(base, next, maxBytes):
  loop:
    b = next record of base, t = next record of next
    both exhausted            -> write the pending copy count, success
    b and t are byte-identical -> copy count +1, advance both
    otherwise:
      fill a look-ahead window on both sides (4,096 records or 4 MiB, whichever first)
      find a common record in the windows that minimises skipped + added
      none found -> skipped and added are the two whole windows
      write skip and add, then advance
    as soon as maxBytes is exceeded: fail, the caller rewrites the base
```

The search uses a hash table, and records that occur repeatedly within a window are queued in order of occurrence. A large change without any common record only increases the number of bytes written and never produces an incorrect result. Each resynchronisation scans at most one window, so the worst-case time is proportional to the number of changed regions multiplied by 4,096, and the memory is bounded by two windows independently of library size. The patch is not guaranteed to be minimal: a record moved over a long distance is encoded as one skip and one addition.

Restoration processes the operations in sequence and requires that every count be positive, that the base be consumed exactly and that no bytes remain in the patch. Finally, the record count, the total size and the SHA-256 are verified.

#### Worked example

The following values are calculated from the format, not measured. The base contains 2,900 records with 205 bytes per frame (a 5-byte header and 200 bytes of content), 594,500 bytes in total. One new record is inserted at the front, and the former record 1,501 is modified.

| Operation | Encoding | Bytes |
|---|---|---:|
| Magic | `NPPTCH01` | 8 |
| Add 1 | `06` plus one frame | 206 |
| Copy 1,500 | `F0 2E` | 2 |
| Skip 1 | `05` | 1 |
| Add 1 | `06` plus one frame | 206 |
| Copy 1,399 | `DC 2B` | 2 |

The patch comprises 425 bytes, about 0.07% of the uncompressed record stream. Each upload additionally includes the manifest.

#### Base rewrite threshold

Let the compressed base occupy $B$ bytes, let each edit enlarge the patch by about $c$ bytes, and let the base be rewritten once the patch reaches the limit $P$. One cycle then comprises $n=P/c$ edits, uploading the base once and patches of sizes $c,2c,\dots,nc$. The average upload per edit is approximately

$$U(P)=\frac{B+c\thinspace n(n+1)/2}{n}\approx\frac{cB}{P}+\frac{P}{2}$$

The first term is the amortised cost of the base, which decreases as $P$ grows; the second is the cost of repeatedly uploading the patch, which increases with $P$. Setting the derivative to zero gives $P^\ast=\sqrt{2cB}$. The code in [`SyncArchiveV5Remote.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/archive/v5/SyncArchiveV5Remote.kt) uses

$$P=\min\Big(B,\ \max\big(8\ \text{KiB},\ \sqrt{2\ \text{KiB}\cdot B}\big)\Big)$$

The code designates 2 KiB as the typical edit size, and its comment describes the limit as the geometric mean of the two quantities. According to the derivation above, this value is the optimum for edits of 1 KiB; for edits of 2 KiB the optimum would be larger by a factor of $\sqrt2$. The cost curve is flat near its minimum, so the difference is small for edits between 1 and 2 KiB, but it grows for substantially larger edits. The table below evaluates the exact expression with $n$ taken as the integer part of $P/c$.

| Growth per edit $c$, with $B$ = 550 KiB | Average upload at the actual limit of 33.2 KiB | Average upload at the optimal limit |
|---:|---:|---:|
| 0.5 KiB | 25.1 KiB | 23.7 KiB |
| 1 KiB | 33.7 KiB | 33.7 KiB |
| 2 KiB | 51.4 KiB | 47.9 KiB |
| 4 KiB | 86.8 KiB | 68.4 KiB |
| 16 KiB | 299.0 KiB | 140.8 KiB |

These are model values that exclude the manifest and new lyrics and assume that each edit touches different records. Repeated edits of the same record do not enlarge the patch, so the actual figure may be lower. The table also shows that the long-term average lies well above the few KB per single change reported in Section 8.1, because the patch grows steadily and the base is rewritten periodically.

The limit depends on the size of the base as follows. The floor of 8 KiB prevents small libraries from rewriting the base too frequently; for a base below 8 KiB the limit equals the base itself.

| Compressed base | 64 KiB | 200 KiB | 550 KiB | 2 MiB | 10 MiB |
|---|---:|---:|---:|---:|---:|
| Patch limit | 11.3 KiB | 20.0 KiB | 33.2 KiB | 64.0 KiB | 143.1 KiB |
| Share of the base | 17.7% | 10.0% | 6.0% | 3.1% | 1.4% |

#### Publication decision

```text
next = the encoded current record stream, h = its SHA-256
h == hash of the previous result  -> refer to the old base and old patch as they are
h == hash of the base             -> old base + empty patch
if the locally retained base is intact:
    generate the patch, give up as soon as it exceeds 16P before compression
    at most P after compression   -> old base + new patch
otherwise                         -> next becomes the new base + empty patch
```

The second case covers a change that has been undone, for which the patch vanishes. The factor 16 serves only as an early termination criterion. The code comment states that compression typically reduces records to between one third and one fifth of their size, so a raw patch exceeding 16 times the limit need not be compressed for the comparison. The retained base is updated by every successful read, so a newly installed device can write a patch immediately after its first read.

### 5.7 Pool of lyric bodies

Lyric fields in records are replaced by references. Null and empty text remain unchanged; `#` followed by the 64 hexadecimal digits of a SHA-256 refers to the pool; and a body larger than 1 MiB is stored inline in the record, prefixed with `=`. References in the legacy lyric source point into the same pool.

Bodies are stored in groups of at most 1 MiB and 4,096 bodies, with one data object per group. The code gives the rationale for 1 MiB: in the worst case the encoding is slightly more than twice the size of the text, which still fits into a 4 MiB block. New bodies are written to new groups, and existing groups are referenced unchanged, which accounts for the reduction of "add 1 lyric" from 1,663 KB to 6 KB.

```text
build(old groups, live = bodies still referenced, new bodies):
  bytes used by live * 2 >= total bytes of the group -> keep the group;
      otherwise its live bodies are written again as if new
  if unused bytes in kept groups push the total over capacity -> rewrite the most wasteful groups first
  tail = total bytes to write, modulo 1 MiB                   # the last group, not yet full
  look at kept groups from small to large:
      group > 2 * tail or tail + group > 1 MiB -> stop
      add the group's live bodies to those to write, tail grows accordingly
  write the bodies into new groups of at most 1 MiB and 4,096 bodies
```

The final merging step prevents repeated single-lyric edits from accumulating thousands of small groups. A new 4 KB lyric absorbs only groups of up to 8 KB, and larger groups can be absorbed only after the tail has grown, so the number of times a given body is rewritten grows approximately logarithmically with the total volume. The algorithm and its parameters are in [`SyncLyricPool.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/archive/v5/SyncLyricPool.kt). After reading, songs that reference the same body share a single string instance, so memory holds one copy.

The legacy lyric source (the candidates of unknown origin from V4 and earlier) is never rewritten after publication, and each device imports it only once, identified by its hash.

### 5.8 Reading and integrity checks

```text
load(manifest):
  check magic, length, SHA-256, protocol number and schema; fail if unknown
  pool declares more bytes than the capacity -> fail before downloading any body
  if the locally retained base matches in length and SHA-256: do not download the base
  download the trees of base, patch, legacy source and pool (4 in parallel overall):
      per block: check compressed size and hash -> decompress -> check raw size and hash
      check depth, number of leaves and the declared total bytes
  decode the base; apply the patch; check record count, bytes and SHA-256
  resolve body references; missing, duplicate or wrong size -> fail
  only after everything succeeded: retain the new base and pass the result to the merge
```

The sizes declared in the manifest must also be plausible; otherwise a file of a few KB could claim to expand to hundreds of GB. The following relations are therefore checked before memory is allocated. The raw patch may not exceed $10(r_b+r+1)+s$ bytes, where $r_b$ and $r$ are the record counts of the base and of the result and $s$ is the size of the result in bytes. The size of the result may not exceed the sum of the base and patch sizes. These checks target damaged files. As stated in Section 1.3, a party with write access to the remote can construct a valid archive, and hashes do not authenticate the author.

`SyncArchiveV5RepositoryTest` uses 300 songs and 450 bodies to verify the round trip, reuse of objects, an empty patch after an undo, the base rewrite after damage to the locally retained base, and rejection on excess capacity and on corruption. `SyncRecordPatchTest` applies one insertion, one deletion and one modification to 20,000 records and asserts that the patch is smaller than 64 bytes (the test records are very short); it also generates 200 random edit sequences with a fixed seed and compares the restored streams byte by byte. Neither test examines the long-term archive size when two devices alternately publish to the same archive.

### 5.9 Capacity

V5 accounts for two kinds of memory separately: resident metadata, such as playlists, favourites, history and the lyric registry, and distinct lyric bodies. Each is subject to the limit

$$M=\min\big(128\ \text{MiB},\ \max(48\ \text{MiB},\ H/4)\big)$$

where $H$ is the maximum heap of the process. $M$ equals 48 MiB for $H$ = 160 MiB, 64 MiB for $H$ = 256 MiB, and 128 MiB for $H$ of 512 MiB or more. The object limit is 1,048,576. Playback statistics are processed in pages and are not counted. In addition, the total size of bodies expanded by reference may not exceed $4M$, because the local database still stores a full copy for each song, and a single body referenced by tens of thousands of songs would otherwise exhaust the disk. The legacy source and the pool are each limited to 256 MiB, and the pool to 524,288 bodies.

When a limit is exceeded, the sync is aborted with an explanation; nothing is truncated or partially applied. Because the limit depends on the heap, a device with a large heap can write an archive that a device with a small heap cannot read. V4 archives are still read with the limits of 32 MiB and 131,072 objects, but the local ledger is no longer charged against them, so archives that previously could not be read can now be read and upgraded.

## 6. Safe publication

### 6.1 GitHub

A sync first reads the repository metadata to determine the default branch, then the branch to obtain the commit ID and root tree, then the manifest at that commit, and finally the complete root tree. The last two reads are pinned to the same commit, so a concurrent push by another device does not affect their consistency. A locally cached block is not downloaded if its Git object hash matches the entry in the tree.

| Path | Condition | Procedure |
|---|---|---|
| Fast | At most 64 files added and deleted in total, raw content at most 3 MiB, request body at most 4 MiB | One `createCommitOnBranch` with `expectedHeadOid` |
| Staged | Otherwise | Upload blobs, build trees in batches of at most 1,000 entries, create a commit, and finally `updateRefs` with `beforeOid` and without force |

In both paths the commit point is the update of the branch head. Blobs uploaded before that point are not referenced by any branch and are invisible to readers. The new manifest, the new objects and the deletion of unused old objects are contained in the same commit, so the archive at any single commit is complete. Deletion affects only the tree; old content remains in the history, and the repository size grows monotonically.

If the connection fails after the fast request has been sent, the client cannot determine whether the request succeeded. It must not fall back to the staged path, which could produce two commits. The program reports a failure, and the next sync reads the actual branch head; if the earlier request did succeed, the merge result equals the remote and nothing is uploaded. The code describes the limits of 64 files, 3 MiB and 4 MiB as the client's budget for the fast path; larger archives always use the staged path. The implementation is in [`GitHubArchiveCommit.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/api/sync/github/GitHubArchiveCommit.kt) and [`GitHubRepositorySyncTransport.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/api/sync/github/GitHubRepositorySyncTransport.kt).

### 6.2 WebDAV

```text
fetch():
  try to obtain an exclusive directory lock (Depth: infinity, at most 300 s)
  read the manifest, note its ETag and content fingerprint; read and check every referenced object
  release the lock                            # no lock is held during the merge
upload(next, seen):
  obtain a lock again
  no lock, and the manifest has no ETag usable with If-Match -> refuse, nothing uploaded yet
  re-read the manifest; fingerprint or ETag differs from seen -> conflict
  on first creation, also re-read the old single-file backup and confirm it is unchanged
  PUT each new object with If-None-Match: *
      412 -> an object of that name exists, read it back and compare
  on first creation, check the old backup again
  PUT the manifest, with If-Match if an ETag is usable, with If-None-Match: * on first creation
                                              # this is the commit point
  check that all objects referenced by the new manifest exist; clean up expired ones; release the lock
```

Reading and uploading each acquire a separate lock, and no lock is held during the merge between them. Other devices are thus not blocked while the client computes, and changes made in the interval are detected when the upload re-reads the manifest.

| Server capability | Procedure |
|---|---|
| Exclusive directory lock of at most 300 s | Separate locks for reading and uploading; updates are possible even when the ETag is missing or weak |
| No such lock, but an ETag usable with `If-Match` | Conditional write, merged again on 412; read back and verified after writing; old objects are not cleaned up |
| Neither | Updates to an existing manifest are refused; first creation remains possible |

Some services return ETags without quotation marks. Such values violate the HTTP syntax but are recognised by the issuing server, so the program returns them unchanged and leaves the comparison to the server, which makes services such as Nutstore usable. Reads request uncompressed transfer, because proxies such as nginx convert a strong ETag into a weak one when they compress a response. Both measures originate in user reports handled in [#524](https://github.com/cwuom/NeriPlayer/pull/524).

A lock lasts at most 300 s. Before uploading, the client reserves the 60 s budget of one request plus a 5 s margin and renews the lock if less time remains. If the server grants an unlimited or longer lock, the program releases it immediately and proceeds as if no lock were available, since otherwise the directory would remain unwritable for a long period if the operating system terminated the app. The implementation is in [`WebDavArchiveLease.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/api/sync/webdav/WebDavArchiveLease.kt).

### 6.3 Crash-point analysis

The table considers a WebDAV upload and assumes a power or network failure at each of the following points.

| Interrupted at | Remote state | Seen by other devices | Next sync on this device |
|---|---|---|---|
| Before any object is uploaded | Unchanged | Old archive | Reads and merges again |
| After some objects are uploaded | Additional unreferenced objects | Old archive, complete | Objects with identical content are reused |
| After all objects, before the manifest | As above | Old archive, complete | As above |
| Manifest request sent, no response received | New or old | One of the two, provided the server replaces files atomically; see below | Reads the manifest back; if it was written, the merge finds no difference |
| Manifest written, lock not released | New archive | New archive; writers wait for the lock to expire | The lock expires at its deadline at the latest |
| Manifest written, not applied locally | New archive | New archive | The checkpoint has not advanced; merges again, and tokens and shards do not take effect twice |
| Partly applied locally | New archive | New archive | As above; merging the already applied part again changes nothing |

Whether an unanswered PUT can leave a partial manifest depends on whether the server replaces files atomically, which the protocol does not guarantee. The program detects a truncated manifest through the length and SHA-256 in its header and refuses to read it. In that case the remote has no usable manifest and requires manual intervention; local data is unaffected.

Because the checkpoint advances last, an interruption at any step causes only repeated work. The GitHub case is simpler, since the server updates the branch head atomically.

If releasing the lock returns 408, a 5xx status or a network error, the upload itself has already completed. The program acquires a lock once more, verifies the manifest and all referenced objects and then reports success without uploading again.

### 6.4 Garbage collection of old objects

WebDAV keeps no history, so unused objects would occupy space indefinitely. They cannot be deleted immediately, because another device may have just read the old manifest and may still be downloading the objects it references. [`WebDavArchiveGcJournal.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/remote/WebDavArchiveGcJournal.kt) requires that the local device has observed an object as unreferenced for 7 consecutive days before deleting it. Elapsed time is measured as the smaller of the increments of the wall clock and of the time since boot. If the two differ by more than 5 minutes, if the clock moves backwards, or after a reboot, the measurement restarts, so that advancing the system clock cannot trigger an early deletion.

Deletion takes place only while a time-limited lock is held and only for objects with a strong ETag, at most 32 objects per batch and at most 1,024 tracked candidates. Before each batch the manifest is rewritten with a new `publicationId`, so that other writes based on the previous manifest fail because its ETag has changed. Services without locks are never cleaned up, and old objects accumulate there. A reader that resumes after more than 7 days with an old manifest encounters missing blocks and reports an error; a fresh read resolves this, and incomplete data is never applied.

### 6.5 Upgrading from older formats

Older app versions cannot read V5. If one device upgrades first and rewrites the remote, the remaining devices can no longer synchronise. A more serious case arises when an old version still writes the single-file format: it does not recognise the manifest, and the two copies of the data diverge. The app has no means of determining which devices exist and which versions they run, so it must rely on confirmation by the user.

```text
for each sync address:
  first start after updating the app: ask for every existing address before reading the remote
  a legacy payload, V3 or V4 is read:
      challenge = (hash of the address, hash of the remote content, source version -> 5)
      the stored approval equals challenge exactly -> continue
      otherwise store challenge, pause syncing, show the dialog
  user confirms that all devices are updated -> read challenge back from disk, store it as approval, sync now
  the address is observed to use V5 -> clear the approval and the prompt
```

The approval is bound to the content hash. If a forgotten old device writes again after the confirmation, the remote content changes, the approval becomes void and the dialog reappears. Before approval nothing is merged or uploaded. The program can detect only that an older format has been written again; it cannot detect an old device that has never come online. The implementation is in [`SyncProtocolUpgradeRepository.kt`](../../modules/local/src/main/java/moe/ouom/neriplayer/data/sync/host/SyncProtocolUpgradeRepository.kt).

### 6.6 Credentials and privacy

The GitHub token and the WebDAV user name and passphrase are stored in AndroidX EncryptedSharedPreferences, with AES-256-SIV for key names and AES-256-GCM for values; the master key is held in the key storage of the Android system. If decryption fails, synchronisation stops; the store is neither wiped nor replaced by plain text.

The archive itself is not end-to-end encrypted. Anyone with read access to the repository or directory can decode the playlists, play history, hourly listening durations and lyrics. The archive also contains the random device ID and a device name of the form "manufacturer model". Repositories created by the app are private by default; if the user specifies a public repository, this content becomes public. WebDAV addresses may use HTTP so that a NAS on the local network can be reached; the passphrase and data are then transmitted in plain text, and the settings screen displays a warning and requires confirmation.

### 6.7 Memory limits when restoring a backup

Local backups are JSON documents in which the same lyric recurs in playlists, history, the registry and the ledger. The previous implementation limited memory according to the raw JSON size and therefore treated a 64 MB file as requiring about 480 MB of free heap, although the file contained only about 10 MB of distinct text.

In the current implementation equal strings share one instance while reading, the text limit counts only distinct text, and the number of objects is limited separately. With $h$ bytes of heap available when reading begins, the text limit is $h/3$ and the object limit $h/2048$, capped at 1,048,576. Playback statistics are read record by record, each limited to 10 MiB and 65,536 objects. Songs are written to the database in small batches. If a limit is exceeded, the restore stops before any data is modified and reports insufficient memory. The implementation is in [`BackupManager.kt`](../../modules/local/src/main/java/moe/ouom/neriplayer/data/backup/BackupManager.kt).

## 7. Verification setup

The verification comprises the following elements.

- Unit tests cover merging, encoding, capacity limits, retries and publication conflicts. GitHub and WebDAV requests are executed against simulated HTTP services.
- [#495](https://github.com/cwuom/NeriPlayer/pull/495) additionally ran real WebDAV server software on the loopback interface of a macOS computer, 9 tests in total, for V4.
- Android and desktop each read fixed samples written by the other client, including an archive with a patch; `SyncArchiveV5InteropTest` asserts that reading the desktop sample and publishing it unchanged uploads no object.
- "Upload" denotes the bytes of archive objects and manifest, excluding HTTP headers and the Base64 expansion of GitHub requests (about one third). The V5 comparison uses one user-reported library that is not public.
- Durations were measured on one development Mac. The number of repetitions is not recorded, and the durations are not representative of a phone.

The tests most directly related to merging are listed below.

| Test | Asserts | Not covered |
|---|---|---|
| [`SyncSessionTest`](../../modules/sync/src/test/java/moe/ouom/neriplayer/data/sync/runtime/SyncSessionTest.kt) | Re-reading and re-merging after a conflict; late uploads of offline additions are preserved; replays upload nothing; clears, renames and edits during an upload | Three or more devices; randomly generated operation sequences |
| [`SyncPlaylistSongMergePolicyTest`](../../modules/sync/src/test/java/moe/ouom/neriplayer/data/sync/merge/song/SyncPlaylistSongMergePolicyTest.kt), [`SyncPlaylistDeletionPolicyTest`](../../modules/sync/src/test/java/moe/ouom/neriplayer/data/sync/merge/playlist/SyncPlaylistDeletionPolicyTest.kt) | Combinations of tokens, identity changes, legacy data and deletions | Associativity |
| [`SyncPlaybackStatsMergePolicyTest`](../../modules/sync/src/test/java/moe/ouom/neriplayer/data/sync/merge/stats/SyncPlaybackStatsMergePolicyTest.kt) | Shard merging, invariance under repeated merges, clearing, legacy data | Cloned device IDs |
| [`WebDavArchiveGcJournalTest`](../../modules/sync/src/test/java/moe/ouom/neriplayer/data/sync/remote/WebDavArchiveGcJournalTest.kt) | Observation period, clock anomalies and renewed references | Real services |

Randomised data is used only in the tests of patches, the V4 format, the V5 repository and record ordering. The repository contains no test that randomly interleaves operations of several devices and checks convergence.

## 8. Results

### 8.1 Upload per change (#1041, same library)

| Change | V4 | V5 |
|---|---:|---:|
| First upload | 1,881 KB | 1,914 KB |
| Play 1 song | 544 KB | Less than 1 KB |
| Play 10 songs | 540 KB | 4 KB |
| Like, move, remove or rename | About 295 KB | 4 KB |
| Edit 1 lyric | 849 KB | 5 KB |
| Add 1 lyric | 1,663 KB | 6 KB |

The first upload increased by about 1.8%. For the other changes the upload decreased to about one hundredth of the V4 value or less. After reading, the memory retained in addition to the local data decreased from about 10 MiB to about 2 MiB, and the publication time on a development Mac from about 290 ms to about 65 ms. After ledger compaction, all 1,225 distinct lyrics of the library are retained, and the ledger shrank from 2,248 entries to 374.

These figures describe single changes to one library. The PR does not state whether each change started from a freshly written base; if so, they represent the case of the shortest patch. The model in Section 5.6 predicts a long-term average of tens of KiB, still far below the hundreds of KB of V4, but this prediction has not been measured.

### 8.2 Tests at scale

| Test | Result | Version |
|---|---|---|
| Synthetic library of 5,000 songs, full sync | Completed within a 160 MB heap | V5 |
| 20,000 songs with 40,000 distinct lyrics | Completed within a 384 MB heap | V5 |
| 10 million playback statistics records, full archive round trip | Succeeded; archive of 25,400,264 bytes | V4 |
| 1 million playlist members | Rejected by design at the limit of 131,072 objects | V4 |

The two V5 figures are taken from the description of #1041. The two V4 tests exercise only the archive layer and do not represent the complete app flow. The 10 million records average about 2.5 bytes each because the synthetic data is highly regular, so this figure cannot be used to estimate real archive sizes.

Compared with the earlier GZIP format, V4 reduced one sample from 1,546,630 to 617,979 bytes (a reduction of 60.04%), and 305 legacy lyric candidates survived the round trip unchanged. This result is based on a single sample.

### 8.3 Requests and service compatibility

| Scenario | Requests | Simulated time |
|---|---:|---:|
| GitHub, 1,000 songs, local cache complete, no change | 4 reads | 1.677 s |
| As above, one change | 4 reads plus 1 commit | 2.123 s |

These results are from [#516](https://github.com/cwuom/NeriPlayer/pull/516), with a fixed latency of 400 ms per request, for V4. In the five-request case the latencies alone amount to 2.0 s, and the remaining 0.12 s or so consists of local computation and overhead such as loopback traffic. V5 uses the same read and commit paths, and the module notes state the same request counts, but the timing has not been repeated for V5. A first download adds one request per object. Requests on WebDAV were not measured; they comprise at least two lock and release pairs, manifest reads, one directory listing and the individual PUT requests.

All 9 tests against real servers passed on locally deployed WsgiDAV 4.3.5, rclone 1.75.1 and Apache 2.4.67 with mod_dav (#495, V4). The tests revealed that rclone reports success even for writes with a false precondition, which is the reason the program re-reads the manifest even while it holds a lock. #524 ran 6 regression tests against a simulated Nutstore service; all failed before the fix and passed after it. No real Nutstore account was used.

### 8.4 Restoring a backup

| Maximum heap | Before | After |
|---:|---|---|
| 64 MB | Not run | Restored twice in succession; a third run in the same process was refused for insufficient memory |
| 80, 96, 128 MB | Not run | Restored three times in succession |
| 160 MB | Refused | Restored three times in succession |
| 256, 512, 640 MB | Refused | Not run |

The material is the 64 MB backup of the same user, containing 2,905 songs, 1,525 history entries, 924 lyric registry entries and 374 ledger entries, all of which were read back with matching counts. The test ran on a desktop JVM with a database test double that discards the written rows. It therefore reflects only the app's own memory use, excludes SQLite, and does not represent the Android runtime.

## 9. Negative results and abandoned approaches

| Approach | Original motivation | Observed problem | Current design |
|---|---|---|---|
| Limiting capacity by expanded size | Prevent malicious or damaged archives from exhausting memory | An archive under 2 MB exceeded the 32 MiB limit; V4 could not read its own output | Separate limits for distinct content and for the expanded total |
| Large columnar blocks as the unit of change | High compression; content-defined cutting was expected to enable reuse | Playing one song re-uploaded 544 KB, 29% | Encoding unchanged, wrapped in base plus patch |
| Deduplicating the ledger by complete record | Different metadata might indicate a different origin | Only 374 of 2,248 entries were useful | Deduplicated by lyric content, source and matched ID |
| Lossy lyric compression | Omitting non-Bilibili lyrics of unknown origin saves considerable space | Some may contain the user's own edits and cannot be distinguished | Retired since V4 |
| Unconditional WebDAV writes without an ETag | [#524](https://github.com/cwuom/NeriPlayer/pull/524) aimed to support more services by checking the fingerprint, writing, then reading back | A window between check and write allows two devices to overwrite each other, and reading back does not detect every case | Updates refused |
| Relying on conditional requests alone | HTTP already defines the semantics | rclone ignores condition headers, and writes with false preconditions succeed | Locks, conditions and re-reading combined |
| Downloading every object each time to prove completeness | A successful upload does not prove correct content | The whole archive was downloaded again even without changes | ETags of objects that were read back are recorded and later compared through one directory listing |
| Distinguishing additions from deletions by modification time only | Everything before the checkpoint should already have been observed | A song uploaded late was lost on both devices ([#981](https://github.com/cwuom/NeriPlayer/pull/981)) | Also checks whether the remote version has been observed before |
| Uploading after warning about a rename conflict | The user would see the warning and act on it | The remote name was already overwritten and the pending state lost ([#982](https://github.com/cwuom/NeriPlayer/pull/982)) | Each side keeps its name until the next rename |

The failure addressed by #981 is illustrated by the following sequence. B adds song y offline at time 40 without synchronising. A begins reading at time 50 and finishes at 100. B then uploads, and A adds z at time 110. When A synchronises again, y is older than the checkpoint, so the previous rule concluded that y had already been observed and was absent locally, treated it as deleted and propagated the shortened playlist to B. `SyncSessionTest` asserts, with y added at time 40 and at time 60, that all three songs are retained on both sides.

## 10. Limitations and threats to validity

- As of 2026-12-21, V5 has not been tested on a phone, an emulator, the real GitHub service or a real WebDAV service, as stated in both #1041 and the desktop [#162](https://github.com/cwuom/NeriPlayer-Desktop/pull/162). The simulated services embody the author's interpretation of the protocols, and deviations of real services from that interpretation are precisely what led to #495 and #524.
- There is no formal proof and no test that randomly interleaves operations of several devices. The counterexamples in Section 4.9 show that the system as a whole does not converge to a unique result; these conclusions are based on code reading and manual derivation.
- Clock skew affects lyrics, playlist metadata, favourites, playlist deletion and reordering. A device whose clock is one day fast causes every reordering of the same playlist by other devices to lose for one day. Only lyric revisions have a catch-up mechanism.
- When both sides reorder a playlist concurrently, only one side's order is retained.
- When a deleted playlist is restored on another device, members that existed only on the deleting side are lost.
- Cloning the app data including the device ID to a new device leads to duplicated tokens and undercounted statistics.
- Deletion records with tokens and deletion records of playlist usage statistics accumulate permanently. No clean-up exists, because the system cannot know which devices have not yet observed them. Their size after years of use has not been measured.
- Capacity depends on the heap, so a phone with a small heap may refuse an archive written by a device with a larger one. The desktop client reads at most 2,097,152 statistics records, whereas Android imposes no total limit.
- If the user confirms the upgrade although some devices still run older versions, those devices cannot synchronise until they are updated.
- The upload comparison is based on one library and cannot be generalised to other users. No data from long-term continuous use exist.
- The archive is neither end-to-end encrypted nor signed (Section 6.6). The GitHub history retains content that has been deleted in the app.

## 11. Reproducibility

The code of both clients, the format notes and the tests are public. The user-reported library and backup contain personal data and are not public, so the figures in Sections 8.1 and 8.4 cannot be reproduced by third parties. No public script exists for the two V5 scale figures in Section 8.2. The tests with 10 million statistics records and 1 million playlist members can be run with the second command below. At `24621b0b3` they still call the V4 writing functions and assert protocol number 4, so they can confirm the V4 results but provide no evidence about V5.

```bash
./gradlew :sync:testDebugUnitTest
./gradlew :sync:testDebugUnitTest --tests '*SyncArchiveScaleTest' -DrunSyncScale=true
```

The local WebDAV compatibility tests require self-hosted servers and environment variables; the procedure is described in the [sync module notes](../../modules/sync/README.md). The worked examples in Sections 4 and 5 can be recomputed from the rules and formulas given in this report.

A reimplementation in another project requires at minimum the assignment of non-repeating tokens (Section 3.3), the merge rules for members and shards (Sections 4.2 and 4.5), the total order (Section 4.8), the publication order with the manifest written last (Section 6.2), and the commit order with the checkpoint advanced last (Section 4.1). Patches, the body pool and the columnar encoding affect only traffic and memory. Interoperation with existing archives additionally requires the byte formats in Sections 5.5 to 5.7 and the details of the columnar encoding. For the latter, [`SyncArchiveCompactRecords.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/archive/compact/SyncArchiveCompactRecords.kt) is authoritative; this report does not describe it completely.

## 12. Timeline

| Date | Event |
|---|---|
| 2026-01-08 | GitHub sync of playlists and history |
| 2026-03-27 | TheSmallHanCat submits WebDAV sync, merged with #85 on 04-02 |
| 2026-07-12 | Playback statistics partitioned into per-device shards |
| 2026-07-14 | Playlist membership switched to causal tokens and observed removal |
| 2026-08-14 | [#350](https://github.com/cwuom/NeriPlayer/pull/350): deletions of playlist usage records are synchronised |
| 2026-10-03 | [#475](https://github.com/cwuom/NeriPlayer/pull/475): V4 chunked archive |
| 2026-10-05 | [#495](https://github.com/cwuom/NeriPlayer/pull/495): WebDAV lock compatibility, for issue [#492](https://github.com/cwuom/NeriPlayer/issues/492) |
| 2026-10-12 | [#516](https://github.com/cwuom/NeriPlayer/pull/516): fewer requests |
| 2026-10-14 | [#524](https://github.com/cwuom/NeriPlayer/pull/524): compatibility with services without locks, for issue [#520](https://github.com/cwuom/NeriPlayer/issues/520) and others |
| 2026-11-25 | [#719](https://github.com/cwuom/NeriPlayer/pull/719): hourly statistics synchronised per device |
| 2026-12-18 | [#981](https://github.com/cwuom/NeriPlayer/pull/981), [#982](https://github.com/cwuom/NeriPlayer/pull/982): offline additions and renames are preserved |
| 2026-12-20 | [#1041](https://github.com/cwuom/NeriPlayer/pull/1041) and desktop [#162](https://github.com/cwuom/NeriPlayer-Desktop/pull/162): V5 archive |
| 2026-12-20 | V5 released in `NeriPlayer-3a1efb048.12210310` (Android) and `NeriPlayer-26.12.28931` (desktop) |

## References

1. M. Shapiro, N. Preguiça, C. Baquero, M. Zawirski. [Conflict-free Replicated Data Types](https://doi.org/10.1007/978-3-642-24550-3_29). SSS 2011, pp. 386–400.
2. M. Shapiro, N. Preguiça, C. Baquero, M. Zawirski. [A comprehensive study of Convergent and Commutative Replicated Data Types](https://inria.hal.science/inria-00555588). INRIA RR-7506, 2011.
3. R. Fielding, M. Nottingham, J. Reschke. [RFC 9110: HTTP Semantics](https://www.rfc-editor.org/rfc/rfc9110). 2022. Conditional requests: Sections 13.1.1 and 13.1.2.
4. L. Dusseault. [RFC 4918: HTTP Extensions for WebDAV](https://www.rfc-editor.org/rfc/rfc4918). 2007. Locks: Sections 6, 7 and 9.10.
5. Y. Collet, M. Kucherawy. [RFC 8878: Zstandard Compression and the application/zstd Media Type](https://www.rfc-editor.org/rfc/rfc8878). 2021.
6. GitHub. [GraphQL API: Commits, `createCommitOnBranch`](https://docs.github.com/en/graphql/reference/commits). Consulted 2026-12.
7. GitHub. [GraphQL API: Git, `updateRefs`](https://docs.github.com/en/graphql/reference/git). Consulted 2026-12.
