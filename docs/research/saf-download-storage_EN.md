[English](./saf-download-storage_EN.md) | [中文](./saf-download-storage.md)

# Managing a Music Library through Android's Storage Access Framework: Downloading, Adding Songs, Scanning and Folder Migration

> **Summary**　An Android app without all-files access can manage a folder chosen by the user through the Storage Access Framework (SAF). Every operation is a cross-process call, there are no transactions and no "replace or delete only if unchanged", and a provider may change file names. This article describes how NeriPlayer handles four parts of managing a library on that interface: downloading, adding songs to the library, scanning for existing songs, and migrating to a new folder. The goal is that the process may be killed at any time without losing finished work where possible, and without deleting or overwriting a file it cannot prove to be its own; Section 6.8 states where SAF prevents this from being achieved completely. Downloads continue from a checkpoint and are published only after validation. Adding a song updates only that song. A scan lists each folder once and skips metadata that has not changed. A migration verifies every target and records it in a journal before it deletes sources. On the internal storage of one phone, the background scan of 1,000 songs (4,500 files) takes 0.7 to 1.9 s, against an estimated 28 s for the first approach. Migration went from 11 min 50 s in the previous version to 3 min 18 s, and after a kill during source deletion it finished 58 s after reopening the app. Downloading has no comparison under equal conditions, and adding a single song was not timed separately. SD cards, third-party providers and other phones were not tested.

