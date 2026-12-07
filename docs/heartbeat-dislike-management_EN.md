# Heartbeat dislike list management / 心动模式「不喜欢」名单管理

> Status: in sync with the `feat/heartbeat-dislike-management` branch implementation (2026-12-08)
> Issue: [#868](https://github.com/cwuom/NeriPlayer/issues/868)
> This document records the data contract, matching rules, expiry and purge rules, and the sync/backup boundaries of the dislike list, so maintainers and AI agents can check them before touching this chain.

## 1. Scope

The heartbeat mode (NetEase daily recommendation) dislike list moves from a plain list of song keys to structured entries carrying policies, and gains a management screen plus sync and backup export.

- Entry kinds: song `SONG` and artist `ARTIST`, identified by the `(key, kind)` pair.
- Each entry supports a combination of: skip limit (1–10), date block (1–60 days), permanent block.
- Skip limit and date block can coexist; hitting either one lifts the block. Permanent block is mutually exclusive with both.
- Per-kind capacity: 1000 songs and 200 artists, trimmed independently by `createdAtMs`.

## 2. Data contract

| Field | Meaning | Notes |
| --- | --- | --- |
| `key` | Entry identity text | `netease:<id>` for songs, `artistIdentityKey()` result for artists |
| `kind` | `SONG` / `ARTIST` | Together with `key` forms the unique identity |
| `suppressCount` | Skip limit | null follows the global default |
| `suppressUsed` | Used skips | Incremented every time a blocked song is released |
| `blockUntilMs` | Date block deadline | Absolute timestamp, no date-string arithmetic |
| `permanent` | Permanent block | Exclusive with skip limit and date block |
| `createdAtMs` | Mark time | Oldest-first eviction uses this |
| `updatedAtMs` | Policy edit time | Decides which policy fields win during sync merge |
| `exhaustedAtMs` | Exhaustion time | Local only, drives auto purge after N days; **not synced** |

Storage keys: `disliked_v2` holds entries, `disliked_deletions_v1` holds deletion tombstones; `disliked_v1` is migrated losslessly to the v2 shape on first read.

Boundaries:

- `updatedAtMs` decides policy fields only; `suppressUsed` independently takes the larger value of both sides. Neither overwrites the other.
- `exhaustedAtMs` is computed per device and stays out of the sync payload, so clock skew cannot overwrite it back and forth.
- Clock rollback briefly revives expired entries (still protected by tombstones from sync revival); clock advance expires healthy entries early. This trade-off is accepted: the list is small and the worst outcome is a few extra recommendations or a two-day delay in purging.

## 3. Matching

Matching is a pure function shared by the selection path and the UI, so the two cannot drift apart.

- `DislikeEntry.isBlockingAt(nowMs, defaultSuppressCount)` is the single exit point.
- `effectiveSuppressCount` centralises "entry limit or global default"; call sites do not each null-check.
- Matching order: look up the entry by `(key, kind)` exactly, then evaluate `isBlockingAt`.
- An exhausted skip limit expires the entry and releases the song; the release path still records one `suppressUsed`.

## 4. Expiry and purge

Expiry (any one condition, permanent entries never expire):

```
expired = !permanent && (
            suppressUsed >= effectiveSuppressCount
            or blockUntilMs != null && nowMs >= blockUntilMs
          )
```

- Five filters: `All` (excludes expired) / `Permanent` / `Suppress` / `Date` / `Expired`.
- Manual purge: multi-select inside the expired filter, remove from list, second confirmation. No one-tap clear-all.
- Auto purge: entries expired for 2 days are removed whenever the secondary screen is entered.

## 5. Deletions and tombstones

Every delete path below must write a tombstone. Missing one produces a "revives after sync" defect:

1. Multi-select "remove from list"
2. Detail sheet "remove from list" and un-marking from the now-playing menu (toggle cancel branch)
3. `clear()`
4. Capacity eviction (the evicted entry gets a tombstone as `toggle` persists)
5. Auto purge after 2 days of expiry

Deletes match by `(key, kind)`. Matching by `key` alone removes the other kind that shares the same text and writes two tombstones, so both devices lose it after sync.

## 6. Sync

- `SyncData` adds proto numbers 20 `dislikeEntries` and 21 `dislikeDeletions`; numbers 1–19 stay untouched. Old clients ignore 20/21, new clients default them to empty lists when absent.
- Merge rules:
  - Present on one side only: merged in.
  - Same `(key, kind)`, different policy: the newer `updatedAtMs` wins.
  - Tombstone later than the entry's `updatedAtMs`: delete, no revival.
  - `suppressUsed` takes the larger value.
  - Drop versions behind a tombstone *before* picking the newer entry. Reversing the order merges the deleted entry's `suppressUsed` into the re-marked entry and exhausts the new policy immediately.
- A failed read of the dislike snapshot must abort the current sync round. Swallowing the failure into "empty list" leaves the round with incomplete local state and no way to diagnose it.

## 7. Backup

- `BackupData` adds `dislikeEntries` / `dislikeDeletions`; the version stays 2.3 so old clients keep reading, relying on unknown-field skipping.
- Import merges instead of replacing wholesale: local entries missing from the backup survive.
- A backup containing only dislike data and no playlists is importable.
- Both collections count toward the backup read memory budget so oversized backups cannot exhaust the heap.

## 8. UI composition

- Entry point: settings → playback section; the heartbeat description card becomes a clickable row leading to the secondary screen.
- Row layout mirrors `PlaylistModernSongRow`; search reuses `SearchTextMatcher.filterAndRank`, sorting reuses `LocalPlaylistSortPolicy`.
- The secondary screen's inner list runs inside the outer settings `LazyColumn`, so it needs a bounded height (`heightIn`); otherwise it receives an infinite height constraint and crashes during measurement.
- While the screen is alive, expiry state is recomputed once per minute so a date block expiring mid-session shows up immediately.
- Search text is held by the ViewModel, so returning to the screen does not restore a stale query.

## 9. Verification

- Unit tests cover: entry policies and migration, codec round-trip, match policy, merge policy (including tombstones and counter pollution), wire compatibility (new write / old read, old write / new read), backup field round-trip and import merge, and `(key, kind)` exact deletion.
- Quality gates: `function_length`, `domain_dependency_budget`, `god_objects`, `module_graph`, `reflection_budget`, `maintainability_score`.
- Line-limit fixes always extract functions, composables, or data items; existing code is never compressed to fit.

## 10. Known follow-ups

Out of scope for the current branch implementation; they land in separate commits:

- Entry metadata (name / artist / cover) via the same local cache mechanism as ordinary playlists, reusing `PlatformPlaylistCacheRoomStore` and the batch `getSongDetail`, without inventing new sync fields.
- Global default policy becoming a three-row template.
- Multi-select bulk policy edit.