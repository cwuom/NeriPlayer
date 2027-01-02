# Dislike list / 「不喜欢」名单

> Issues: [#868](https://github.com/cwuom/NeriPlayer/issues/868), [#1308](https://github.com/cwuom/NeriPlayer/issues/1308)
> This note covers the data contract, the blocking rule, when skips are counted, expiry, sync and backup. Read it before changing this path.

## 1. Scope

The Heartbeat dislike list grows from a list of song keys into entries that carry a rule, with a management page, sync and backup.

- Entries are songs (`SONG`) or artists (`ARTIST`); identity is `(key, kind)`.
- Rules: block forever, or block for a while — by skips (1–10), by days (1–90), or both. With both on, whichever runs out first lifts the block.
- Default behaviour is unchanged: **new marks and entries migrated from older versions are blocked forever**. Users can change the default for new marks on the management page.
- Limits: 1000 songs and 200 artists, each trimmed oldest-first by mark time.
- The list works in three places: Heartbeat refill, radio refill (Private Radio, Local Radio and radios of mod sources) and moving through the play queue. Heartbeat always follows it. The other two follow the playback setting "Skip disliked songs when playing" (`dislike_list_in_playback_enabled`, on by default), see section 6.

## 2. Data contract

| Field | Meaning | Notes |
| --- | --- | --- |
| `key` | Identity text | Songs use `HeartbeatSongIdentity.identityKey()` (e.g. `netease:186016`); artists see section 4 |
| `kind` | `SONG` / `ARTIST` | Part of the identity |
| `permanent` | Blocked forever | Exclusive with skips and days |
| `suppressCount` | Skip limit | null means no skip limit |
| `suppressUsed` | Skips so far | Set to limit + 1 the first time the song is let through, so the notice shows once |
| `blockUntilMs` | Block end | Absolute timestamp |
| `createdAtMs` | Mark time | Sorting and trimming; migrated entries carry a small sequence number and show "Marked in an earlier version" |
| `updatedAtMs` | Last rule change | Decides the winner when merging; counting skips does not touch it |
| `title` / `subtitle` | Name, artist | Written when marking and synced; older entries are filled in from NetEase song details on the page |
| `coverUrl` | Cover | Local only, not synced |
| `exhaustedAtMs` | When the skips ran out | Local only; drives cleanup 2 days after expiry |

Storage (DataStore `disliked_songs`): `disliked_v2` holds entries, `disliked_deletions_v1` holds tombstones, `disliked_default_policy_v1` holds the default rule. Every v2 write also writes the song keys that are still blocking into `disliked_v1`, so the list keeps working after a downgrade.

Older versions read only the first 500 songs in `disliked_v1`. After an upgrade, `reconcileLegacyDislikes()` uses the mirror write time to reconstruct that set. It records deletions only for songs in that set that are still active and missing from the mirror. Songs added in the older version become permanent entries. If the mirror is missing or unreadable, v2 wins.

## 3. Blocking rule

All three places share one decision: `dislikeRulesOf()` turns entries into rules with the permanent ones first, `DislikeRuleIndex` indexes them by `(key, kind)`, and `DislikeScreening` lets a song through or holds it back and remembers which entries to count or announce.

`DislikeEntry.isBlockingAt(nowMs)` and `DislikeBlockingRule.isBlockingAt(nowMs)` in `playback/logic` must agree:

```
permanent                 → blocked
skip limit and end date   → skips < limit and now < end
skip limit only           → skips < limit
end date only             → now < end
none of the three         → blocked (treated as forever, same as older versions)
```

## 4. Artist identity

The `playback-queue` domain may only reference `SongItem`, so artist keys come from `SongItem.dislikeArtistKeys()`:

- With a NetEase artist id: `netease-artist:<id>`, plus `artist:<lowercase name>`.
- Older data without ids: `artist` is split on `/`, one `artist:<lowercase name>` per artist.
- The old joined key `artistIdentityKey()` is appended for entries written while the PR was in review.

Restored queues, the play history and synced playlists only keep the artist names, not the ids. When such a NetEase song meets an entry stored by id, the entry's `title` (the artist name at the time of marking) is compared instead, otherwise blocking an artist would stop working after a restart. The menu on the player page does the same, so the mark is shown and can be taken back. Artists with the same name cannot be told apart then. Several artists are joined by a slash with spaces, so a name like AC/DC is kept whole and never matches an artist called DC. Songs that still have their ids are only compared by id and name key.

A candidate matches when any of its artists matches. "Don't like this artist" on a duet asks which artist to mark, so blocking one artist never blocks the other's songs.

## 5. When Heartbeat counts skips (batch refill only)

Production only calls `selectBatch`. One refill counts as one skip, and a discarded prefetch counts as none:

1. `OfficialHeartbeatSource.selectBatch` only decides and never writes: entries blocking by skips go to `rejected`, entries whose skips just ran out and have not been announced go to `released`; both are kept as pending for the anchor song.
2. `PlaybackHeartbeat.applyHeartbeatBatch` calls `onBatchAccepted` after the session, anchor and listen-together checks pass. Discarded results never call it.
3. `onBatchAccepted` writes back in one transaction: `rejected` entries get one more skip (and `exhaustedAtMs` when they run out); `released` entries whose song actually entered the queue are set to limit + 1 and show the "skipped N times, playing it this time" notice.

Forever and date-only entries are never counted. `rejected` and `released` carry the revision seen at decision time, so a rule changed mid-refill is never charged for the old result. A batch left empty by the list is flagged `filteredByDislikes` and does not count towards the official source's circuit breaker. When a whole page is filtered out, paging continues (still capped by `MAX_BATCH_ROUNDS`).

The next batch comes when three or fewer recommendations can still play; those that will be skipped do not count. This is checked when the song changes and as soon as the list blocks more songs, because playback would otherwise stop when nothing else follows. Nothing is refilled after a cold start until playback begins.

## 6. Radio and the play queue

The entry point is `PlaybackDislikes`, installed at startup by `installPlaybackDislikes()`. It merges the list and the switch into one set of rules kept in memory, so changing songs never reads the disk. With the switch off the set is empty.

**Radio refill** (`RoamingStation`, shared by Private Radio, Local Radio and mod radios)

- Fetched songs are first compared with what already played, then screened. A blocked song does not enter the queue and is not remembered as played, so it can come back once it is allowed again.
- Every song is screened with the list as it is when the song arrives, so a change made while waiting for the network counts.
- A refill makes at most `ROAMING_MAX_FETCH_ROUNDS` requests, and a batch emptied by the list adds none. When two requests in a row, without what already played, bring the same blocked songs it stops asking, because some mods always answer with the same batch. The order does not matter.
- If everything is blocked at the start, the user is told so. If it happens while playing, the next attempt waits for the next song, or for one of the songs it just blocked to be allowed again; on the last song the user is told as well. When a request fails, for example offline, nobody knows what it would have brought, so anything that is allowed again is tried at once.
- Only songs that will play count as "left in the queue", so disliking upcoming songs fetches more right away.

- Songs a mod adds at the end of the queue (`queue.ending`) are screened the same way. One last song counts one skip per entry at most, and the mod is asked again only when one of those songs is allowed again, no matter which of its answers brought it. See `EmptiedAnswers`.

**Play queue**

- Songs are only skipped. The queue and the playlist stay as they are, and a song plays again in the same queue once its temporary block ends.
- When a block by days ends, the list itself does not change, so `PlaybackDislikes` waits for that moment and works everything out again.
- Everything that works out the "next song" passes `queueSkipsIn(queue)` to `PlayerQueueNavigationOwner`: the end of a song, next and previous, moving on after a failure, the reshuffle of repeat all, prefetching, queueing on a cast device, swiping the cover, the player background and what mods are told is next. It also decides what plays after the current song was removed (songs passed there are counted too), and when to stop after a mod refused every song that could play. A new caller has to do the same, or the song prepared in advance and the song that plays will differ.
- `playAllStartIndex()` picks the first song of "Play all" and "Shuffle" and avoids the list as well.
- A song the user taps always plays. Disliking the current song does not interrupt it, and repeat one is not affected.
- When only skipped songs are left, that is the end of the queue: playback stops unless it repeats, and the "end of list" sleep timer stops there too.
- If the whole queue is on the list, nothing is skipped, because only the user can have chosen it.
- Queues in Listen Together and in local rooms belong to everyone, so one person's list does not apply. A radio started in a room still screens what it fetches with the list of the person who started it: those are recommendations for that account, not yet part of the shared queue.
- Every frame of a cover drag asks whether there is a song on that side, so one queue is checked only once per list.

**Counting** follows the same rule as Heartbeat: one refill or one move forward counts at most one skip per entry. Discarded refills, refills that could not be added to the queue, moving back and prefetching count nothing. Reaching the end with only blocked songs left counts the ones right behind it as well, otherwise the last song of a list would never use up its skips. Stopping at the end of the list because of the sleep timer, or because a mod refused every song that could play, is reaching the end too. The songs that "Play all" passes at the start are counted when the list really takes over, because the user can still cancel the volume warning; if the chosen song then fails to load they stay counted, the same as when moving forward. The first song let through after the skips run out is announced once, also when the user goes back to it. When the set of blocked songs changes (`onBlockingChanged`), the prefetched and queued next song is worked out again.

## 7. Expiry and cleanup

- Expired means no longer blocking. The page splits entries into four disjoint groups: Forever / By skips / Timed / Expired; entries with both limits are grouped under By skips.
- Cleanup: 2 days after expiry (`DISLIKE_PURGE_GRACE_MS`), `purgeExpired()` removes the entry and writes a tombstone when the page opens.
- Changing the rule starts a new revision: skips reset, `exhaustedAtMs` is cleared, `updatedAtMs` moves forward.

## 8. Deletions and tombstones

Every deletion path writes a tombstone; missing one brings entries back after a sync:

1. Remove from multi-select, from the detail sheet, and unmarking from the player
2. `clear()`
3. Trimming over the limit (same rule when marking locally and when merging)
4. Cleanup 2 days after expiry

## 9. Sync

- `SyncData` adds proto fields 20 `dislikeEntries` and 21 `dislikeDeletions`; `SyncDislikeEntry` appends `title` and `subtitle`. The archive schema is not bumped, following #719: older clients ignore both sections and drop them when writing back; newer clients restore them from the local list.
- `SyncDislikeMergePolicy.mergeSections` is the only merge entry point, shared by the cloud merge and the local apply:
  - Tombstones keep the latest per `(key, kind)`; entries older than their tombstone are dropped.
  - The newest revision wins; ties are broken by a fixed total order, so `merge(a, b)` equals `merge(b, a)`.
  - `suppressUsed` takes the max only among copies of the **same revision with the same rule**, so re-marking or changing the rule never inherits old skips.
  - Evicted entries leave tombstones. The merge prioritizes tombstones needed by either input and can temporarily retain up to 2,400 when the usual 2,000 would miss deletions. Each device keeps at most 2,000 after applying the result.
- Local list changes and backup restores schedule a sync after the write succeeds, subject to the GitHub and WebDAV auto-sync settings. Changing only the default template or applying a remote merge does not trigger another sync.
- The local apply keeps this device's `coverUrl`, and `exhaustedAtMs` of the same revision.

## 10. Backup

- `BackupData` adds `dislikeEntries` / `dislikeDeletions`; the version stays 2.3 and older clients skip unknown fields.
- Records are parsed one by one; nulls, non-objects, blank keys and unknown kinds are dropped while reading, so import never fails halfway after writing other data.
- Import merges through the same `applySyncedEntries` as sync, and the import summary lists the number of entries.

## 11. UI

- Entry: Settings → Playback → Heartbeat card → "Disliked list", with the item count on the right. The switch "Skip disliked songs when playing" is right below it.
- The page is laid out directly in the settings detail `LazyColumn`; every row is its own lazy item, with no nested scrolling.
- Overview card: Songs / Artists segments, the number blocked right now, a status bar, a legend that doubles as the status filter, and the default for new marks.
- The detail, default and batch sheets share one editor; the detail sheet only writes on Save, so a stray tap never resets the skip count.
- Colours and controls follow the UI style through `DislikeStatus.colors()`: Material takes error / primary / tertiary from the current scheme (dynamic colour included) with M3 segmented buttons and filter chips; Clean uses fixed red, indigo and orange with a custom sliding segmented control.
- Long press starts multi-select with a floating action bar; Back leaves multi-select first.
- Opening the page fills in missing NetEase song names and covers, 50 per batch, stopping at the first failed batch and cancelling when the page closes.

## 12. Verification

- Unit tests: blocking rule, templates, migration, codec, merge determinism and per-revision skips, trimming tombstones, wire compatibility, skip timing (discarded prefetches are not counted, the release notice shows once), paging, radio screening, queue navigation and cast queueing, dirty backup records, page grouping, counts and sorting.
- Quality gates: `function_length`, `domain_dependency_budget`, `god_objects`, `maintainability_score`, and each module's `verifyCrap`.