| Item | Content |
|---|---|
| Document version | 1.1, 2026-12-22 |
| Code described | [#1072](https://github.com/cwuom/NeriPlayer/pull/1072), commit `08368a6a2`, merged into master as `0128315ea` on 2026-12-22. The transfer part in Section 4 is the same as in master `4acc033cb`; that PR does not change it |
| First implementation | SAF download folder: 2026-03-24, commit [`7cfc2c9a8`](https://github.com/cwuom/NeriPlayer/commit/7cfc2c9a8); folder migration: same commit; background job and recovery after interruption: 2026-09-25, [#396](https://github.com/cwuom/NeriPlayer/pull/396); resumable downloads: 2026-07-03, commit [`721c228fc`](https://github.com/cwuom/NeriPlayer/commit/721c228fc) |
| Main code | [`modules/download/logic`](../../modules/download/logic/) (rules) and [`modules/download/runtime`](../../modules/download/runtime/) (execution, storage, migration) |
| Author | cwuom |

## What problems this solves, and how far

NeriPlayer is an Android music player. This article covers four tasks: **downloading** a song; **adding** a finished download, or music already on the phone, to the library; **scanning** the folder to check the library against it; and **migrating** existing downloads when the download folder changes. In a folder chosen by the user, the app can read and write files only through Android's Storage Access Framework (SAF), which means talking to another process. In our tests most single-file operations took a few to a few tens of milliseconds, and listing a large folder could take seconds. One call is not noticeable, but several thousand files turn it into tens of seconds or even hours. The four are therefore improved in the same way: ask once instead of several times, do not repeat what has not changed, run independent work at the same time, and continue after an interruption.

![The first approach, the previous version, this version and the time for each of the four](./images/saf/overview.en.svg)

| | What the user ran into | How it works now | Effect | Details |
|---|---|---|---|---|
| Downloading | A lost connection or a kill means starting over; one slow connection holds back the whole song; an unfinished file may pass for a song | Resumes, fetches slices in parallel, publishes only after validation | No like-for-like timing | 4, 5.2 |
| Adding a song | Every finished download scanned the whole library, slower with every song | Updates only this song | About 42 s at first for the name checks and one scan (estimate); not timed separately now | 5.11, 5.12, 8.6 |
| Scanning | A long wait before songs appear; the list occasionally turns empty | Shows the last known library first, lists each folder once, skips unchanged metadata | At first about 28 s for listing and reading attributes alone (estimate); 0.7 to 1.9 s for a complete scan in the previous version (measured) | 5.10, 8.6 |
| Migrating to a new folder | More than ten minutes for 1,000 songs; may not finish after a kill | Parallel commits, metadata written once, continues from a journal | Over 2 hours (estimate) → 11 min 50 s → 3 min 18 s (measured) | 6, 8.1, 8.7 |

Three versions are compared. The **first approach** is the project's first version with a user-chosen folder (`7cfc2c9a8`, 2026-03-24). It used `DocumentFile` from AndroidX, which is straightforward but costs one cross-process call per question. Its times are **estimates** from the single operations measured in Section 3; it was not run. The **previous version** is `24621b0b3`, which had already been optimized several times. **This version** is [#1072](https://github.com/cwuom/NeriPlayer/pull/1072). The main improvements to downloading, adding songs and scanning were already in the previous version. #1072 mainly changes migration and the commit lock shared by all writes.

### Downloading

**The problem.** When the connection broke or the system reclaimed the app, everything downloaded so far was lost. Downloading from YouTube Music over a single connection is sometimes slow: in one log from before the change, 3.2 MB took 47.6 s, about 67 KB per second. That log alone does not show why. The first approach copied the finished file to the user's folder directly under its final name, so a kill half-way left an incomplete "song".

**How it was improved.**

1. **Resuming.** Downloaded data is synchronized to storage at intervals, and checkpoints are saved. Before continuing, the app confirms that the remote file is still the same one and otherwise starts again, so audio from two versions is never joined (Section 4.4).
2. **Parallel slices.** YouTube Music audio whose address carries version and length information is cut into 512 KiB slices fetched with up to 4 concurrent requests. A slice that clearly lags is requested a second time if a slot is free, and the first successful response counts (Section 4.4).
3. **Several songs at once, but none twice.** Six songs transfer at once by default, eight at most. Only one task may run for a song, and writes from an outdated task are rejected (Sections 4.2 and 4.3).
4. **Validate, then publish.** Files stay in app-private storage until the transfer checks pass, and are then committed to the user's folder. After the audio has received its final name, it is checked once more together with its related files. The song enters the library only after that check passes and completion is recorded (Sections 4.6 and 5.2).

**How far it got.** A direct transfer synchronizes every 1 MiB or 0.5 s. Parallel slices are synchronized in order, with at most about 4 MiB of slices waiting for their turn. Where a download continues after a kill also depends on the saved checkpoint and on the check of the remote file; if that check fails, it starts again. Total download time depends on the network and the server. We made no comparison under equal conditions, so no speed-up is given.

### Adding a song

**The problem.** With the first approach, every finished download invalidated the cache and scanned the whole library again. With 1,000 songs in the library, looking up existing names for the audio and metadata files alone took about 14 s, and listing the folder about 28 s, about 42 s together (estimates, Section 8.6; scan requests can be merged, so not every song necessarily paid for all of it). The more songs, the slower each addition.

**How it was improved.**

1. **Update only this song.** Once its files are written and verified, the song is added directly to the in-memory folder snapshot and to the library, and the screen updates without listing the folder again (Section 5.11).
2. **Write only what changed.** The database receives only changed rows, and changes within 1.2 seconds are merged. The fast index in the folder has 32 shards, of which only the one holding this song is rewritten.
3. **Look up names in a cache.** Remembered names are used first; a write normally accepts names listed within the last 60 seconds. The folder is listed again only if they are older or incomplete.
4. **For music already on the phone, show first and read tags later.** The list is first built from file names and media library records. With more than 256 songs, the slower tag parsing is left to the preview. Later automatic refreshes read only new and changed files (Section 5.12).

**How far it got.** With a complete folder snapshot, adding a song no longer triggers a full folder scan. One may still happen if the snapshot is missing, when a batch download starts, or after a failed index write (Section 5.11). The update of memory and database was not timed separately, and importing local music was not measured.

### Scanning

**The problem.** A scan answers which songs are in the folder now. The first approach asked for the name, type, size and modification time of each file separately. A library of 1,000 songs has 4,500 files, which means about 18,000 cross-process queries and an estimated 28 s, with no songs on screen meanwhile. The system also occasionally returns an incomplete or even empty listing. Taking it at face value makes the whole library disappear from the screen.

**How it was improved.**

1. **Show first, scan later.** When the app starts, the list is filled from the library saved last time. The scan runs in the background and replaces it when done (Section 5.10).
2. **Ask once.** The root, cover and lyrics folders are listed once each, and one query returns the attributes of all files in a folder. In the common layout, 3 listing queries replace about 18,000.
3. **Skip what has not changed.** If a metadata file has the same identifier, size and modification time, the earlier parsing result is reused. Only new or changed files are opened, 4 in parallel.
4. **Merge duplicate scans.** Requests to refresh the library share the scan that is already running.
5. **Do not trust a bad result.** An incomplete listing keeps the previous library, a sudden empty one must be confirmed, and a result is discarded if a download, deletion or edit happened during the scan.

**How far it got.** For 1,000 songs in the previous version, the background scan after starting the app took 0.7 to 1.9 s (4 starts). When the folder is chosen for the first time, all metadata has to be read: the scan took 4.6 s, plus 1.15 s of preliminary checks (one run).

![Time to scan 1,000 songs in three situations](./images/saf/scan-time.en.svg)

One thing is not solved. One cold start of the previous version recorded 4 rebuilds of the folder snapshot, about 7 s of background reading in total. The list on screen does not wait for them, but the work is repeated. This version does not address it (Section 8.6).

### Migrating to a new folder

**The problem.** Changing the download folder means moving all downloaded songs with their metadata, covers and lyrics. The previous version still needed 11 min 50 s for 1,000 songs. In a test, a kill while old files were being deleted left the migration unfinished, with the app still pointing at an old folder holding only part of the songs.

**How it was improved.**

1. **Commits run in parallel.** Commits within one folder used to queue. Eligible files with different names can now commit at the same time (Section 5.8).
2. **Metadata is written once.** The covers and lyrics it refers to are copied first, so their addresses are known when metadata is written and most of it needs no rewrite (Section 6.4).
3. **Copy records process only what changed.** Every 16 files, all previous records used to be decoded again (Section 6.2).
4. **An interrupted deletion can continue.** Digests saved before the deletion are used to verify the new files, and then the remaining old files are deleted. Old files found to have been changed by another app are kept (Sections 6.5 and 6.6).

**How far it got.** 1,000 songs went from 11 min 50 s to 3 min 18 s. After a kill during deletion, it took 58 s from reopening the app to completion. Section 8.7 compares the three generations and the effect of each change.

### What these numbers show

Storage timings come from the internal storage of one phone and a generated library of small files, with one or two runs per migration configuration, three or four cold starts for scanning, and a single run for choosing a folder for the first time. The download speed comes from a separate network log. Power use and the time until the first screen were not measured. They are enough to show the order of magnitude and where the bottlenecks are, but not to predict times on other phones, on SD cards or for libraries of large files. Figures marked as estimates add up the cost of single operations and were not run. No other app was measured, so no comparison with other apps is made. Section 10 lists all limitations.

## Abstract

This article addresses an engineering problem: how to download, register, find and move thousands of files safely on a storage interface that has high latency and limited bulk operations and can be modified by other apps at the same time, when the process may be terminated at any moment.

The system has four parts. The transfer layer writes network data to app-private staging and uses durable checkpoints and strong validators to decide whether a download can resume. The storage layer commits a song's audio, metadata, cover and lyrics to the user's folder. Replacing one file takes five steps (temporary file, rename to backup, rename to target, confirm, delete backup), and rollback touches only documents whose identifiers prove that this write created them. The library layer adds and scans songs. A new download enters the in-memory library and the index directly, without listing the folder again. A scan obtains the attributes of all files with three listing queries, reads only metadata that changed, and does not use a result that is incomplete or out of date. The migration layer copies the whole library between two folders, with a journal that divides the work into phases: no source is deleted before every target has been verified, and after that point the migration only moves forward.

For the library of small files used here, fewer provider calls and less waiting in line saved considerable time. For 1,000 songs, a complete scan in the previous version took 0.7 to 1.9 s as measured; in the first approach, listing files and reading attributes alone is estimated at 28 s. In a microbenchmark, removing the folder lock from the commit steps raised the throughput of new files from about 14 to about 48 files/s; in the app, a lock per file name reduced the complete migration from 11 min 50 s to 5 min 05 s, and writing metadata once together with other changes brought it to 3 min 18 s. In the resumed cleanup, replacing one-by-one deletion with a conditional batch reduced the deletion phase for about 3,650 source files from about 110 s to about 37 s. The article also records rejected designs, including writing directly under the final name, which was faster but could not prove who owned a file.

The building blocks, such as write-ahead logging, commit by rename, content digests and striped locks, are established techniques [1][2]. The work here lies in applying them to the constraints of SAF and in reporting measurements and failures. No systematic search for similar systems was made, and no novelty is claimed.

## 1. Problem and constraints

### 1.1 Why SAF

Since Android 11, an app without all-files access generally cannot read or write arbitrary paths on shared storage directly. The system media library (MediaStore) is another way in, but it is organized by media items and is not suited to managing lyrics, metadata and other files in a folder the user has chosen. To place music where the user wants it, such as a folder under `Music/`, an SD card or storage offered by another app, the app asks the user to grant a folder in the system picker. It receives a tree URI of the form `content://` and operates on the documents in it through `DocumentsContract` [3]. Requests for internal storage are handled by the system's ExternalStorageProvider and reach the actual file system through MediaProvider and FUSE [5]. Every create, rename, query and delete is a cross-process call.

App-private storage has none of these restrictions and is much faster, but it is deleted when the app is uninstalled and is invisible to other players and file managers. Both locations are therefore supported, as `FileRoot` and `TreeRoot` in the code.

### 1.2 What SAF does and does not guarantee

| Operation | What can be relied on | What cannot |
|---|---|---|
| `createDocument` | Returns the URI of the new document on success; on failure it may return null or throw | That the name equals the request: on a clash, the provider on the test phone produces `f00000 (1).bin` without an error; illegal characters and long names may also be changed |
| `renameDocument` | Returns the document's URI on success; the documentation states that the identifier may change, which invalidates the old URI [4] | Uniform behaviour when the target name is taken; replacing an existing file |
| `deleteDocument` | Reports success or failure | "Delete only if the content is still this" |
| Query of children | Name, identifier, size and modification time in one call | That the result is complete: `EXTRA_LOADING` means it is still loading. The size may be unknown; migration treats any non-positive size as insufficient proof that a file is unchanged |
| Output stream | On internal storage, content is readable after closing; other providers depend on their implementation | Durability across power loss: the SAF write path does not call `fsync` |
| Several files | Nothing | Any form of transaction |

On a local file system, `rename()` is the usual way to replace a target atomically. Pillai et al. found that 10 of the 11 applications they studied depend on atomic file updates, and that this guarantee varies with file system and configuration [1]. SAF does not even define a uniform "rename and replace", so a replacement must take several steps whose intermediate states can be recognized.

### 1.3 Fault model

| Fault | Consequence if ignored | Handling | Section |
|---|---|---|---|
| Process killed at any time (reclaimed by the system, swiped away, crash) | Half a file passes for a whole one; migration stops half-way | Staging and commit by rename; migration journal | 4.4, 5.4, 6 |
| Another app creates, changes or deletes a file of the same name | User data overwritten or deleted | Create-only writes, rollback by document identifier, checks before deletion | 5.5, 6.6 |
| Provider returns an incomplete listing | "Not listed" taken as "does not exist" | Only a complete listing proves absence | 5.7 |
| Old task keeps running after a new one starts | Old task writes into the new task's state | Attempt numbers, ownership checks, generations | 4.2, 6.2 |
| Remote file replaced between two parts of a download | Audio spliced from two versions | Strong ETag or an equivalent identity, otherwise start again | 4.4 |
| Permission revoked or storage unmounted | File believed to be deleted | "Missing" and "unavailable" are distinct | 6.5 |

Out of scope are data not yet on disk after a kernel crash or power loss (the FileRoot path calls `fsync`, the SAF path does not), an attacker who forges the journal or files, and a provider that reports deletions falsely.

### 1.4 Invariants

The design serves the following five rules. For a migration, $s$ is a source file, $t(s)$ its target, and $h(s)$ the target digest (SHA-256) recorded in the cleanup receipt. In a first run this is the expected digest computed during the copy; a resumed run reads the target again and compares it (see Section 10).

- **I1 (evidence before deletion)**　Before $s$ is deleted, $t(s)$ is fully written and a cleanup receipt containing $h(s)$ is in the journal.
- **I2 (never delete other people's files)**　After a failed write, the rollback deletes only document identifiers obtained by this write. Deleting migration sources is governed by I1 and I4 instead. The exception is the cleanup of leftover backups, which recognizes them by their name pattern without checking the origin of each one (Section 5.4).
- **I3 (never overwrite unknown content)**　Replacing a known target checks its identifier and name again, and a create-only write never replaces an existing file. An ordinary write that is given only a name replaces whatever file has that name at the moment of the commit.
- **I4 (changed means kept)**　If the resumed cleanup finds before deletion that $s$ differs from what was copied, it is kept, and this verdict is not reconsidered in the same run. An ordinary migration deletes right after verification and does not compare sources one by one (Section 6.6).
- **I5 (unknown is not no)**　A failed query, an incomplete listing or an unknown size never counts as "missing" or "unchanged". The lookup step of an ordinary write does not fully meet this yet (Section 5.7).

I1 is meant to prevent the loss of songs, I2 to I4 protect the user's own files, and I5 keeps the first four from failing through a wrong judgement. Section 6.8 states how far I4 can be achieved on SAF.

### 1.5 Terms and notation

| Term | Meaning |
|---|---|
| Provider | The system component or app that answers SAF requests. Internal storage is served by the system's ExternalStorageProvider |
| Document identifier | The identifier the provider gives each file. It is how a file is located; replacing or cleaning up a file additionally checks its name, folder, size, time or digest |
| Commit | Making a completely written file appear under its final name |
| Source, target | A file in the old folder before the migration, and its counterpart in the new folder |
| Copy receipt | A durable record that this source has been copied to that target |
| Cleanup receipt | A durable record that this target has been verified, with its digest. A source may be deleted only if one exists |
| Resumed cleanup | The dedicated path after a kill during source deletion, which only checks and finishes the deletion |
| Kept list | Source files that were found changed and stay in the old folder |
| Content check flag | A flag in the journal. Once set, every deletion must first compare file content |

| Symbol | Meaning |
|---|---|
| $S$, $s$, $t(s)$ | The set of planned source files, one source file, its target |
| $h(s)$ | The target digest (SHA-256) recorded in the cleanup receipt |
| $K\subseteq S$ | The kept list |
| $P$, $x$, $\text{key}(x)$ | A folder, a file name, the lock key computed from the name |
| $T$, $E$, $B$ | The temporary file, the old file and the backup in one write |
| $n$, $N$ | Number of children in a folder, number of samples |

The system model is as follows. The app is one process that may be terminated between any two calls or in the middle of one. Calls that have returned remain in effect. Several calls may be in progress. Each may or may not have taken effect, and writing data or a batch may be partly done. A single rename is assumed to leave either the old or the new state. The caller cannot tell and has to query again after a restart. Other apps may modify the same folder at any time and are not bound by this app's locks. Within a single call the provider behaves as documented, but it may change names and may return an incomplete listing.

## 2. Background and related work

**Write-ahead logging** makes an intention or evidence durable before an irreversible action, and recovery uses the log to decide whether to continue or undo [2]. The migration journal follows this principle but does not record before and after images of each step. The source files themselves are the data from which work can be redone, so the journal holds only the phase, the plan, the replacements, the digest of each target, the kept list and the content check flag.

**Commit by rename** writes a temporary file and makes it appear under its final name with one rename, so on a file system where renames take effect atomically, readers never see half a file. Whether this holds on SAF depends on the provider, and publishing audio includes a copy, an exception described in Section 5.2. ALICE and related work show that whether this is crash-safe depends on the order in which data become durable [1].

**Bulk interfaces.** Android's documentation states that shared storage is accessed through FUSE since Android 11, that apps listing or deleting many files are affected most, and that they should use the bulk interfaces of the content provider [5]. The measurements in Section 3.4 agree with this.

**Crash-only design.** Candea and Fox proposed keeping only one recovery path: a normal stop is treated like a crash, and starting means recovering [9]. Background work on Android can be terminated by the system at any time, which is a similar situation. The resumed cleanup in this article starts again from the journal and relies on nothing that would have to run at a "normal exit".

**Hedged requests.** Dean and Barroso describe how a few slow requests hold back a large system, and the practice of sending a slow request a second time and using whichever finishes first [7]. The parallel download uses the same idea (Section 4.4), at the scale of 4 connections on one phone.

**Leases.** The leases of Gray and Cheriton attach a time limit to ownership, so that a failed holder does not occupy a resource forever [10]. In this project the lease for host admission expires after 30 seconds. The folder lease serves to keep downloads and migration apart. It disappears with the process, and the durable journal takes over from there.

## 3. The cost of SAF operations

### 3.1 Method

A small separate app placed 100 to 8,000 children in a granted folder and timed each operation. The device was a OnePlus 15 (Snapdragon 8 Elite Gen 5, Android 17, internal storage). There were three rounds, with the battery at about 19 °C and thermal status 0. The table shows medians over the pooled samples of the three rounds, in ms.

| Children | List folder once | `DocumentFile.listFiles` | `findFile`, last child | Query one by identifier | Create | Write 64 KiB | Rename | Delete |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 100 | 13 | 21 | 70 | 0.5 | 3.5 | 1.3 | 27 | 21 |
| 500 | 52 | 187 | 927 | 1.6 | 5.2 | 1.6 | 39 | 30 |
| 1,000 | 348 | 458 | 2,027 | 1.7 | 5.2 | 1.6 | 39 | 33 |
| 2,000 | 1,003 | 392 | 4,646 | 0.5 | 4.9 | 1.5 | 35 | 30 |
| 4,000 | 964 | 1,590 | 8,055 | 1.4 | 5.1 | 1.5 | 36 | 32 |
| 8,000 | 2,906 | 3,499 | 14,936 | 1.7 | 5.3 | 1.6 | 41 | 31 |

Listing times vary widely (0.9 s to 3.8 s for 8,000 children). The order of the 2,000 and 4,000 rows carries no meaning; only the overall trend does.

![Listing and findFile slow down as the folder grows, while renaming stays the same](./images/saf/operation-cost.en.svg)

### 3.2 Two ways to find a file

Fitting $T(n)=a+bn$ to the medians gives a slope of about 0.35 ms per child for one listing ($R^2=0.95$) and about 1.9 ms per child for `DocumentFile.findFile` ($R^2=0.995$). The difference comes from the implementation: `findFile` fetches all children and then queries the name of each one, which adds a cross-process call per child, whereas a query written by the app returns every needed column at once.

If $m$ files are looked up by name one at a time, the total time is about

$$T_{\text{find}}(m,n)\approx b_f\thinspace m\thinspace\bar n,\qquad \bar n\approx n/2,$$

where $\bar n$ is the average number of children inspected. For $m=n=4000$, stopping half-way on average still takes $1.9\times 4000\times 2000$ ms, about 4.2 hours. Listing the folder once and building an index in memory takes about 1.4 s. This reuses the slope measured for the last child and is only an order of magnitude; `findFile` fetches all children every time, so the real time would be longer. The project therefore never calls `findFile` in a loop and keeps it only as a fallback.

### 3.3 Operations that do not depend on folder size

Querying by identifier, creating, writing, renaming and deleting are nearly independent of the number of children. A rename or delete takes about 30 to 40 ms, several times the cost of creating and writing a small file. One replacement needs two renames, one delete and several queries, more than 100 ms on a single thread. Reducing the number of renames and deletes is worth more than faster reads and writes.

### 3.4 Gain and limit of concurrency

A second microbenchmark ran the app's commit steps with 8 threads in a folder of 2,000 children, with and without one lock around the commit (64 files each, one or two rounds).

| Commit | Median per file, no lock | Throughput, no lock | Median per file, folder lock | Throughput, folder lock |
|---|---:|---:|---:|---:|
| Create (query, rename, confirm) | 161 ms | 48 files/s | 582 ms | 14 files/s |
| Replace (two renames, confirm, delete backup) | 489 ms | 16 files/s | 1,579 ms | 5 files/s |

Little's law $L=\lambda W$ [8] serves as a rough consistency check; strictly, $W$ is a mean, for which the median stands in here. Assuming that the mean number in flight equals the number of threads, $L=8$, and without a lock, $\lambda=8/0.161\approx 50$ files/s, close to the measured 48. With the lock, $8/0.582\approx 14$ also agrees. With the lock, one new file completes every 76 and 71 ms on average in the two rounds; compared with the result without it, this points to the folder lock as the main bottleneck.

Deletion behaves differently. With one `deleteDocument` call per file, one file still completes only every 30 ms or so on average even with 16 concurrent tasks (checks included), about the same as a single call measured alone. With the 30 ms measured separately in Section 3.1, 3,654 files need $3654\times 30\ \text{ms}\approx 110$ s, and the deletion phase of a real migration, checks included, also took 110 s. This suggests that the provider largely serializes deletions internally. It is an inference from timing; the provider's locks were not inspected. One MediaStore `applyBatch` that deletes 64 files takes 80 to 130 ms, or 1 to 2 ms per file.

### 3.5 Consequences for the design

1. Do not list folders inside per-file loops. List once and then work by identifier; list again only when the state must be confirmed anew, as in recovery.
2. Commit different file names in parallel, but only names proven not to affect each other (Section 5.8).
3. Do not write twice what can be written once (Section 6.4).
4. Delete in batches, but not at the price of skipping checks (Section 6.6).

### 3.6 Spread and uncertainty of the fits

Medians hide the variation. The table shows the distribution for 8,000 children, in ms, with the samples of three rounds pooled.

| Operation | Samples | Lower quartile | Median | Upper quartile | 90th percentile | Maximum |
|---|---:|---:|---:|---:|---:|---:|
| List folder once | 21 | 2,012 | 2,906 | 3,383 | 3,596 | 3,809 |
| `findFile`, last child | 9 | 14,134 | 14,936 | 16,048 | 16,531 | 16,921 |
| Query one by identifier | 180 | 1.3 | 1.7 | 2.0 | 2.3 | 6.0 |
| Create | 45 | 4.4 | 5.3 | 6.7 | 8.8 | 23.7 |
| Rename | 45 | 36.2 | 41.4 | 47.2 | 60.4 | 87.8 |
| Delete | 45 | 28.5 | 30.9 | 37.5 | 42.2 | 52.9 |

Least-squares fits of $T(n)=a+bn$ follow. "Fit to medians" uses the six medians and "fit to all samples" uses every raw sample; ± gives the standard error.

| Operation | Slope $b$, fit to medians (ms per child) | Slope $b$, fit to all samples (ms per child) | $R^2$, all samples | Slope in each round |
|---|---:|---:|---:|---|
| List folder once | 0.352 ± 0.041 | 0.329 ± 0.015 | 0.79 | 0.35, 0.36, 0.39 |
| `findFile` | 1.874 ± 0.068 | 1.858 ± 0.048 | 0.96 | 1.74, 2.00, 2.12 |
| Rename | 0.0010 ± 0.0007 | 0.0010 ± 0.0004 | 0.03 | none above 0.001 |
| Delete | 0.0006 ± 0.0007 | 0.0008 ± 0.0002 | 0.09 | none above 0.001 |

The slopes in each round are fits to the medians per folder size within that round, listed in ascending order. The standard errors assume independent samples. Samples within a round may be correlated, so the standard errors may understate the uncertainty; the difference between the three rounds serves as a reference. Even if the slope for renaming is real, going from 100 to 8,000 children adds only about 8 ms to a typical 36 ms. That is the sense in which the cost hardly depends on folder size.

### 3.7 Estimating migration time from single operations

Can the microbenchmarks explain the migration on the phone? If a phase handles $m$ files and the microbenchmark gives a throughput of $\lambda$, the estimate is $m/\lambda$.

| Phase | Files $m$ | Throughput $\lambda$ | Estimate | Measured | Estimate / measured |
|---|---:|---:|---:|---:|---:|
| Copy, folder lock | 4,500 | 13.6 files/s (commit steps only) | 331 s | about 375 s | 0.88 |
| Rewrite metadata, folder lock | 1,000 | 5.0 files/s | 200 s | about 270 s | 0.74 |
| Copy, lock per file name | 4,500 | 43.6 files/s (create, write, rename, with journal) | 103 s | 173 s | 0.60 |
| Rewrite metadata, lock per file name | 1,000 | 16 files/s | 62 s | about 90 s (extrapolated) | 0.69 |
| Delete sources one by one | 3,654 | 1 / 29.7 ms | 109 s | 110 s | 0.99 |

With the folder lock, the commit steps alone explain most of the copying time, which agrees with the lock being the main bottleneck. With a lock per file name, the estimate covers only 60% to 70% of the measured time. The rest may come from parts the model leaves out: reading the source, computing digests, storing receipts, confirming names, and the work of the system media service on new files. These were not measured separately, so the new main bottleneck cannot be named. The 90 s in the table are extrapolated from a rate of about 11 files/s; the full duration of that phase was not recorded. That row was measured on `729baa20b` and the copying row on `90fa95c9c`; copying took about 170 and 173 s in the two versions.

The same method gives an estimate for the first approach (`7cfc2c9a8`). It copies one file at a time and calls `findFile` once before creating each file. The name does not exist in the new folder yet, so every call scans all existing children, which costs about as much as finding the last child in Section 3.1. If a folder ends up with $n$ files and already holds $k$ at the $k$-th write, the lookups take

$$\sum_{k=0}^{n-1} b\thinspace k= \frac{b\thinspace n(n-1)}{2},\qquad b=1.87\ \text{ms}.$$

The library has 2,000 files in the root folder, 1,000 covers and 1,500 lyric files. These contribute 3,738, 934 and 2,102 s, about 6,775 s in total, or 1 h 53 min. Interpolating the measured medians instead of using the straight line gives about 7,500 s, or 2 h 5 min. In addition, every cover or lyric file requires another lookup of its subfolder in the root folder, 2,500 in all. With about 2,000 files in the root, listing alone adds about 980 s; the time to read individual names depends on where the subfolder appears and is not included. The first approach therefore needs **more than two hours**, nearly all of it in lookups that grow with the square of the number of files. The previous version indexes the names in the target folders in advance, which removes this part. The estimate only adds up single operations. The first version was not run, the duration of its complete migration is unknown, and the figure should be read as an order of magnitude.

Batch deletion can be broken down in the same way. The two runs deleted 3,674 and 3,599 files in waves of up to 64, or 58 and 57 waves. At 80 to 130 ms per batch call, the calls take only 4.6 to 7.5 s in total, while the deletion phase took 36.7 and 32.5 s. The other 25 to 32 s were not broken down. They may include checks, MediaStore queries, confirmation through SAF, separate journal writes for the 20 changed files (the counter hardly moved for about 12 s, see Section 8.3) and scheduling. The batch call itself is now a small part. Going faster would first require measuring these items separately, and fewer checks would affect the window described in Section 6.8.

## 4. Download pipeline

### 4.1 Operation state machine

Each download has a durable record (an operation) in the Room database. The task list on screen is a projection of it. The main states are shown below; a few queueing states, such as waiting for a host or for a storage change, are omitted.

![Main states of a download operation and their transitions](./images/saf/operation-states.en.svg)

`CORE_COMMITTED` is the dividing line. A failure before it returns to `RETRYABLE` and keeps the downloaded part in staging if it can still be verified. After it the staged audio and the core metadata are in the user's folder, and a failure does not require another download. Publication may still have to be recovered; whether a song is published is decided by its publication state and the final audio file. If the cover, lyrics or tags fail, the operation can stop at `DEGRADED_COMPLETE` and be completed later. If a cancel request arrives after the commit, the commit wins, so there is never a file on disk whose record says "cancelled".

State writes use compare-and-set: the SQL condition requires the current state to be one of the allowed predecessors and the user not to have requested a stop. Zero updated rows means that someone else changed the state, and the caller must give up.

### 4.2 Fencing off stale executors

Android may start a new task before the old one has exited, and one song may have two records. Several checks keep a stale executor from writing results.

- **Attempt number**: increases with every start and is stored in the database. Writes carrying an older number are dropped.
- **One executor per song**: only one operation obtains the right to run for a song. Losers that have not started are marked as duplicates.
- **In-memory guard**: before every change to the working file, the attempt number, cancel flag, network policy and clear fence are checked under one lock.
- **Commit gate**: the state must change to `COMMITTING` before the commit. If that fails, the executor stops without touching the user's folder.
- **Process restart**: `RUNNING` and `COMMITTING` left by the previous process become `RETRYABLE` at startup.

### 4.3 Concurrency and stall detection

Six songs transfer at once by default, eight at most. Transfer slots are granted first in, first out, and each carries a generation number; progress from an older generation is rejected. A slot is held until the audio is committed, so slow SAF commits naturally limit how many new transfers start. At most two audio commits run in parallel.

A watchdog checks once per second. After 30 seconds without network activity it treats the transfer as stalled, cancels the requests and reports a retryable error. On Android 14 and later, downloads started by the user run in a user-initiated data transfer job (UIDT JobService); others run in a WorkManager foreground worker, which also takes over when the system refuses the former.

### 4.4 Resuming a download

The working file lives in the app-private folder `files/download_staging/<operation id>/`, so the user's folder shows no unfinished download during the network transfer. Resuming raises two questions: can the local bytes be trusted, and is the remote file still the same one?

**Local bytes.** The progress checkpoint is written only after `fsync`. If the file is longer than the checkpoint on recovery, it is first truncated to the checkpoint, because the excess may exist only in the page cache or be half written. Direct transfers trigger a synchronization after every 1 MiB or 500 ms, so a kill costs only the part since the last checkpoint, provided the remote file is unchanged and resuming is possible. The two values are triggers, not strict limits; the actual amount also depends on the size of each write and on when the checkpoint is saved.

**Remote file.** Equal length does not mean equal content. A direct transfer therefore resumes only if a strong ETag was saved, and sends `If-Range` with it. Without a strong ETag it starts from the beginning. The HTTP specification requires a strong comparison for `If-Range`, and the server should return the full content if the condition fails [6].

![Decisions made when a direct transfer resumes](./images/saf/resume.en.svg)

<details>
<summary>Steps as text</summary>

```text
Resume (direct transfer)
  n ← length of working file; c ← checkpoint
  if n > c: truncate to c; n ← c
  if the address refers to another resource, or there is no strong ETag:
      delete the partial file, send a plain request, done
  if n = 0: send a plain request, done
  request Range: bytes=n-, If-Range: ETag, Accept-Encoding: identity
  206: Content-Range starts at n and the ETag matches the record;
       a known body length equals the length of the range;
       a recorded total equals the total in Content-Range → append
       otherwise delete the partial file and start again
  200: delete the partial file and take the full content
  416: complete only if "bytes */N" and N = n = file length
       otherwise delete the partial file and start again
```

</details>

There are two other transfer modes.

| Mode | Used for | Basis for resuming |
|---|---|---|
| Chunked range | googlevideo addresses; parallel if the address carries `lmt` and `clen`, with 4 threads and 512 KiB slices | `itag`, `lmt` and `clen` replace the ETag. If responses carry `Last-Modified`, it must stay the same. Slices queue in memory and are appended and synchronized strictly in order, so the file is always contiguous |
| HLS | Segmented playlists | A checkpoint follows each written and synchronized segment: playlist digest, next segment index, number of durable bytes, SHA-256 of the durable prefix |

HLS recomputes the SHA-256 of the prefix when it resumes and starts again if anything differs. The parallel mode does not write files with holes. Slices that arrive out of order cost memory; the window covers at most 4 MiB of data. In return all three modes resume from the same thing: a contiguous, synchronized piece. Whether it still belongs to the current remote file is decided by the evidence of each mode.

#### Scheduling parallel slices

A single connection to a signed address often cannot use the full bandwidth, and connections may differ in speed by more than ten times. The scheduler ([`RangeSliceScheduler.kt`](../../modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/player/download/transfer/RangeSliceScheduler.kt)) follows these rules:

- the remaining range is cut into 512 KiB slices, at most 4 requests run at once, and a free connection takes the next slice;
- at most 8 slices may be taken but not yet written, which corresponds to $8\times 512\ \text{KiB}=4\ \text{MiB}$ of data; duplicate requests have buffers of their own, so actual use can be higher;
- only when the first slice in line is complete is it written to the file and synchronized with `fsync`, after which the checkpoint moves to its end;
- if a slice clearly lags and a connection is free, the same range is requested a second time; whichever finishes first counts and the other is cancelled.

The third rule keeps the working file a contiguous prefix. The argument is short: the checkpoint starts at $n$ and the first $n$ bytes are valid; every write starts at the current end and is exactly the next slice; the checkpoint advances only after the write is synchronized. After a kill, everything before the checkpoint is still a prefix, and anything behind it is cut off on recovery. The price is that slices finished out of order but not yet written are downloaded again, at most 4 MiB.

"Clearly lags" is decided as follows. Let $m$ be the median duration of the full slices completed in this download (the larger of the middle two for an even number; no hedging before a full slice has completed), $e$ the time since this request started, $r$ the bytes received, $g$ the time since the first byte, and $\ell$ the slice length. A second request is considered only if $e\ge\max(1500\ \text{ms},m)$, and sent if

$$\begin{cases} e\ge 2m, & r=0\ \text{or}\ g=0,\cr (\ell-r)\thinspace g/r>2m, & \text{otherwise}.\end{cases}$$

For example, let $m=800$ ms and suppose a slice received 128 KiB within 1,700 ms, with $g=1600$ ms. The remaining 384 KiB would take about $384/128\times1600=4800$ ms, more than $2m=1600$ ms, so a second request is sent. If the whole network becomes slow, $m$ grows as well: with $m=3000$ ms, the same $e$ does not even meet the first condition. On a network that is slow all along, the threshold therefore rises too and duplicate requests are fewer, although one that turns slow suddenly can still cause several in a row. Each slice is hedged at most once; the extra traffic was not measured. A short final slice below 512 KiB does not enter the median, so that slices of different length are not compared.

A response may return only the first part of the requested range; the rest is requested next. If the start or total length is not as expected and no second request for that slice succeeds, the whole working file is discarded and the download starts again. A 416 halves the range and retries, down to 128 KiB, and starts again if that fails too. An ordinary read error discards nothing, and the synchronized part is kept.

#### The HLS checkpoint

The checkpoint file ([`AudioHlsResumeStore.kt`](../../modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/player/download/transfer/AudioHlsResumeStore.kt)) has these fields.

| Field | Meaning | Check on recovery |
|---|---|---|
| `format` | Always written as `hls-resume-v2` | Not checked at present |
| `playlistDigestSha256` | Digest of the number of segments, each segment's normalized address, durations and similar fields | Must equal that of the current playlist |
| `nextSegmentIndex` | Next segment to download | Within $[0,\text{segments}]$; if 0, the durable byte count must be 0 |
| `durableBytes` | Synchronized bytes | Not larger than the actual file; the excess is cut off |
| `durablePrefixSha256` | SHA-256 of those bytes | Recomputed from the file and must be equal |
| `operationId` | The download operation it belongs to | Not used if it belongs to another operation; an old checkpoint without an owner is first claimed by the current operation and used once that is saved |
| `mediaSequence` | First sequence number of the playlist | Not compared separately; the tag is part of the playlist digest |

HLS has nothing like an ETag for the whole file, so two things are checked: the parts of the playlist covered by the digest are unchanged, and the local bytes are unchanged since the checkpoint was saved. If the server replaces the content behind the same segment address, neither check notices. The checkpoint is first written to disk by atomic replacement, and the state in memory is updated only after that succeeds. If the write fails, memory keeps the old value, so the app never believes something was saved that is gone after a restart.

### 4.5 Retries

One execution makes up to 6 attempts with pauses of 1, 2, 4, 5 and 5 seconds, 17 seconds in total, to ride out short disturbances. If it still fails, the operation becomes `RETRYABLE`. For failures that count, the wait after the $k$-th one is

$$d_k=\min\left(2^{k-1}\ \text{s},\ 300\ \text{s}\right).$$

With the limits below, the longest actual wait is 64 seconds, and the cap of 300 seconds is not reached. Automatic retries stop once the number of failures reaches a limit: 8 for transient network errors, 6 for general errors, stalls and storage errors, 3 for missing sources and integrity errors. Having no network and waiting for Wi‑Fi do not count (the latter has no timer either and waits for the network to change), since a long time offline would otherwise use up every attempt. Integrity errors are not retried within the same execution, because an immediate retry would probably give the same result.

### 4.6 Validation before publication

After the transfer the file must be non-empty, have the expected size, match the MD5 if the source provides one, have a parsed duration within the tolerance below, and keep its size while being inspected.

A file that is too small always fails. A small excess is tolerated because some servers declare slightly less than they send. The tolerance for duration is

$$\tau(e)=\min\left(\max\left(1000,\ \left\lfloor\tfrac{e}{200}\right\rfloor\right),\ 2000\right)+1000\cdot[\thinspace e\bmod 1000=0\thinspace]\quad(\text{ms}),$$

where $e$ is the expected duration: a previously verified audio duration if there is one, otherwise the one declared by the source. The last term is for sources that report whole seconds, whose rounding error can approach one second. For $e=240{,}000$, $e/200=1200$ and the tolerance is $1200+1000=2200$ ms. For $e=243{,}517$ it is 1217 ms.

A file that the platform parser cannot open is not declared damaged right away. FLAC in MP4 from Bilibili, for example, is parsed with Media3 instead, restricted to pure FLAC tracks and at most 4 MiB of reading, and at least one complete sample must be read. Thirty-second preview clips are rejected while the source is being resolved, not by checking the duration afterwards.

### 4.7 Clearing downloads

When "clear all downloads" runs concurrently with downloads, the worst case is that an old clear deletes a download the user has started since. A clear therefore begins by storing a fence with an epoch and recording the set of operations it applies to, which contains only operations created before it. Every later step checks epoch and ownership. Files are deleted only after all executors have exited and the folder lease is held. If the process is killed, the next start continues with the recorded set and does not collect a new one. An old epoch cannot release a newer fence. The [download module README](../../modules/download/runtime/README.md) describes the procedure in detail.

## 5. Storage layer

### 5.1 Folder layout

| Path | Content | Notes |
|---|---|---|
| Root, `<song>.<ext>` | Final audio | Visible to the system media library and usable by other players |
| Root, `<audio file name>.npmeta.json` | Metadata of the song | Source identity, references to cover and lyrics, completion state |
| `Covers/`, `Lyrics/` | Covers and lyrics | `Covers` contains `.nomedia` so that covers stay out of the gallery |
| `.tmp/` | Unfinished audio and metadata | Names end in `.pending`; also contains `.nomedia` |
| `NeriLibrary.json` | Library identifier and format version | Detects a switch to a different library |
| `NeriIndex/` | Fast index in 32 shards | Only speeds up display; ignored and rebuilt by scanning if damaged |

Whether a song exists is decided by the actual folder listing. Whether it is complete is decided by the completion flag in `.npmeta.json` together with the publication state and the final audio file; the flag alone is not enough. The database and the index can both be lost and rebuilt by scanning the folder. References inside the metadata are absolute, however, so they may break if the folder is copied elsewhere with a file manager instead of the app: while preparing the tests, a copied library scanned as 0 songs until its references were rewritten. Changing folders should go through the migration in the app.

### 5.2 Commit order for one song

![A song passes through private staging, .tmp and its final place](./images/saf/song-commit.en.svg)

1. Choose a final name that is currently unused, write pending metadata into `.tmp/` and read it back.
2. Write the audio from private staging into `.tmp/`.
3. Mark the audio as committed and update the database.
4. Write cover and lyrics in parallel.
5. Write the tags embedded in the audio.
6. Write the metadata with the completion flag.
7. Publish the audio from `.tmp/` to the root, verify it and update the ledger.

The audio appears under its final name last, so step 7 is the only point at which another player could see an unfinished file. This step copies rather than moves, because not every provider supports moving between folders. During the copy the final name refers to a file that is not complete yet. A "publication pending" flag in the metadata keeps this app from treating it as a finished song, but other apps do not see the flag. A receipt (source, target, owner, SHA-256) is stored before the copy starts. After an interruption the target is rewritten only if every item matches; otherwise the audio is kept and waits for recovery. The checks cover the content of the source and the identity of the target, not the current content of the target. If another app has edited this unfinished file in place, that edit is overwritten.

The fields of the publication receipt and their use are as follows. The owner is stored in the metadata around the receipt and is checked as well:

| Field | Content | Check after an interruption |
|---|---|---|
| `sourceName`, `sourceReference` | The source in `.tmp/` | The name must match, and so must the document identifier if the caller supplies one |
| `targetName`, `targetReference` | The target in the root folder | Must equal the name and document identifier supplied by the caller |
| `sha256` | Digest of the source | Recomputed and compared if the source still exists |
| `fileIdentity` | Device and inode number of the target, private folders only | Confirmed again after opening, and only then is the file truncated |

Recovery first checks the ownership of the receipt and the identity of the target. Once both are confirmed, there are three outcomes. If the source exists and its digest matches, the target is truncated, copied again and verified. If the source is definitely gone (lost permission or a failed query does not count) and the target's digest equals `sha256`, the copy had finished and only the final steps are missing, so work continues from there. In every other case the existing files are kept, no copy is started, and the next recovery tries again. A repeated copy can itself fail and leave an incomplete target, which the next recovery handles by the same rules. `fileIdentity` guards against one particular case: between the check and the opening, the target is replaced by the user's own file of the same name.

### 5.3 SAF write protocol for one file

![The complete write of one file, with the part inside the lock framed by a dashed line](./images/saf/write-protocol.en.svg)

<details>
<summary>Steps as text</summary>

```text
write(folder P, name x, content b)
  T ← create .npdl_tmp_v2_<fingerprint>_<nonce>.pending in P
  temporary-file journal ← T; if that fails, delete T and fail
  write b to T, close
  acquire commitLock(P, x)
    query T again: it exists and is a file
    if the caller knows the document of x: E ← query by identifier, still named x
    if the caller only allows creation: E ← none
    otherwise: deal with leftover backups, then list the folder to find E
    if the caller supplied a content guard: open E and check; stop on mismatch
    provider can rename:
      if E exists: rename E to backup B, confirm the name
      rename T to x; query the returned identifier, confirm the name is exactly x
      delete B and confirm
    provider cannot rename, E absent: create x directly, copy from T, confirm the name, delete T
    provider cannot rename, E exists: report unsupported, leave E alone
  release commitLock
  success: temporary-file journal ← remove T
  failure or cancellation: reconcile with the journal, delete only what is confirmed to be T
```

</details>

The temporary file is written outside the lock. If the provider can rename, only queries, the content guard, renames, confirmations and the deletion of the backup remain inside; otherwise the copy of the whole file is inside as well. Confirming the name after a rename is essential: the provider may turn `x.lrc` into `x (1).lrc`, in which case the write succeeded but did not produce the file the caller asked for. It is also the fallback for an incomplete listing: if the listing missed x, a provider that avoids the clash or reports an error makes the write fail and roll back. A provider that silently overwrites on rename would not be caught here. How providers behave in this case was not tested specifically.

### 5.4 Crash points

![What name x, the backup and the temporary file hold after each step of a replacement](./images/saf/crash-states.en.svg)

Suppose a replacement is killed at one of these points:

| Killed | State of the user's folder | Recovery |
|---|---|---|
| While writing the temporary file | Old file intact, one extra temporary file | Deleted at startup according to the journal, only if its name still carries this write's random token |
| After the old file became the backup | Name x is missing; backup and temporary file exist | Startup deletes the temporary file; the next write to x by name restores the backup if exactly one is recoverable, and stops if there are several |
| After the temporary file became x | New file intact, one extra backup | The next write to x by name deletes the backup, unless it is protected |
| After the backup was deleted | New file intact | Nothing to do |

The gap between the two renames cannot be removed on SAF. There is no "rename and replace", so either the old file moves first or the new one arrives first, and the latter is impossible while the name is taken. No content is lost in the gap; it only has the wrong name. "By name" in the table means an ordinary write whose caller does not know whether x exists; create-only writes and replacements of a known target skip this step. A known shortcoming is that the backup is not restored if no such write follows, because no step scans for backups at startup. Migration handles this case separately (Section 6.5).

### 5.5 Rollback deletes only what is provably ours

If the rename to x fails or its result is not confirmed, the old file must be restored. If the new file is confirmed and only the backup could not be deleted, the new file stays and a failure is reported. Early versions decided by name, size and time which file was their own. Review pointed out that a file of equal size written by another app at that moment would be deleted. The rule now looks only at document identifiers. It first deletes documents identified as written by this operation, then considers the state of the name x:

| State of name x | Action |
|---|---|
| Free, according to a complete listing | Rename the backup back to x |
| Taken by another document (also if an incomplete listing already shows it) | Leave the occupant alone, rename the backup to `.x.<UUID>.unresolved`, report "unresolved" |
| Listing incomplete or query failed | Keep the backup, add it to the protected list, report "unresolved" |
| Access permission lost | Keep the backup, add it to the protected list, report "permission lost" |

Renaming the backup and writing the list can both fail, and each serves as the fallback of the other. The protected list is kept in app-private storage, and later writes consult it before cleaning up old backups. If the list cannot be read, every backup counts as protected (I5); only a definite "file not found" means an empty list. "Unresolved" propagates to the outermost caller, so a migration rollback skips that target and does not delete the occupant.

### 5.6 Create-only writes

Rebuilding a missing file requires that the name is still free. On SAF the caller first establishes that the name is free; the write then performs one rename and confirms the resulting name. If the name is taken, a provider that reports an error or chooses another name makes the write fail, and only the document written here is cleaned up. With a provider that silently overwrites a file of the same name on rename, these checks cannot guarantee create-only behaviour (Section 5.3). FileRoot can be stricter: the content goes to a temporary file, is synchronized and is published as x through a hard link. The system call fails if the target exists, so the check and the creation are one atomic operation.

Some older storage does not support hard links. There the file is created with `O_CREAT|O_EXCL` and written directly, and a kill half-way leaves a damaged final file. A marker containing the intended content is therefore stored before the creation, and the file's inode identity is recorded after it. Recovery deletes the file only if the identity matches and the existing content is a **strict prefix** of the intended content. Both conditions are needed. Identity alone could delete the result of the user continuing to edit that file; a prefix check alone could delete an empty file that someone else has just created, since an empty file is a prefix of anything. If the kill falls between the creation and the recording of the identity, nothing shows who created the empty file, so it is kept for the user to deal with. The names of temporary files and markers contain only a digest of the target name: the target name itself may be close to the 255-byte limit, and a suffix would exceed it.

### 5.7 Listing and caching

One query returns identifier, name, type, size and modification time. A result with `EXTRA_LOADING` or `EXTRA_ERROR` is marked incomplete. The folder cache, the check of the target name during a rollback, and the checks made while protected backups exist never use it to prove that a name is absent. The mark is not yet checked when an ordinary write looks up an existing file, in the listing interface of the storage layer, or when leftover backups are settled while none is protected; the listing interface currently always reports a complete result. Not every path therefore meets I5. The ordinary write relies on the name confirmation in Section 5.3. If a folder that used to have content suddenly lists as empty, two consecutive identical results are required before this is believed. Queries run on at most 4 threads with a 10-second timeout, and concurrent queries for the same folder are merged.

### 5.8 Locking by file name

Each folder used to have a single commit lock, so 8 worker threads actually queued (Section 3.4). With a lock per file name, commits to different names can run in parallel; they still wait if the state of the target is unknown, if the name may be rewritten, or if they happen to share a stripe. The difficulty is that different names do not always mean different files:

- shared storage ignores case, so `Song.lrc` and `song.LRC` are the same file;
- names are compared after Unicode normalization, so "é" as one code point equals "e" plus a combining accent;
- providers rewrite names. Review produced a counterexample: A writes `x.lrc` as create-only and receives `x (1).lrc` because of a clash, while B is replacing `x (1).lrc`. When A rolls back by deleting the document it received, it deletes what B has just committed.

There are therefore two levels: a read-write lock per folder and 64 global striped locks.

![Which lock is taken, depending on the target state and the file name](./images/saf/lock-choice.en.svg)

<details>
<summary>Steps as text</summary>

```text
commitLock(P, x)
  if the target state is known and x will not be rewritten:
      take the read lock of P, then stripe[hash(P, key(x)) mod 64]
  else:
      take the write lock of P
```

</details>

`key(x)` drops default-ignorable code points of the Basic Multilingual Plane, applies NFKD, then twice converts to upper case, to lower case and to NFKD, which approximates case folding, and finally removes combining marks. The full-width `Ｓｏｎｇ.FLAC` and `song.flac` get the same key, for example. It merges too much on purpose: treating two files as one costs a little parallelism, whereas the opposite mistake could damage data. A test checks the folding for each of the 1,506 code points that change in Unicode 15.1.

Some examples, with the computed key:

| File name | Key | Remark |
|---|---|---|
| `Ｓｏｎｇ.FLAC` | `song.flac` | NFKD turns full-width letters into ordinary ones, then case is unified |
| `Straße.lrc` | `strasse.lrc` | "ß" becomes "SS" in upper case |
| `STRASSE.lrc` | `strasse.lrc` | Same key as the row above; the two wait for each other |
| `Café.lrc`, "é" as U+00E9 | `cafe.lrc` | The accent is removed after decomposition |
| `Café.lrc`, "e" followed by U+0301 | `cafe.lrc` | Looks the same as the row above and has the same key; the file system decides whether they are one file |
| `Cafe.lrc` | `cafe.lrc` | A different file from the two rows above, but it still waits: this is the intended excess merging |

"Will not be rewritten" is judged from the name alone; the provider is not asked. It requires that the name is not empty, contains no characters illegal on FAT, no control or format characters, line or paragraph separators, default-ignorable code points of the Basic Multilingual Plane, private-use or unassigned code points and no surrogates, does not begin or end with white space or a dot, does not have the form `… (n)` or `… (n).ext`, and is at most 200 bytes long in UTF-8. The last limit comes from the backup name: `.` + name + `.` + UUID (36 bytes) + `.backup` (7 bytes) is 45 bytes longer than the original, and a file name may have at most 255 bytes. This allows 210 bytes for the original; the implementation uses the more conservative 200.

Different names may share a stripe, which only causes waiting. With 8 threads and evenly distributed keys, the probability that at least two collide is

$$1-\prod_{i=0}^{7}\left(1-\frac{i}{64}\right)\approx 0.37 .$$

A colliding pair runs one after the other and the rest are unaffected, so the number of stripes was not increased. Requesting the write lock of a folder while holding its read lock would deadlock; the code throws an exception in that case.

### 5.9 Properties of the write protocol

These are arguments, not formal proofs. They assume the system model in Section 1.5 and a provider that does not silently overwrite an existing file on rename. Properties 1 and 3 also require that no other app touches these files at the same time and that completed writes survive the end of the process.

**Property 1: whenever the process is killed, the user's folder holds at least one complete copy of the old or the new content of x.** Follow the steps in Section 5.4. Before E is renamed to B, the old content is at x. After that and until B is deleted, the old content is at B. B is deleted only after x has been confirmed to be the new document, and by then the new content is complete. If the process is killed during a rename call, the call either took effect or did not, and both results appear in the figure. Note that "the folder holds the content" does not mean "under the right name": in the third column, x is missing for a while.

**Property 2: a rollback deletes only document identifiers obtained by this write.** It deletes the document returned by the rename and the temporary file's own identifier, and deletes nothing it cannot query. What currently occupies the name x decides only whether the backup can be renamed back, not what is deleted. A file created by another app at a different path is therefore never selected, even if its size, time and content are the same. There is one known gap. The system storage provider builds document identifiers from paths. If another app recreates the file at the path of x or of the temporary file before the rollback, or edits it in place, the identifier stays the same and the rollback cannot tell the difference. SAF offers no identifier that is independent of the path, so nothing further is done about it.

**Property 3: two commits running in parallel in one folder never act on the same file.** Let their names be $x$ and $y$. If either name does not satisfy the rules of Section 5.8, that commit takes the write lock, and the two do not overlap. Otherwise the provider is assumed to keep the names, so the actual names are $x$ and $y$. If the file system considers them equal, then $\text{key}(x)=\text{key}(y)$, both use the same striped lock, and again they do not overlap. Two commits that do overlap therefore concern different files.

Property 3 depends on "equal for the file system implies equal keys". Tests cover this, but they do not prove it: they check every code point that changes under the case folding table of Unicode 15.1. If a kernel uses a newer Unicode table, the added code points are not covered. Folder locks are also separate for each grant: one physical folder reached through two different grants has two locks, and the code does not recognize such aliases. The locks also work only within this process and have no effect on other apps; on that side the protection is Property 2 and the confirmation of names.

### 5.10 Scanning the downloaded library

A scan turns the content of the folder into a list of songs. The folder is the authority (Section 5.1), so it is checked every time the app starts, but the user should not have to wait for it.

![The scan, from starting the app to publishing the library](./images/saf/scan-flow.en.svg)

**Show first.** At startup the last library is restored from the database, or from a backup or older record in app-private storage. If none of these is usable, the fast index in `NeriIndex/` is read from the folder, and only audio that is really present in the root folder is shown. The index is divided by $\text{SHA-256}(\text{stableKey})$ into 32 JSON shards, each with a format version and a checksum. A damaged shard is ignored, and the scan fills the gap. This step only serves to show something soon; the result of the scan replaces it.

**List once.** One query per folder returns the identifier, name, type, size and modification time of all children. For a library of $F$ files, the first approach made 4 more queries per file, about $4F$ cross-process calls. Now the number of queries depends on the number of folders and not on $F$, which only affects how many rows are returned. In the common layout there are three, for the root, `Covers` and `Lyrics`; a temporary folder or several subfolders of the same kind add a few. If the query cannot be made or the provider is incompatible, the app falls back to per-file queries with `DocumentFile` and marks the result as incomplete.

**Read only changed metadata.** A listing yields files; song title, source and cover reference are in `.npmeta.json`. With $M$ the set of metadata files and $C$ the cache of earlier parsing results, only

$$\lbrace\thinspace m\in M : (\text{identifier},\text{size},\text{modification time})(m)\neq C(m)\thinspace\rbrace$$

has to be read, together with files that have no cached result or an unknown modification time. Metadata not yet published is handled separately. If all 1,000 metadata files qualify for reuse, none is opened. Files that must be read are read 4 at a time.

**Merge requests.** Startup, opening a page and reconciliation after a download may all ask for a scan. Requests made through the library refresh are merged. Ordinary requests share the running scan. If an ordinary scan is running and a new request demands a forced refresh, one more scan is queued behind it, and any number of further requests adds no other. Confirming an empty result, and recovery steps that rebuild the folder snapshot directly, are not merged.

**Refuse bad results.** A scan takes seconds, during which the folder and the library may change, and the provider may return a wrong listing. A result is published only after these checks:

| Situation | Handling |
|---|---|
| Listing of the root folder incomplete (still loading, error, timeout) | Keep the previous library. An ordinary scan then schedules a forced one; a forced scan that is also incomplete does not reschedule itself and waits for the next trigger |
| There were songs before and the listing is empty now | For the same folder, check in the listing that all known audio is gone, then scan once more without the cache, and clear the library only if both agree; for a different folder, a complete empty result is accepted |
| Cover or lyrics folder incomplete | Use the previous list if there is one, otherwise the part obtained now, marked as incomplete |
| Metadata temporarily unreadable | Keep the previous library; scans are rescheduled as in the first row. Missing or damaged files are handled separately |
| A song was added, deleted or edited during the scan | Discard this result and scan again |
| A batch deletion or "clear downloads" is running | Normally scan after it ends; while recovering from a deletion of the whole library, confirmed entries may be refreshed |

The fifth row uses revision numbers. Every change to the library increases the number; the scan records it at the start and compares it before publishing, and gives up if it differs. Otherwise this order would be possible: the scan finishes listing, a download then completes and its song appears, and finally the scan publishes its older list and the song disappears from the screen.

**Save.** The library and the fast index are checked and saved separately. Once the library passes the checks above, the database is updated if anything changed. The background write of the fast index is scheduled as soon as the list of songs is built; it requires complete listings and metadata for every audio file, and rewrites only shards whose content changed. If a new song was written to the index during the scan, the full write of this scan is dropped, because it is based on an older state of the folder.

### 5.11 How a finished download enters the library

![Two ways into the library: finished downloads and music already on the phone](./images/saf/add-song.en.svg)

When the commit of Section 5.2 is done, the app already knows everything about the song: the identifier, name and size of each file, as well as title, artist and cover. It does not need a scan to discover it. Each file is added to the in-memory folder snapshot once it is written. After the final audio is published and recorded in the ledger, the song is added to the library, replacing an existing entry of the same song, and the screen updates.

Three background writes are then scheduled, and the task is marked as complete:

| Record | What is written | On failure |
|---|---|---|
| The library in the database | Changed rows; written 1.2 seconds after the last change, with the changes in between merged | The complete library is written instead; if that fails too, a scan is scheduled. With more than 2,048 pending changes, the complete library is written directly |
| The single-song record in the database | One row for this song | Logged; a later write of the library may fill it in |
| The fast index in the folder | 1 of 32 shards, about 31 songs per shard for 1,000 songs | A forced scan is scheduled |

These records may be written late because the folder can rebuild all of them. The files are already in the user's folder and the metadata carries the completion flag. Even after a kill at this point, a later scan finds the song, provided that the audio, the metadata and the files it needs are intact and readable.

**The cost is not entirely independent of library size.** Comparing the old and new list and rewriting the complete backup in app-private storage still grow with the number of songs, but both stay within the process or private storage and do not go through SAF. Choosing a unique file name needs the names already in the folder. They are listed once and remembered, and a write normally accepts names listed within the last 60 seconds. If they are older or incomplete, or the folder is too large to be cached, the folder is listed again. With the slope of Section 3.2, one listing of 2,000 children takes about 0.7 s, and not every song pays for it.

**When a scan still happens.** Committing audio without a complete folder snapshot, a failed index write, a timeout while adding cover or lyrics, audio that cannot be found right after it was written, and a batch download that starts without a complete folder snapshot. In the last case the scan runs in the background and does not block the first transfer.

### 5.12 Importing music already on the phone

Besides downloads, the user can add music that is already on the phone, by choosing a folder or scanning the whole device. The files stay where they are and are neither copied nor changed.

**Finding the files.** A scan of the whole device asks the system media library (MediaStore) for indexed audio marked as music, with title, artist, album, duration and path, and then checks the candidates. For a folder, the app walks the folder tree; on Android 10 and later, if the scope of the query can be determined, it also queries the media library first. Both are needed, because the media library contains only files that have been indexed, and a song copied a moment ago may be missing. The two results are merged without duplicates. The walk uses one query per folder for all children, plus queries of the cover and lyrics subfolders to match them with songs.

**Show first, read tags later.** Reading the tags embedded in audio requires opening the file, which is slow on SAF. The app first builds song entries from file names and media library records. If one path of the scan yields up to 256 songs, tags are read right away, up to 24 in parallel. With more, the list is returned first, and the slower parsing continues in the preview. The import only reads what is needed to identify the selected songs and does not wait for all tags.

**The user decides.** The preview lists the songs found, and only the selected ones are added. The others are recorded too, because the next automatic refresh would otherwise add them as new. This record is written before the import: if it cannot be saved, nothing is imported. After the import, the complete record of the scan is saved. If that fails, the import is not undone, and a later refresh completes the record.

**Automatic refresh.** When it is enabled, the app scans these sources again at startup, when a related page is opened, and when the system media library changes. It first waits for a series of changes to settle (0.3 s for page requests, 3 s for media library changes), and two refreshes are at least 20 seconds apart. Each source has a table from file to modification time in seconds. A refresh compares against the files seen by all sources together, so a song left out in one source is not added through another:

| Result | Handling |
|---|---|
| New file | Read its tags and add it, except files downloaded by the app and folders the user has removed |
| Both modification times known and different | Read the tags of this file again |
| Path changed, but the content address shows the same file as in the playlist | Update the location and keep title, artist, cover and lyrics settings edited by the user |
| Unchanged | Tags are not read again; the file may still be opened once to check that it is readable |
| An existing entry was not found | Establish that the file really does not exist, check again after 2 seconds, and only then remove the entry from the "Local files" playlist; keep it if in doubt. Songs downloaded by the app are not affected |

If a scan does not finish completely, the table of that source stays as it was, and the next refresh tries again. There are no timings for this part.

## 6. Folder migration

### 6.1 Phases

When the user changes the download folder, the app moves the whole library. A library of 1,000 songs has about 4,500 files: 1,000 each of audio, metadata and covers, and 1,500 lyric files.

![All phases from taking the lease to switching folders](./images/saf/migration-phases.en.svg)

If a single target fails verification, the deletion phase is not entered (I1). Copying uses 8 parallel workers when either side is SAF and 16 when both sides are private folders. Deletion uses 16.

### 6.2 What is stored, and in what order

| Record | Written | Use on recovery |
|---|---|---|
| Migration request | Before the background job is enqueued | Decides which job is current |
| Plan and target names (`PLANNED`) | Before any file is copied | A new run uses the same names |
| Copy receipts: source size, time and digest, target identifier | After each file is done in the copy and verification phases, in batches of 16 | Copied files are not copied again; at most one batch is lost |
| Cleanup receipts: source identifier, target identifier, $h(s)$ | After all targets are verified, before any deletion | Establishes I1 and permits doing only the remaining deletions |
| List of kept sources | Change found before deletion starts: written before other files are deleted; found within a wave: after the batch deletion of that wave returns | Later runs do not delete it |
| Content check flag | When a target is missing or its identifier is no longer valid, before dealing with it | Every later deletion must compare content |
| `DIRECTORY_COMMITTED` | After the sources are dealt with, before the setting changes | No more copying or deleting; the replacement journal and cleanup receipts are verified again, then the folder is switched |

Every journal write confirms that the current job still owns the request. If the user has started another migration, the write fails and the old job stops at that point; nothing is checked between two writes. An early implementation ignored this failure, so a superseded job could continue deleting; it now throws.

Copy receipts used to rewrite the whole index after every 16 files. For 4,500 files there are 282 batches (the last with 4 files), each decoding all previous receipts, which adds up to about

$$\sum_{j=1}^{281}16j\approx 6.3\times10^{5}$$

decodings. The implementation went over the index several times per batch; counted from the source, it performed 1,902,936 decodings and 564 full writes; the number of decodings and the amount of data written were quadratic in the number of files. Now the verified index is cached, each batch encodes only its own receipts and writes only those that changed, which removes the quadratic decoding. The complete index is still regenerated for each batch, so the amount written still depends on the number of files, but each entry is only a digest string.

After a restart, the journal phase and the state of the folder together decide which path is taken. The order matters: first the phase and whether a plan exists, then replacements and the completeness of cleanup receipts, and only then what remains in the source folder. If several rows apply, the condition checked first decides:

| Journal | Source folder | Handling |
|---|---|---|
| Only a request, no plan | Available | Start from the beginning |
| `PLANNED`, cleanup receipts incomplete | Available | Keep the original target names; files whose copy receipts still match source and target are not copied again |
| `PLANNED` or `TARGETS_VERIFIED`, cleanup receipts complete, no replacements | Available, remaining files match the plan | Resumed cleanup (Section 6.5) |
| Same, but remaining files do not match the plan | Available | Full procedure; if a kept list or the content check flag exists, stop and wait for the user |
| Migration with replacements | Available | Full procedure; backups left by replacements are handled according to the journal |
| Not finished | Unavailable | Keep the journal and retry later; this does not count as "the sources are gone" |
| No journal | Unavailable | If the target was committed earlier, verify it and finish; otherwise report a failure |
| Not finished, cleanup receipts complete | Available, but nothing to migrate | Verify all targets again and write `DIRECTORY_COMMITTED`; the lower bound on the number of audio files must also hold before switching |
| Not finished, cleanup receipts incomplete | Available, but nothing to migrate | Treat the listing as incomplete and retry later |
| `DIRECTORY_COMMITTED` | Any | Verify the replacement journal and cleanup receipts again, then switch folders |

`PLANNED` together with complete cleanup receipts looks contradictory, but it has two sources. The current code stores the receipts first and updates the phase afterwards, and may be killed in between. Older versions set the phase back to `PLANNED` when their recovery failed but did not delete the receipts. Receipts are written only after every target has passed verification, so they are more trustworthy than the phase. "Complete" means that there are as many receipts as recorded sources, each one valid and no source repeated; each remaining file is also matched to its own receipt.

### 6.3 When the target already has files

The target folder may already contain songs. Planning looks for an existing counterpart of each song in this order: source identity (`stableKey`, operation identifier), a file of the same name with metadata, a file of the same name. A match is replaced and keeps the target's name. Without a match, the song is created under its own name, with `(1)` appended if necessary. Before a replacement, the target is renamed to a backup name derived from the migration identifier, and backups are deleted only after all targets are verified, so a rollback can restore the original state.

Names that differ only in case, and whose correspondence cannot be determined, are not bound to any target.

### 6.4 Writing metadata once

A metadata file contains references (URIs) to the cover and lyrics. After the copy they must point to the new files, whose URIs are known only once those files exist. Metadata used to be copied unchanged and then rewritten after everything else, in parallel but with commits in a queue. A rewrite is a replacement, which costs two renames and one deletion on SAF, or about four and a half minutes for 1,000 files.

Metadata refers only to the audio, cover and lyrics of the same song, never to other metadata. It is therefore enough to copy the other files first and compute the final content before metadata is written for the first time. Let $R_a$ be the reference mapping of non-metadata files, $R$ the complete mapping, and $\rho(m,R)$ the result of rewriting source metadata $m$. If $m$ contains no reference to metadata, then

$$\rho(m,R_a)=\rho(m,R).$$

The premise follows from the format definition, but the implementation does not rely on it blindly. The rewrite phase still computes $\rho(m,R)$ with the complete mapping and skips a file only if the digest equals what was written; otherwise it rewrites the file as before. Before skipping, it also reads the source once more. If another app has edited it since the copy, the file is rewritten from its current content; otherwise cleanup would delete the edited source while the target still has the old content. This extra read was added after the measurements in Section 8, and its effect on the time was not measured. All 1,000 files were skipped in the phone run, and the fallback was never used. The old two-step procedure remains in use when the target is a private folder, when the metadata file replaces an existing one, or when an earlier file failed to copy.

### 6.5 Resumed cleanup

After a kill during deletion, the source folder holds some of the files and the target folder is complete. The first implementation treated this as an ordinary retry. It planned again, entered the copy procedure, tried to read deleted source metadata while rewriting it, rolled back, and stopped after using up its attempts. No data were lost, since the target was complete, but the migration could not finish and the app kept pointing at the old folder with only part of the songs. Forcing the app to stop after 611 songs had been deleted reproduced this on the phone.

If the journal holds complete cleanup receipts, a restart now takes a different path:

![Decisions and steps of the resumed cleanup](./images/saf/resumed-cleanup.en.svg)

<details>
<summary>Steps as text</summary>

```text
Resumed cleanup
  Precondition: the journal holds the original plan; phase is TARGETS_VERIFIED
                or PLANNED; no replacements; every planned source has a
                cleanup receipt
  1. List the source folder completely, then list all files a second time
     Each remaining file, except those on the kept list, must match the plan
     and the copy receipt (name, folder, size, time; the last two > 0);
     otherwise do not take this path
  2. Read every target again according to its receipt and compute SHA-256
       equal                                        → accept
       identifier changed, found by name and equal  → set the content check
                                                      flag, update the receipt
       metadata differs only in sourceModifiedAtMs,
         or is missing under its name               → repair
       any other difference, or a failed query      → stop, delete no source
  3. Repair: the source metadata must still exist; recompute from it; the digest must equal h(s)
     in the receipt; write it, then read all targets again
  4. Write the journal once more to confirm ownership of the request
  5. Check and delete the remaining sources in batches (6.6)
  6. If no deletion failed, write DIRECTORY_COMMITTED, switch the folder
     (changed files kept on purpose are not failures)
```

</details>

Step 1 lists twice because the first listing also parses metadata and takes longer; a change made in the meantime is caught by the second if it shows in size or time, and otherwise only by comparing content. The second listing considers only files in the plan; other new files are neither compared nor deleted. A size of 0 may mean unknown and does not prove that a file is unchanged (I5).

Step 3 deals with what older versions left behind. When their recovery failed, they rewrote target metadata with a different rule for filling in the time, so the content differed in the single field `sourceModifiedAtMs`, and they could leave individual files under a backup name. A repair requires that the corresponding source metadata is still in the old folder; otherwise the migration stops. It also does not accept "looks about right": the digest of the recomputed bytes must equal the digest verified originally, and the existing target may differ only in that one field. An early version merely required "equal apart from the time". Review pointed out that this would accept wrong references, so the original digest became the criterion.

When a target is missing or its identifier is no longer valid, the content check flag is set in the journal before the target is relinked or rebuilt. If the process is killed after the rebuild, the next run cannot see that a target had been missing. A missing target also means that the assumption "nobody has touched the files since they were verified" no longer holds, so deleting a source must compare content from then on, not only size and time.

If the source folder cannot be listed completely for the moment, the journal is kept and the attempt is repeated later. If the remaining files do not match the plan, control returns to the full procedure. If the journal already has kept sources or the content check flag, however, the full procedure would rebuild the journal and lose them, so the migration stops and waits for the user.

### 6.6 Checks before deletion

In an ordinary migration, deletion follows verification directly and sources are not compared one by one again. A resumed cleanup may run hours later, and the user may have edited files in between. Each source is therefore compared with the plan before it is deleted: first name, size and modification time. With the content check flag set, the target's SHA-256 must also still be $h(s)$, and the source's SHA-256 must equal the value recorded during the copy. Older receipts may lack a source digest. Audio, covers and lyrics are copied byte for byte and can be compared with the target digest instead; metadata is rewritten, so it cannot be shown to be unchanged and is always kept. Reading takes time, so the attributes of the target and the source are queried once more afterwards. If the target is gone or has changed, the source is not deleted this time; if the source has changed, it is kept.

The longer the time between check and deletion, the more changes can be missed, while checking and deleting one file at a time is too slow (Section 3.4). The compromise works in waves of up to 64:

![Checks, batch deletion and follow-up for one wave of 64 source files](./images/saf/checked-waves.en.svg)

<details>
<summary>Steps as text</summary>

```text
for each wave W (64 files)
  in parallel: fully check every s ∈ W and look up its MediaStore row
  in parallel: quickly check the unchanged ones again
               (with the content check flag: targets first,
               the source's attributes last)
  B ← files unchanged both times that have a matching row
  one applyBatch deletes B, each deletion conditional on
      name, folder, size and modification time (s) being as checked
  query through SAF which files of B are gone; only a definite "missing" counts
  the rest one by one, 3 tries at most each, deleted only if a check passes:
      files without a row get a quick check first;
      files the batch did not delete, inconclusive quick checks and
      every retry get a new full check
  verdict "changed": add to the kept list, do not delete, do not check again
  verdict "unavailable": do not delete now, report a retryable failure
```

</details>

Three details come from problems found in review or testing.

1. **"Changed" is final.** One version merely removed a changed file from the batch and then checked it again. If the user restored the original size and time at that moment, the file could still be deleted.
2. **Every check ends with a query on the source.** The query closest to the deletion is then the one on the file about to be deleted.
3. **The condition is part of the delete statement.** MediaStore matches size and time in its row, so the deletion has no effect if it already knows that size or time changed. A change with the same size within the same second is not covered. Its row may lag behind the file, which makes this an additional layer and not a substitute for the checks before it. In a sample of 2,001 files, the size and time in the rows all agreed with `stat`.

### 6.7 Progress

A resumed cleanup has its own steps: checking, repairing metadata, checking again, deleting. An early version always showed "Deleting old files, 17 / 4500". While it repaired 608 files, nothing moved for about three and a half minutes, and the tester thought it had frozen. Each step now shows its own count, and the bar does not move backwards. After a kill and restart, progress starts from a stored lower bound, but a stored 100% from the previous run is not carried over.

### 6.8 Windows that cannot be closed

SAF has no compare-and-delete. If the last check ends at $t_c$ and the deletion takes effect at $t_d$, a change made by another app within $(t_c,t_d)$ may disappear together with the file. For a single deletion, the window consists of scheduling, queueing and execution in the provider after the last check; if content is compared as well, the time to read both files is added. A batch also waits for the quick checks of the rest of the wave, partly covered by the condition in the delete statement. A whole batch call took 80 to 130 ms; the actual window of each file was not measured. The same kind of window exists for renames and replacements.

One further guarantee is weaker. A "changed" verdict found within a wave is written to the kept list only after the batch deletion of that wave returns. If the process is killed exactly in between, the verdict is lost and the next run has to judge again. If the change still shows in size or time, the remaining files do not match the plan, the migration returns to the full procedure or stops, and the user may have to start it again. If only the content check reveals it, that file is kept and the rest continues. If the file has meanwhile been restored to its original size and time and the content check is off, the change can no longer be recognized.

### 6.9 Why a kill half-way does not lose songs

This section explains why the invariants of Section 1.4 hold at each point of termination. Again this is an argument, not a formal proof.

**I1 (evidence before deletion).** In the ordinary procedure the order is: all targets pass verification, cleanup receipts are stored, `TARGETS_VERIFIED` is written, backups are removed, sources are deleted. Each step waits until the previous one has been stored successfully. If the process is killed before the receipts are stored, no source has been deleted. If it is killed later, every source has a receipt. A resumed cleanup requires complete receipts and reads all targets again before it deletes anything. When $s$ is deleted, $h(s)$ has therefore been stored. This guarantees that a deletion has evidence behind it. If another app deletes or damages the new file after the verification, the journal cannot bring the content back.

**Running again is safe.** Let the sources not yet dealt with at the start of a recovery be

$$U=\lbrace\thinspace s\in S\setminus K : s\ \text{is still in the old folder}\thinspace\rbrace.$$

As long as recovery stays on the resumed cleanup path, $S$ is the original plan; files that appear later do not belong to it and are not deleted. If control returns to the full procedure, the plan is rebuilt from the folder as it is then. In the first case, each successful deletion, and each decision to keep a file that has reached the journal, removes one element from $U$, and no step adds one unless another app recreates such a file at its old path. If every run deals with at least one file and saves the result, $U$ is empty after finitely many runs. The migration then completes in the first run in which the targets pass verification again and the journal is written.

**The conditions of this argument matter.** Checking the targets again stores no intermediate result and starts from the beginning at each launch. In the last run of Section 8.3, the deletion phase took 32.5 of 58 seconds, and the other 25.5 or so cover startup, listing, checking and the final steps after deletion, which were not recorded separately. A process that is always killed within that time makes no progress. Nothing is lost in that case, but the migration does not finish. Storing the progress and trusting it in the next run would shorten this time, but changes to targets between two runs would then go unnoticed, so it was not done.

### 6.10 Example: killed twice in a row

Suppose the old folder holds one song, four files in total, and the migration has reached the deletion phase.

| Time | What happens | Old folder | Journal |
|---|---|---|---|
| 0 | All four targets pass verification | Audio, metadata, cover, lyrics | `TARGETS_VERIFIED`, 4 cleanup receipts |
| 1 | Killed after deleting audio and cover | Metadata, lyrics | Unchanged |
| 2 | Reopened. Two listings show that the two remaining files match the plan; the digests of all four targets are recomputed and equal the receipts | Metadata, lyrics | Written again to confirm ownership |
| 3 | Before the deletion phase lists the folder again, the user adds a line to the lyrics in a file manager | Metadata, lyrics (edited) | Unchanged |
| 4 | The new listing shows a different size for the lyrics: it goes on the kept list before any deletion starts | Metadata, lyrics (edited) | Lyrics added to the kept list |
| 5 | Killed again after deleting the metadata | Lyrics (edited) | Unchanged |
| 6 | Reopened. The lyrics are on the kept list, so they are neither compared nor deleted; no other file remains, and all four targets pass verification again | Lyrics (edited) | `DIRECTORY_COMMITTED` |

The new folder now has the complete song, with the content it had when it was migrated, and the old folder has the lyrics the user edited. The app does not merge the two, because it cannot tell which one the user wants; the settings page says how many files stayed in the old folder, and access to that folder is not given up. If the edit happens later and is found only by the check within a wave, the kept list is written after that wave's deletion, and a kill exactly in between leads to a different result (Section 6.8).

After time 1, the first implementation would have entered the copy procedure again, tried to read deleted files, failed, rolled back and retried until its attempts were used up. The difference is not whether there is a journal, but whether recovery accepts that deletion has begun.

## 7. Evaluation setup

**Device and data.** OnePlus 15 (Snapdragon 8 Elite Gen 5, 16 GB, Android 17, ColorOS), internal storage, adb over Wi‑Fi. The library was generated by a script and contains no real songs: 1,000 FLAC files, 1,000 metadata files, 1,000 covers and 1,500 lyric files, 4,500 files and about 445 MB in total. Each audio file is much smaller than a real song, so the results reflect the cost of the number of files, not the copying speed of large files. The tests used a build with its own package name and separate test folders.

**Checks after every migration.** The standard procedure compares the SHA-256 of the 3,500 audio, cover and lyric files before and after, confirms that all 1,000 metadata files point to the new folder and none to the old one, and looks for leftover temporary files and backups. A few runs counted differently: the earliest compared 3,502 files, and one repair of an old library compared all 4,500.

**Forced stops.** The process was ended with `am force-stop` in five phases (planning, copying audio, writing metadata, verification, deletion). The app was then reopened and left to continue by itself.

**Deliberate changes.** In the resumed-cleanup tests, scripts also produced two situations: (1) the time field of some target metadata was changed and some targets were renamed to backup names, imitating what older versions left behind; (2) content was appended to 20 source audio files not yet deleted while deletion was running, to see whether they were kept (in one run after 150 files were gone). Some runs also changed file content while restoring size and nanosecond modification time, which attribute checks cannot detect.

**Automated tests.** Host unit tests cover parts of migration, commit, recovery, progress and name locking, with fakes in place of the provider. No automated test runs the complete resumed cleanup end to end; it was tested only on the phone.

**Code review.** GPT-6.3 Astra reviewed the changes statically, round by round. It read the code and ran nothing on the device. Some problems were also reproduced with simulated providers, and the phone tests were run by scripts and by hand. We checked each reported problem against the code, fixed the confirmed ones, recorded open issues and accepted limits, and then submitted the next round.

The table relates the main properties to tests. The numbers are test methods per class; all of them run on the host.

| Property | Test class | Tests |
|---|---|---:|
| Generation and ownership of transfer slots | `DownloadTransferPermitRegistryTest` | 19 |
| Stall detection | `DownloadTransferWatchdogTest` | 5 |
| Order, hedging and cancellation of parallel slices | `AudioDownloadParallelRangeTransferTest` | 23 |
| Resume requests and judging responses | `AudioDownloadTransferPolicyTest` | 19 |
| HLS checkpoint | `AudioHlsResumeStoreTest` | 10 |
| Number and spacing of retries | `DownloadRetryPolicyTest` | 5 |
| Validation before publication | `AudioDownloadPayloadValidationTest`, `FinalizedMp4AudioProbeTest` | 8, 28 |
| Fence for clearing downloads | `PersistentDownloadClearFenceStoreTest` | 9 |
| Ownership of temporary files | `SafRenamedTemporaryOwnershipTest`, `ManagedTemporaryWriteJournalTest` | 9, 7 |
| Create-only writes in private folders | `FileStorageBackendTest` | 12 |
| Commit, replacement and rollback | `ManagedDownloadStorageCommitWriterTest` | 21 |
| File name locks and folding table | `ManagedDownloadTreeMutationLocksTest` | 12 |
| Checking and deleting in waves | `MigrationCheckedWaveDeletionTest`, `ManagedMediaStoreDeleteTest` | 7, 5 |
| Judging whether a source changed | `MigrationSourceExpectationTest` | 5 |
| Metadata repair | `ManagedDownloadMigrationFinalizerRepairTest` | 13 |

## 8. Results

### 8.1 Complete migration

Same phone, 1,000 songs, empty target, no interruption. Phase times come from polling file counts and from logs, with a precision of a few seconds.

| Phase | Previous version (`24621b0b3`) | Lock per file name (`729baa20b`) | Plus metadata written once and incremental receipts (`90fa95c9c`) |
|---|---:|---:|---:|
| Copy audio | 170 s (with metadata) | 63 s (with metadata) | 40 s |
| Copy covers | 90 s | about 37 s | 51 s |
| Copy lyrics | 115 s | about 70 s | 52 s |
| Write metadata | — | — | about 30 s |
| Rewrite metadata, verify, delete, finish | about 340 s | about 134 s | 25 s |
| **Total** | **11 min 50 s** | **5 min 05 s** (5 min 06 s when repeated) | **3 min 18 s** |

An earlier version (`3e1abcb70`) took 11 min 40 s, not materially different from the previous version; both use the folder lock. The first and third columns are single runs. In every run, the hashes of audio, covers and lyrics agreed with those before the migration, and all metadata pointed to the new folder.

Between the second and third columns, the largest change is in the work after copying: it fell from 134 to 146 s (two runs) to 25 s, and every full rewrite of metadata was skipped. Covers took longer in the third column than in the second; the available runs are not enough to say why.

A control program without the app's procedure serves as a rough reference. For the same 4,500 files, writing directly under the final name took about 20 s, and writing a hidden temporary file followed by a rename about 163 s (one run), similar to the app's 173 s of copying. The conditions were not identical. The control program had no journal and no verification, but it called `fsync` for every file, and its cover folder had no `.nomedia`, so the system generated thumbnails at the same time; a planned isolated repetition produced no result. It is therefore not a strict lower bound, but it suggests that commit by rename is an important part of the copying time. Section 9 explains why it was kept.

### 8.2 Continuing after a kill

| Killed during | Version | From starting the migration to final completion | Result |
|---|---|---:|---|
| Planning | `90fa95c9c` | 212 s | All files agree |
| Copying audio (433 copied) | `90fa95c9c` | 287 s | All files agree |
| Writing metadata (347 written) | `90fa95c9c` | 336 s | All files agree |
| 2 s after copying ended (meant to hit verification) | `90fa95c9c` | 388 s | All files agree |
| Deleting sources | `90fa95c9c` | — | **Did not finish** (Section 6.5), no data lost |
| Deleting sources | `d3dc0603f` | 231 s | All files agree |

The times cover the first run, the restart and the continuation. After a kill while writing metadata or verifying, metadata is rewritten with the old two-step procedure, which is slower. This is deliberate: the evidence that the written content is final (`finalizedFromSourceText`) exists only in memory, so it cannot be established after a restart.

### 8.3 Changes to the deletion phase

All rows were killed while deleting source files. Times run from reopening the app to completion.

| Version | Checking | Deleting | Scenario | Deletion phase | Total | The 20 changed files |
|---|---|---|---|---:|---:|---|
| `3f6cd98e3` | Once per wave | Batch | 103 metadata files damaged, changes during deletion | 27.5 s | 63 s | 18 kept, **2 wrongly deleted** |
| `10cd3dcba` | Each file checked, then deleted at once | One by one | Same | 109 s | 148 s | All 20 kept |
| `ed1e1bc00` | Wave checked first, then each file again | One by one | Changes during deletion | 110 s | Not recorded | All 20 kept |
| `9036cf918` | Wave checked, then quick recheck | Conditional batch | 103 metadata files damaged, changes during deletion | 36.7 s | 80 s | All 20 kept |
| `8d26f62e8` | Same, with "changed" as a final verdict | Conditional batch | No damage, changes during deletion | 32.5 s | **58 s** | All 20 kept |

The last four runs deleted between 3,459 and 3,674 files each. In every run, the audio, covers and lyrics not edited by the script passed the hash check. In the last two runs, the count hardly moved for about 12 s while the 20 changed files were being recorded, because each kept file is written to the journal first. A run without changes was not measured. Another app was in the foreground for part of the last run.

The first row is the counterexample to its design. After the check, a file waited for the rest of its wave before it was deleted, and the changes to 2 files made exactly then were lost. In the second row files are handled one at a time and no longer wait for the rest of the wave. All 20 were kept in that run, but the deletion phase took about four times as long. The third row resulted from a wrong diagnosis, described in Section 9.

In one test late at night, ColorOS froze the app after the phone locked, although the migration ran as a foreground service. Deletion stood still for about two hours, continued by itself when the screen came on at 04:52, and completed; 3,691 files were deleted in total, without a failure. In this instance, freezing only delayed the migration.

### 8.4 Libraries left behind by older versions

The stuck state of Section 6.5 was produced with an old version, and the new version was then installed. The old version had changed the time field in 608 target metadata files. Repairing them one at a time ran at about 3.4 files/s, and the screen did not change for about three and a half minutes. In parallel, 235 files took 21 s, about 11 files/s. Sixteen workers are about 3.3 times as fast, so scaling is limited. The two runs differ in number of files and conditions, and the limiting step was not located. In another run 7 targets existed only under backup names, which the first version of the repair could not handle. After rebuilding of missing targets was added (`a8856d949`), all 335 metadata files were restored, in 69 s overall, but 7 old backups and 3 empty temporary files were left behind. Lookup by name and create-only writes were added later and are not covered by this measurement.

### 8.5 Problems found by review

Resumed cleanup and write rollback went through 24 rounds of review; rounds 21, 22 and 24 found no blocking problem in their respective revisions, given the accepted limits of SAF. The main problems fall into the categories below. The numbers list representative rounds, and a round may appear in several categories.

| Category | Example | Rounds |
|---|---|---|
| Insufficient proof of ownership | Taking a file for one's own by size and time; an empty file is a prefix of anything | 1, 2, 7, 16, 17 |
| Unknown treated as no | A failed query taken as a missing file; `File.exists()` also returns false on a read error | 3, 4, 5, 6, 18, 19, 20 |
| Too long between check and action | Checking once and then deleting in 20 batches; a retry relying on an old verdict | 2, 3, 10, 11, 12, 13, 23 |
| Evidence not made durable | The fact that a target was rebuilt existed only in memory; the kept list was written after deletion | 5, 6, 8, 9, 14, 15, 17 |
| Recovery paths overwriting each other | Verified targets rewritten, or the content check flag lost, after resumed cleanup returned to the full procedure | 4, 6, 9 |

Many of these problems arose where the handling of one failure fails again, for example when a query fails during rollback or the process is killed during recovery. Such paths rarely run in normal use and have to be constructed deliberately.

### 8.6 Time to scan

Same phone, 1,000 songs, 4,500 files, internal storage. The refresh scan is timed by the app's own log, from preparing the scan to having the list of songs, without publishing and saving.

| Situation | Version | Time |
|---|---|---|
| Background scan after a cold start | `24621b0b3` | 1,302, 1,160, 668, 1,852 ms |
| Background scan after a cold start | `3e1abcb70` (older) | 941, 1,631, 1,480 ms |
| Folder chosen for the first time, all 1,000 metadata files read | `24621b0b3` | 4,608 ms, plus 1,151 ms of preliminary checks (one run) |
| First scan after the folder was rewritten, and another right after it | `3e1abcb70` | 3,324 ms, 992 ms (one run) |

The ranges of the two versions after a cold start overlap, and no difference can be seen. #1072 does not change the main path for scanning the downloaded library, and the scan was not measured again on that version. The list on screen is first shown from the saved library, but the time from tapping the icon to seeing the list was not measured.

**Estimate for the first approach.** `7cfc2c9a8` lists with `DocumentFile.listFiles()` and then reads the name, type, size and modification time of each file, one query per attribute. In Section 3, `findFile` costs about 1.87 ms per child and `listFiles` about 0.44 ms. Taking the difference of 1.43 ms as an approximation of the cost of reading one name, and assuming the same cost for all four attributes,

$$4500\times(0.44+4\times1.43)\ \text{ms}\approx 27.7\ \text{s}.$$

Finding the cover and lyrics folders, opening 1,000 metadata files and building the list of songs are not included, so this cannot be divided by the complete scans in the table above. This version requested such a scan after every finished download, and requests could be merged. Before writing, it also looked for existing names: `findFile` for the audio, then another listing with every name read one by one, then `findFile` for the metadata, which amounts to three complete passes over a root folder of 2,000 children if no matching name is found early. At about 4.6 s per pass for 2,000 children (Section 3.1), this is about 14 s. Together they give about 42 s, without the lookups for cover and lyrics. All of this is an estimate and was not run.

**Repetition that remains.** One cold start of `24621b0b3` recorded 4 rebuilds of the folder snapshot, taking 1,187, 2,330, 1,791 and 1,576 ms, 6.9 s in total, each reusing all 1,000 metadata results. These are timings of the snapshot rebuild and start and end at different points from the refresh scans in the table. Different startup steps request a forced refresh one after another without overlapping, so the merging of Section 5.10 does not apply. The older version has no corresponding log, so no comparison is possible. Sharing one listing among these steps is a clear improvement, but it affects the order of recovery at startup and has not been implemented.

### 8.7 Migration: three generations and the changes in this round

![Differences between the first approach, the previous version and this version](./images/saf/evolution.en.svg)

| Aspect | First approach | Previous version | This version |
|---|---|---|---|
| Looking up existing names | Scans a folder at least once for every file written | Indexes the names in the target folders in advance | Same as the previous version |
| Copying | One at a time | Up to 8 in parallel; commits within a folder queue | Up to 8 in parallel; eligible different names commit at the same time |
| Addresses in metadata | Not updated, still point to the old folder | Copied unchanged, then rewritten in parallel with queued commits | Written once if eligible |
| Evidence for deleting sources | No error while copying any file | SHA-256 computed while copying, length checked, target digests saved before deletion | Same; after an interruption, targets are verified against these digests and sources are checked for changes |
| Killed half-way | No progress record; a partly written file remains | Copying can continue; a kill during deletion did not finish in the test | Continued in all five phases tested |
| 1,000 songs | Over 2 hours (estimate, Section 3.7) | 11 min 50 s | 3 min 18 s |

![Duration of a complete migration in three versions](./images/saf/migration-time.en.svg)

Faster ways of writing exist. A reference program that uses no temporary files, no journal and no verification writes the 4,500 files in about 20 s (Section 8.1). The price is that after a kill it cannot tell which files are complete, or which are its own. The aim is therefore not speed alone, but as much speed as possible for a process that may be killed at any time.

![Five problems, the change made for each, and the measured result](./images/saf/problems.en.svg)

| Problem | Cause | Before | This version | Details |
|---|---|---|---|---|
| Changing the folder is still slow | Commits within a folder queue; metadata is written twice | 11 min 50 s for 1,000 songs | 3 min 18 s | 5.8, 6.4, 8.1 |
| Killed while deleting old files, the migration did not finish in the test | After a restart it entered the copy procedure again and did not handle deleted sources correctly | Stopped after using up its retries, still pointing at the old folder | Finished 58 s after reopening | 6.5, 8.3 |
| Old files just edited by another app may be deleted with the rest (one development version) | Too much time between check and deletion | 2 of 20 edited files were deleted | All 20 kept | 6.6, 8.3 |
| Checking and deleting one file at a time is too slow (one development version) | With 16 concurrent tasks, one file still completed only every 30 ms or so | 110 s for about 3,650 files | 33 to 37 s | 3.4, 6.6 |
| Progress does not move for a long time | The overall count kept showing copied files during later steps | Stuck at "17 / 4500" for about 3.5 min | Each step has its own count; the repair rate rose from about 3.4 to about 11 files/s | 6.7, 8.4 |

The "2 of 20" and "110 s" figures come from development versions that were never released. Most of the reduction from 11 min 50 s to about 5 minutes comes from parallel commits. Writing metadata once and the improved copy records were added together and brought about 5 minutes down to 3 min 18 s. Their separate contributions were not measured.

## 9. Negative results and abandoned approaches

| Approach | Motivation | Problem found | Current design |
|---|---|---|---|
| Write directly under the final name after recording the intention | The control program wrote 4,500 files in about 20 s, about 8 times as fast | An intention proves only that a write was planned, not that the file is ours. If another app creates an empty file of that name after a kill, recovery would delete it. Rejected in review; the code was withdrawn | Temporary file plus rename |
| Prove ownership by "content is a prefix of the source" | A partial file must be a prefix | An empty file is a prefix too, so an empty file just created by someone else would be deleted; after power loss the remains may not be a prefix at all | Requires a matching identity and a strict prefix, FileRoot only |
| Place `.nomedia` in the folder while copying | Pause the system media scan and reduce interference | One run of the control program took 379 s to copy and another 47 s to remove `.nomedia`; a second took 28 s and 13 s. Too variable | Not used |
| Check 64 files first, then delete them one by one | Reads and deletions were thought to block each other | Deletion still took 110 s. The more likely cause is that each single call costs about 30 ms | Conditional batch deletion |
| Check only once per wave | Fewer reads | 2 of 20 changed files wrongly deleted | Quick recheck before the batch |
| Return to the full procedure when resumed cleanup finds a change | Reuse existing code | Deleted sources can no longer take part in the reference mapping, which corrupts verified targets | Files found changed after resumed cleanup has begun stay in the old folder and the rest completes |
| Accept "equal apart from the time" in repairs | Compatibility with metadata rewritten by older versions | Accepts wrong references | The recomputed digest must equal the one verified originally |

On the `.nomedia` row: between runs of the control program, the system media service was still processing files from the previous run, and times could differ more than tenfold. These data show only that there was no stable gain, not that the approach is necessarily slower.

## 10. Limitations and threats to validity

- One phone, one system, internal storage. SD cards, USB storage, cloud document providers and the MediaProvider of other vendors were not tested. Batch deletion is enabled only for the system's external storage provider; other providers take a slower path that was not measured.
- Downloading has no before-and-after timing under equal conditions. Adding a single song, importing local music and the time from tapping the icon to seeing the list were not measured. The figures for the first approach are estimates; it was not run.
- The scan figures come from logs of `24621b0b3` and older versions. #1072 does not change scanning, and it was not measured again afterwards. Listing the folder 4 times per cold start remains unsolved (Section 8.6).
- One or two runs per migration configuration (three for the single operations in Section 3.1) and no confidence intervals. The phone was in everyday use and background load was not controlled.
- The three columns in Section 8.1 come from successive development versions. The third contains two changes whose contributions cannot be separated.
- The figures in Section 8 were measured on `8d26f62e8` and earlier commits. `37118248e` merged master and split long functions and files afterwards. Review and unit tests found no change in behaviour. After a review, `08368a6a2` added another read of the source metadata before the rewrite and another query of the attributes after the content check. Neither commit was measured again on the phone.
- A review after the merge of #1072 found two further gaps. An ordinary resume deletes the originals in batches after checking all targets and did not confirm the targets again before deletion, so a target lost or changed in between went unnoticed; and on storage without hard links, an empty file of unprovable origin occupied its name indefinitely (Section 5.6). [#1074](https://github.com/cwuom/NeriPlayer/pull/1074) confirms the targets before each batch and renames the empty file aside without deleting it. As of 2026-12-22 the fix is not merged and has not been measured on the phone.
- The library is synthetic and its files are small. Audio in real libraries ranges from a few to tens of megabytes, so copying would depend more on storage bandwidth.
- SAF writes do not use `fsync`. Killing the process does not affect data already written, but a power loss or kernel crash may lose the most recent content. The digests in cleanup receipts come from bytes read during the copy or from reading again; a read may be served by the page cache and does not prove that the data reached the disk.
- For audio newly written in the first run, verification uses the source digest computed during the copy and does not read the target again; only a resumed run does. If a provider silently corrupts data while writing, the first run may not notice.
- The windows in Section 6.8 cannot be closed on SAF.
- The reviewer is a language model, not a human expert, and nothing was verified formally. There is no automated test with random fault injection. Tools such as ALICE [1] target local file systems and cannot be applied to SAF directly.
- Deletion in an ordinary migration does not compare each source again; only resumed cleanup does. A change made to a source in the minutes between copy and deletion is lost.

## 11. Reproducibility

The code and unit tests are public. The relevant tests run with:

```bash
./gradlew :download:logic:testDebugUnitTest --tests '*TreeMutationLocks*' --tests '*MediaStoreDelete*'
./gradlew :download:runtime:testDebugUnitTest --tests '*Migration*' --tests '*StorageBackend*' --tests '*CommitWriter*'
```

The figures in Sections 3 and 8 come from an unpublished experiment log. The measurement programs and the script that generates the library are not public yet. A new measurement should state the device, system version, storage type, number of files and total size, and should wait for the system media service to become idle before each run; in back-to-back runs, the later one can be more than ten times slower.

A similar feature in another project needs at least the following: judge ownership by identifier, not by name (Section 5.5); store evidence for every target before deleting the first source (Section 6.2); distinguish "missing" from "unavailable" (Sections 5.7 and 6.5); and handle a kill during recovery itself. Locking by file name and batch deletion serve speed and can be added later. Both introduced data safety problems at first (Sections 5.8 and 8.3), so adding them requires a new look at name aliases, ownership and the time between check and deletion.

## 12. Timeline

| Date | Event |
|---|---|
| 2026-03-24 | SAF download folder, commit `7cfc2c9a8` |
| 2026-07-03 | Resumable downloads and network recovery, commit `721c228fc` |
| 2026-07-09 | Fewer SAF queries, faster indexing and finalization, commits `e8d5d79ec`, `199bd1007` and others |
| 2026-09-25 | Background migration job and recovery, [#396](https://github.com/cwuom/NeriPlayer/pull/396) |
| 2026-10-07 | Upgrade from older versions and download stability, [#499](https://github.com/cwuom/NeriPlayer/pull/499) |
| 2026-11-16 | Library snapshots are streamed at startup, so large libraries no longer exhaust memory, [#667](https://github.com/cwuom/NeriPlayer/pull/667) |
| 2026-12-06 | Parallel slices for YouTube Music, [#873](https://github.com/cwuom/NeriPlayer/pull/873) |
| 2026-12-18 | Automatic refresh of local music sources, [#975](https://github.com/cwuom/NeriPlayer/pull/975) |
| 2026-12-21 | Measurements begin; lock per file name, metadata written once, resumed cleanup |
| 2026-12-22 | Conditional batch deletion; `8d26f62e8` passes on the phone; [#1072](https://github.com/cwuom/NeriPlayer/pull/1072) |

## Appendix A: Parameters

The last column distinguishes three origins: measured (data in this article), derived (follows from another constraint) and judgement (a reasonable value, with no comparison made).

| Parameter | Value | Origin |
|---|---|---|
| Songs downloaded at once | 6 by default, 8 at most | Judgement |
| Audio commits at once | 2 | Judgement |
| Stall | 30 s without network activity, checked every 1 s | Judgement |
| Synchronization interval of direct transfers | 1 MiB or 500 ms | Judgement: a balance between retransmission and the number of synchronizations |
| Parallel slices | 4 requests, 512 KiB each, window of 8 | Window derived from 4 MiB of data, the rest judgement |
| Hedging | A free connection, and an elapsed time of at least 1.5 s and the median $m$; without any byte received, at least $2m$; otherwise an estimated remaining time above $2m$; once per slice | Judgement |
| Keeping staged files | 7 days | Judgement |
| Automatic retries | Stop after 8 / 6 / 3 failures; longest actual wait 64 s (formula capped at 300 s) | Judgement |
| Folder queries | 4 threads, 10 s timeout | Judgement |
| Cache of names in a folder | 60 s for writes, 2 s for ordinary listings | Judgement |
| Reading metadata and building songs during a scan | 4 in parallel each | Judgement |
| Target duration of a scan | 3 s; a longer scan is logged as a warning | Judgement |
| Shards of the fast index | 32 | Judgement |
| Delay before the library is written to the database | 1.2 s after the last change | Judgement |
| Importing local music: show first, read tags later | Above 256 songs; up to 24 tag reads in parallel | Judgement |
| Automatic refresh of local music | At least 20 s apart; waits 0.3 s (pages) or 3 s (media library) after a change | Judgement |
| Striped locks | 64 | Derived: at least one collision among 8 threads has a probability of about 0.37 and affects only speed |
| Length of names that may commit in parallel | At most 200 bytes | Derived: 255 minus the 45 extra bytes of a backup name, with some reserve |
| Parallel copies in a migration | 8 with SAF, 16 for private folders | Judgement; the microbenchmark compared 1 and 8 threads and the control program that creates files directly also 16, but complete migrations were not compared |
| Parallel source deletions | 16 | Judgement; single deletions still completed only every 30 ms or so (Section 3.4), and other degrees of concurrency were not compared |
| Copy receipts per batch | 16 | Judgement: after a kill, the unsaved batch and the files in progress are registered again |
| Files per checked wave | 64 | Measured to work; other sizes were not compared |
| Attempts to delete one file (resumed cleanup) | 3, with 50 and 100 ms between them; the file may have been in one batch deletion before | Judgement |

## Appendix B: Fields of the migration journal and receipts

They are defined in [`ManagedDownloadMigrationModels.kt`](../../modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/storage/migration/plan/ManagedDownloadMigrationModels.kt). `sourceContentCheckRequired` and `retainedSourceReferences` were added by #1072.

| Record | Fields | Use |
|---|---|---|
| Journal | `workId`, `fromDirectoryUri`, `toDirectoryUri` | Which migration it belongs to |
| | `phase` | `PLANNED`, `TARGETS_VERIFIED`, `DIRECTORY_COMMITTED` |
| | `version` | Journal version, now 2; decides whether the number of sources can be trusted |
| | `sourceEntries`, `sourceEntriesComplete`, `sourceEntryCount` | The planned sources ($S$), whether this list is complete, and their number |
| | `deletedSourceAudioCount`, `cleanupComplete` | Source audio files confirmed as gone, used for the lower bound on audio files; whether cleanup has finished |
| | `targetNamesByReference` | Target name of each source |
| | `replacements`, `backupNamespace` | Existing files to be replaced, and how their backups are named |
| | `cleanupReceipts` | Cleanup receipts |
| | `retainedSourceReferences` | The kept list ($K$) |
| | `sourceContentCheckRequired` | The content check flag |
| Source entry | Identifier, name, subfolder, size, modification time, creation time and its origin | Deciding whether a source still matches the plan |
| Copy receipt | Source identifier, name, subfolder, size, time, creation time and `sourceDigest` (optional); target entry and `verifiedTargetDigest` (optional); `createdNew`; `sourceAuthoritative`; `replacementBackup` | Avoiding repeated copies; telling new files from replacements during a rollback |
| Cleanup receipt | Source identifier, name, subfolder and creation time; target entry; `targetDigest` | $h(s)$, the precondition for deleting a source |

`createdNew` is easy to overlook. A rollback may delete only targets created by this run. If a target existed before, deleting it would lose a file of the user's, and its backup must be restored instead. If the source is already gone, `sourceAuthoritative` and the backup also decide whether the target is kept, verified or rolled back.

## References

1. T. S. Pillai, V. Chidambaram, R. Alagappan, S. Al-Kiswany, A. C. Arpaci-Dusseau, R. H. Arpaci-Dusseau. [All File Systems Are Not Created Equal: On the Complexity of Crafting Crash-Consistent Applications](https://www.usenix.org/conference/osdi14/technical-sessions/presentation/pillai). OSDI 2014, pp. 433–448.
2. C. Mohan, D. Haderle, B. Lindsay, H. Pirahesh, P. Schwarz. [ARIES: A Transaction Recovery Method Supporting Fine-Granularity Locking and Partial Rollbacks Using Write-Ahead Logging](https://doi.org/10.1145/128765.128770). ACM TODS 17(1), 1992, pp. 94–162.
3. Android Developers. [Access documents and other files from shared storage](https://developer.android.com/training/data-storage/shared/documents-files). Accessed December 2026.
4. Android Developers. [DocumentsContract](https://developer.android.com/reference/android/provider/DocumentsContract). Accessed December 2026.
5. Android Open Source Project. [Scoped storage](https://source.android.com/docs/core/storage/scoped). Accessed December 2026.
6. R. Fielding, M. Nottingham, J. Reschke. [RFC 9110: HTTP Semantics](https://www.rfc-editor.org/rfc/rfc9110). 2022. See Section 13.1.5 for `If-Range` and Section 14.4 for `Content-Range`.
7. J. Dean, L. A. Barroso. [The Tail at Scale](https://doi.org/10.1145/2408776.2408794). Communications of the ACM 56(2), 2013, pp. 74–80.
8. J. D. C. Little. [A Proof for the Queuing Formula: L = λW](https://doi.org/10.1287/opre.9.3.383). Operations Research 9(3), 1961, pp. 383–387.
9. G. Candea, A. Fox. [Crash-Only Software](https://www.usenix.org/conference/hotos-ix/crash-only-software). HotOS IX, 2003.
10. C. Gray, D. Cheriton. [Leases: An Efficient Fault-Tolerant Mechanism for Distributed File Cache Consistency](https://doi.org/10.1145/74850.74870). SOSP 1989, pp. 202–210.

This article is licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/); see Section 6 of [resource origins and licence scope](./resources-and-licensing_EN.md).
