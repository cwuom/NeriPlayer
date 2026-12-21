[English](./saf-download-storage_EN.md) | [中文](./saf-download-storage.md)

# Download Storage and Resumable Folder Migration on Android's Storage Access Framework

> **Summary**　An Android app without all-files access reads and writes a folder chosen by the user through the Storage Access Framework (SAF). SAF has no transactions and no "replace or delete only if unchanged" operation, and a provider may change file names. This article describes how NeriPlayer implements downloads, storage and folder migration on that interface, with the goal that the process can be killed at any step and continue later, and does not delete or overwrite a file it cannot prove to be its own. Section 6.8 states where SAF prevents this from being achieved completely. Files are written to a temporary document and committed by renaming. The digest of every target is journaled before the first source file is deleted. If the process is killed while sources are being deleted, each remaining source is checked again when the migration continues, and a file that fails the check stays where it is. On the internal storage of one phone, migrating 1,000 songs (4,500 files) went from 11 min 50 s to 3 min 18 s. After a kill during source deletion, reopening the app finished the migration in 58 s; previously this case could not finish. These figures come from one phone with one or two runs per migration configuration. SD cards and third-party providers were not tested.

| Item | Content |
|---|---|
| Document version | 1.0, 2026-12-22 |
| Code described | The branch of [#1072](https://github.com/cwuom/NeriPlayer/pull/1072), commit `37118248e` (not merged at the time of writing). The transfer part in Section 4 is the same as in master `4acc033cb`; that PR does not change it |
| First implementation | SAF download folder: 2026-03-24, commit [`7cfc2c9a8`](https://github.com/cwuom/NeriPlayer/commit/7cfc2c9a8); folder migration: same commit; background job and recovery after interruption: 2026-09-25, [#396](https://github.com/cwuom/NeriPlayer/pull/396); resumable downloads: 2026-07-03, commit [`721c228fc`](https://github.com/cwuom/NeriPlayer/commit/721c228fc) |
| Main code | [`modules/download/logic`](../../modules/download/logic/) (rules) and [`modules/download/runtime`](../../modules/download/runtime/) (execution, storage, migration) |
| Author | cwuom |

## Abstract

This article addresses an engineering problem: how to write and move many files safely on a storage interface that offers only single-file operations, has high latency and can be modified by other apps at the same time, when the process may be terminated at any moment.

The system has three layers. The transfer layer writes network data to app-private staging and uses durable checkpoints and strong validators to decide whether a download can resume. The storage layer commits a song's audio, metadata, cover and lyrics to the user's folder. Replacing one file takes five steps (temporary file, rename to backup, rename to target, confirm, delete backup), and rollback touches only documents whose identifiers prove that this write created them. The migration layer copies the whole library between two folders, with a journal that divides the work into phases: no source is deleted before every target has been verified, and after that point the migration only moves forward.

For the library of small files used here, fewer provider calls and less waiting in line shortened the migration considerably. In a microbenchmark, removing the folder lock from the commit steps raised the throughput of new files from about 14 to about 48 files/s; in the app, a lock per file name reduced the complete migration from 11 min 50 s to 5 min 05 s. Replacing one-by-one deletion with a conditional batch reduced the deletion phase for about 3,650 source files from about 110 s to about 37 s. The article also records rejected designs, including writing directly under the final name, which was faster but could not prove who owned a file.

The building blocks, such as write-ahead logging, commit by rename, content digests and striped locks, are established techniques [1][2]. The work here lies in applying them to the constraints of SAF and in reporting measurements and failures. No systematic search for similar systems was made, and no novelty is claimed.

## 1. Problem and constraints

### 1.1 Why SAF

Since Android 11, an app without all-files access generally cannot read or write arbitrary paths on shared storage directly. To place music where the user wants it, such as a folder under `Music/`, an SD card or storage offered by another app, the app asks the user to grant a folder in the system picker. It receives a tree URI of the form `content://` and operates on the documents in it through `DocumentsContract` [3]. Requests for internal storage are handled by the system's ExternalStorageProvider and reach the actual file system through MediaProvider and FUSE [5]. Every create, rename, query and delete is a cross-process call.

App-private storage has none of these restrictions and is much faster, but it is deleted when the app is uninstalled and is invisible to other players and file managers. Both locations are therefore supported, as `FileRoot` and `TreeRoot` in the code.

### 1.2 What SAF does and does not guarantee

| Operation | What can be relied on | What cannot |
|---|---|---|
| `createDocument` | Returns the URI of the new document | That the name equals the request: on a clash, the provider on the test phone produces `f00000 (1).bin` without an error; illegal characters and long names may also be changed |
| `renameDocument` | Returns the document's URI on success; the documentation states that the identifier may change, which invalidates the old URI [4] | Uniform behaviour when the target name is taken; replacing an existing file |
| `deleteDocument` | Reports success or failure | "Delete only if the content is still this" |
| Query of children | Name, identifier, size and modification time in one call | That the result is complete: `EXTRA_LOADING` means it is still loading. The size may be unknown; migration treats any non-positive size as insufficient proof that a file is unchanged |
| Output stream | Content is readable after closing | Durability across power loss: the SAF write path does not call `fsync` |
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
- **I2 (never delete other people's files)**　Rollback and recovery delete only documents proven to have been created by this operation. Without proof the document is kept. The exception is the cleanup of leftover backups, which recognizes them by their name pattern without checking the origin of each one (Section 5.4).
- **I3 (never overwrite unknown content)**　A replacement applies only to a target identified beforehand. If the name was free, the write may only create, not replace.
- **I4 (changed means kept)**　If $s$ is found to differ from what was copied, it is kept. This verdict is not reconsidered in the same run.
- **I5 (unknown is not no)**　A failed query, an incomplete listing or an unknown size never counts as "missing" or "unchanged". The lookup step of an ordinary write does not fully meet this yet (Section 5.7).

I1 is meant to prevent the loss of songs, I2 to I4 protect the user's own files, and I5 keeps the first four from failing through a wrong judgement. Section 6.8 states how far I4 can be achieved on SAF.

## 2. Background and related work

**Write-ahead logging** makes an intention or evidence durable before an irreversible action, and recovery uses the log to decide whether to continue or undo [2]. The migration journal follows this principle but does not record before and after images of each step. The source files themselves are the data from which work can be redone, so the journal holds only the phase, the plan and the digest of each target.

**Commit by rename** writes a temporary file and makes it appear under its final name with one rename, so readers never see half a file. ALICE and related work show that whether this is crash-safe depends on the order in which data become durable [1].

**Bulk interfaces.** Android's documentation states that shared storage is accessed through FUSE since Android 11, that apps listing or deleting many files are affected most, and that they should use the bulk interfaces of the content provider [5]. The measurements in Section 3.4 agree with this.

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

### 3.2 Two ways to find a file

Fitting $T(n)=a+bn$ to the medians gives a slope of about 0.35 ms per child for one listing ($R^2=0.95$) and about 1.9 ms per child for `DocumentFile.findFile` ($R^2=0.995$). The difference comes from the implementation: `findFile` fetches all children and then queries the name of each one, which adds a cross-process call per child, whereas a query written by the app returns every needed column at once.

If $m$ files are looked up by name one at a time, the total time is about

$$T_{\text{find}}(m,n)\approx b_f\,m\,\bar n,\qquad \bar n\approx n/2,$$

where $\bar n$ is the average number of children inspected. For $m=n=4000$, stopping half-way on average still takes $1.9\times 4000\times 2000$ ms, about 4.2 hours. Listing the folder once and building an index in memory takes about 1.4 s. This reuses the slope measured for the last child and is only an order of magnitude; `findFile` fetches all children every time, so the real time would be longer. The project therefore never calls `findFile` in a loop and keeps it only as a fallback.

### 3.3 Operations that do not depend on folder size

Querying by identifier, creating, writing, renaming and deleting are nearly independent of the number of children. A rename or delete takes about 30 to 40 ms, several times the cost of creating and writing a small file. One replacement needs two renames, one delete and several queries, more than 100 ms on a single thread. Reducing the number of renames and deletes is worth more than faster reads and writes.

### 3.4 Gain and limit of concurrency

A second microbenchmark ran the app's commit steps with 8 threads in a folder of 2,000 children, with and without one lock around the commit (64 files each, one or two rounds).

| Commit | Median per file, no lock | Throughput, no lock | Median per file, folder lock | Throughput, folder lock |
|---|---:|---:|---:|---:|
| Create (query, rename, confirm) | 161 ms | 48 files/s | 582 ms | 14 files/s |
| Replace (two renames, confirm, delete backup) | 489 ms | 16 files/s | 1,579 ms | 5 files/s |

Little's law $L=\lambda W$ serves as a rough consistency check; strictly, $W$ is a mean, for which the median stands in here. Assuming that the mean number in flight equals the number of threads, $L=8$, and without a lock, $\lambda=8/0.161\approx 50$ files/s, close to the measured 48. With the lock, $8/0.582\approx 14$ also agrees. With the lock, one file completes every 71 to 77 ms on average; compared with the result without it, this points to the folder lock as the main bottleneck.

Deletion behaves differently. With one `deleteDocument` call per file, each file still costs about 30 ms on average even with 16 concurrent tasks, the same as a single call measured alone. With the 30 ms measured separately in Section 3.1, 3,654 files need $3654\times 30\ \text{ms}\approx 110$ s, and the deletion phase of a real migration, checks included, also took 110 s. This suggests that the provider largely serializes deletions internally. It is an inference from timing; the provider's locks were not inspected. One MediaStore `applyBatch` that deletes 64 files takes 80 to 130 ms, or 1 to 2 ms per file.

### 3.5 Consequences for the design

1. Do not list folders inside per-file loops. List once and then work by identifier; list again only when the state must be confirmed anew, as in recovery.
2. Commit different file names in parallel, but only names proven not to affect each other (Section 5.8).
3. Do not write twice what can be written once (Section 6.4).
4. Delete in batches, but not at the price of skipping checks (Section 6.6).

## 4. Download pipeline

### 4.1 Operation state machine

Each download has a durable record (an operation) in the Room database. The task list on screen is a projection of it. The main states are shown below; a few queueing states, such as waiting for a host or for a storage change, are omitted.

```mermaid
stateDiagram-v2
    [*] --> QUEUED
    QUEUED --> RUNNING
    RUNNING --> COMMITTING: transferred and validated
    COMMITTING --> CORE_COMMITTED: audio and core metadata stored
    CORE_COMMITTED --> ASSETS_ENRICHING
    ASSETS_ENRICHING --> COMPLETED: final file published
    QUEUED --> RETRYABLE
    RUNNING --> RETRYABLE: network error, stall, process restart
    COMMITTING --> RETRYABLE
    RETRYABLE --> RUNNING: backoff elapsed
    RETRYABLE --> INVALID: retries exhausted
    RUNNING --> CANCEL_REQUESTED
    RETRYABLE --> CANCEL_REQUESTED
    CANCEL_REQUESTED --> CORE_COMMITTED: commit happened before the cancel
```

`CORE_COMMITTED` is the dividing line. A failure before it returns to `RETRYABLE` and keeps the downloaded part in staging if it can still be verified. After it the audio is safe, and a failure affects only the cover, lyrics and tags; the operation can stop at `DEGRADED_COMPLETE` and be completed later. If a cancel request arrives after the commit, the commit wins, so there is never a file on disk whose record says "cancelled".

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

**Local bytes.** The progress checkpoint is written only after `fsync`. If the file is longer than the checkpoint on recovery, it is first truncated to the checkpoint, because the excess may exist only in the page cache or be half written. Direct transfers synchronize every 1 MiB or 500 ms, so a kill costs at most that much retransmission, provided the remote file is unchanged and resuming is possible.

**Remote file.** Equal length does not mean equal content. A direct transfer therefore resumes only if a strong ETag was saved, and sends `If-Range` with it. Without a strong ETag it starts from the beginning. The HTTP specification requires a strong comparison for `If-Range`, and the server should return the full content if the condition fails [6].

```text
Resume (direct transfer)
  n ← length of working file; c ← checkpoint
  if n > c: truncate to c; n ← c
  if the address refers to another resource, or there is no strong ETag:
      delete the partial file, send a plain request, done
  if n = 0: send a plain request, done
  request Range: bytes=n-, If-Range: ETag, Accept-Encoding: identity
  206: Content-Range starts at n, the ETag matches the record, a known
       body length equals the range, a recorded total is the same → append
       otherwise delete the partial file and start again
  200: delete the partial file and take the full content
  416: complete only if "bytes */N" and N = n = file length
       otherwise delete the partial file and start again
```

There are two other transfer modes.

| Mode | Used for | Basis for resuming |
|---|---|---|
| Chunked range | googlevideo addresses; parallel if the address carries `lmt` and `clen`, with 4 threads and 512 KiB slices | `itag`, `lmt` and `clen` replace the ETag. Slices queue in memory and are appended and synchronized strictly in order, so the file is always a prefix |
| HLS | Segmented playlists | A checkpoint follows each written and synchronized segment: playlist digest, next segment index, number of durable bytes, SHA-256 of the durable prefix |

HLS recomputes the SHA-256 of the prefix when it resumes and starts again if anything differs. The parallel mode does not write files with holes. Slices that arrive out of order cost memory, bounded by a 4 MiB window. In return all three modes keep the same property: the working file is a contiguous prefix of the correct result. Whether to continue from its end is then decided by the evidence of each mode.

### 4.5 Retries

One execution makes up to 6 attempts with pauses of 1, 2, 4, 5 and 5 seconds, 17 seconds in total, to ride out short disturbances. If it still fails, the operation becomes `RETRYABLE`. For failures that count, the wait after the $k$-th one is

$$d_k=\min\left(2^{k-1}\ \text{s},\ 300\ \text{s}\right).$$

Automatic retries stop once the number of failures reaches a limit: 8 for transient network errors, 6 for general errors, stalls and storage errors, 3 for missing sources and integrity errors. Having no network and waiting for Wi‑Fi do not count (the latter has no timer either and waits for the network to change), since a long time offline would otherwise use up every attempt. Integrity errors are not retried within the same execution, because an immediate retry would probably give the same result.

### 4.6 Validation before publication

After the transfer the file must be non-empty, have the expected size, match the MD5 if the source provides one, decode to the expected duration, and keep its size while being inspected.

A file that is too small always fails. A small excess is tolerated because some servers declare slightly less than they send. The tolerance for duration is

$$\tau(e)=\min\left(\max\left(1000,\ \left\lfloor\tfrac{e}{200}\right\rfloor\right),\ 2000\right)+1000\cdot[\,e\bmod 1000=0\,]\quad(\text{ms}),$$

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

Whether a song exists is decided by the actual folder listing. Whether it is complete is decided by the completion flag in `.npmeta.json`. The database and the index can both be lost and rebuilt by scanning the folder. References inside the metadata are absolute, however, so they may break if the folder is copied elsewhere with a file manager instead of the app: while preparing the tests, a copied library scanned as 0 songs until its references were rewritten. Changing folders should go through the migration in the app.

### 5.2 Commit order for one song

1. Reserve a unique final name, write pending metadata into `.tmp/` and read it back.
2. Write the audio from private staging into `.tmp/`.
3. Mark the audio as committed and update the database.
4. Write cover and lyrics in parallel, then the tags embedded in the audio.
5. Write the metadata with the completion flag.
6. Publish the audio from `.tmp/` to the root, verify it and update the ledger.

The audio appears under its final name last, so step 6 is the only point at which another player could see an unfinished file. This step copies rather than moves, because not every provider supports moving between folders. During the copy the final name refers to a file that is not complete yet. A "publication pending" flag in the metadata keeps this app from treating it as a finished song, but other apps do not see the flag. A receipt (source, target, owner, SHA-256) is stored before the copy starts. After an interruption the target is rewritten only if every item matches; otherwise the audio is kept and waits for recovery.

### 5.3 SAF write protocol for one file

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
    provider cannot rename, E absent: create x directly and copy from T
    provider cannot rename, E exists: report unsupported, leave E alone
  release commitLock
  success: temporary-file journal ← remove T
  failure or cancellation: reconcile with the journal, delete only what is confirmed to be T
```

The temporary file is written outside the lock. If the provider can rename, only queries, the content guard, renames, confirmations and the deletion of the backup remain inside; otherwise the copy of the whole file is inside as well. Confirming the name after a rename is essential: the provider may turn `x.lrc` into `x (1).lrc`, in which case the write succeeded but did not produce the file the caller asked for. It is also the fallback for an incomplete listing: if the listing missed x, a provider that avoids the clash or reports an error makes the write fail and roll back. A provider that silently overwrites on rename would not be caught here. How providers behave in this case was not tested specifically.

### 5.4 Crash points

Suppose a replacement is killed at one of these points:

| Killed | State of the user's folder | Recovery |
|---|---|---|
| While writing the temporary file | Old file intact, one extra temporary file | Deleted at startup according to the journal, only if its name still carries this write's random token |
| After the old file became the backup | Name x is missing; backup and temporary file exist | Startup deletes the temporary file; the next write to x by name restores the backup if there is only one, and stops if there are several |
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

Rebuilding a missing file requires that the name is still free. On SAF the caller first establishes that the name is free; the write then performs one rename and confirms the resulting name. If the name is taken, the provider reports an error or chooses another name. Both count as failures, and only the document written here is cleaned up. FileRoot can be stricter: the content goes to a temporary file, is synchronized and is published as x through a hard link. The system call fails if the target exists, so the check and the creation are one atomic operation.

Some older storage does not support hard links. There the file is created with `O_CREAT|O_EXCL` and written directly, and a kill half-way leaves a damaged final file. A marker containing the intended content is therefore stored before the creation, and the file's inode identity is recorded after it. Recovery deletes the file only if the identity matches and the existing content is a **strict prefix** of the intended content. Both conditions are needed. Identity alone could delete the result of the user continuing to edit that file; a prefix check alone could delete an empty file that someone else has just created, since an empty file is a prefix of anything.

### 5.7 Listing and caching

One query returns identifier, name, type, size and modification time. A result with `EXTRA_LOADING` or `EXTRA_ERROR` is marked incomplete. The folder cache, rollback and backup protection never use it to prove that a name is absent. The lookup of an existing file in an ordinary write does not check this mark yet and relies on the name confirmation in Section 5.3. If a folder that used to have content suddenly lists as empty, two consecutive identical results are required before this is believed. Queries run on at most 4 threads with a 10-second timeout, and concurrent queries for the same folder are merged.

### 5.8 Locking by file name

Each folder used to have a single commit lock, so 8 worker threads actually queued (Section 3.4). With a lock per file name, commits to different names can run in parallel. The difficulty is that different names do not always mean different files:

- shared storage ignores case, so `Song.lrc` and `song.LRC` are the same file;
- names are compared after Unicode normalization, so "é" as one code point equals "e" plus a combining accent;
- providers rewrite names. Review produced a counterexample: A writes `x.lrc` as create-only and receives `x (1).lrc` because of a clash, while B is replacing `x (1).lrc`. When A rolls back by deleting the document it received, it deletes what B has just committed.

There are therefore two levels: a read-write lock per folder and 64 global striped locks.

```text
commitLock(P, x)
  if the target state is known and x will not be rewritten:
      take the read lock of P, then stripe[hash(P, key(x)) mod 64]
  else:
      take the write lock of P
```

`key(x)` drops default-ignorable code points of the Basic Multilingual Plane, applies NFKD, then twice converts to upper case, to lower case and to NFKD, which approximates case folding, and finally removes combining marks. The full-width `Ｓｏｎｇ.FLAC` and `song.flac` get the same key, for example. It merges too much on purpose: treating two files as one costs a little parallelism, whereas the opposite mistake could damage data. A test checks the folding for each of the 1,506 code points that change in Unicode 15.1.

"Will not be rewritten" requires that the name is not empty, contains no characters illegal on FAT, no control or format characters, line or paragraph separators, private-use or unassigned code points and no surrogates, does not begin or end with white space or a dot, does not have the form `… (n)` or `… (n).ext`, and is at most 200 bytes long in UTF-8. The last limit comes from the backup name: `.` + name + `.` + UUID (36 bytes) + `.backup` (7 bytes) is 45 bytes longer than the original, and a file name may have at most 255 bytes. This allows 210 bytes for the original; the implementation uses the more conservative 200.

Different names may share a stripe, which only causes waiting. With 8 threads and evenly distributed keys, the probability that at least two collide is

$$1-\prod_{i=0}^{7}\left(1-\frac{i}{64}\right)\approx 0.37 .$$

A colliding pair runs one after the other and the rest are unaffected, so the number of stripes was not increased. Requesting the write lock of a folder while holding its read lock would deadlock; the code throws an exception in that case.

## 6. Folder migration

### 6.1 Phases

When the user changes the download folder, the app moves the whole library. A library of 1,000 songs has about 4,500 files: 1,000 each of audio, metadata and covers, and 1,500 lyric files.

```mermaid
flowchart TD
    A["Take the folder lease, wait for downloads to settle"] --> B["List the source folder completely"]
    B --> C["Plan target names, journal: PLANNED"]
    C --> D["Copy audio, covers and lyrics in parallel, hashing on the way"]
    D --> E["Write final metadata with corrected references"]
    E --> F["Verify every target"]
    F --> G["Store cleanup receipts first, then journal: TARGETS_VERIFIED"]
    G --> G2["Remove backups of replaced files; stop on failure"]
    G2 --> H["Delete source files"]
    H --> I["Journal: DIRECTORY_COMMITTED"]
    I --> J["Switch the folder setting, publish the new library"]
    F -- "any failure" --> R["Roll back: delete new targets, restore backups; sources untouched"]
    H -- "killed and restarted" --> K["Resumed cleanup (6.5)"]
    K --> I
```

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

Every journal write confirms that the current job still owns the request. If the user has started another migration, the write fails and the old job stops. An early implementation ignored this failure, so a superseded job could continue deleting; it now throws.

Copy receipts used to rewrite the whole index after every 16 files. For 4,500 files there are 282 batches (the last with 4 files), each decoding all previous receipts, which adds up to about

$$\sum_{j=1}^{281}16j\approx 6.3\times10^{5}$$

decodings. The implementation went over the index several times per batch; counted from the source, it performed 1,902,936 decodings and 564 full writes; the number of decodings and the amount of data written were quadratic in the number of files. Now the verified index is cached, each batch encodes only its own receipts and writes only those that changed, which removes the quadratic decoding. The index itself is still regenerated for each batch, but each entry is only a digest string.

### 6.3 When the target already has files

The target folder may already contain songs. Planning looks for an existing counterpart of each song in this order: source identity (`stableKey`, operation identifier), a file of the same name with metadata, a file of the same name. A match is replaced and keeps the target's name. Without a match, the song is created under its own name, with `(1)` appended if necessary. Before a replacement, the target is renamed to a backup name derived from the migration identifier, and backups are deleted only after all targets are verified, so a rollback can restore the original state.

Names that differ only in case, and whose correspondence cannot be determined, are not bound to any target.

### 6.4 Writing metadata once

A metadata file contains references (URIs) to the cover and lyrics. After the copy they must point to the new files, whose URIs are known only once those files exist. Metadata used to be copied unchanged and then rewritten one by one after everything else. A rewrite is a replacement, which costs two renames and one deletion on SAF, or about four and a half minutes for 1,000 files.

Metadata refers only to the audio, cover and lyrics of the same song, never to other metadata. It is therefore enough to copy the other files first and compute the final content before metadata is written for the first time. Let $R_a$ be the reference mapping of non-metadata files, $R$ the complete mapping, and $\rho(m,R)$ the result of rewriting source metadata $m$. If $m$ contains no reference to metadata, then

$$\rho(m,R_a)=\rho(m,R).$$

The premise follows from the format definition, but the implementation does not rely on it blindly. The rewrite phase still computes $\rho(m,R)$ with the complete mapping and skips a file only if the digest equals what was written; otherwise it rewrites the file as before. All 1,000 files were skipped in the phone run, and the fallback was never used. The old two-step procedure remains in use when the target is a private folder, when there are replacements, or when a file failed to copy.

### 6.5 Resumed cleanup

After a kill during deletion, the source folder holds some of the files and the target folder is complete. The first implementation treated this as an ordinary retry. It planned again, entered the copy procedure, tried to read deleted sources while rewriting metadata, rolled back, and stopped after using up its attempts. No data were lost, since the target was complete, but the migration could not finish and the app kept pointing at the old folder with only part of the songs. Forcing the app to stop after 611 songs had been deleted reproduced this on the phone.

If the journal holds complete cleanup receipts, a restart now takes a different path:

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
       identifier changed, found by name and equal  → update the receipt
       metadata differs only in sourceModifiedAtMs,
         or is missing under its name               → repair
       any other difference, or a failed query      → stop, delete nothing
  3. Repair: recompute from the source metadata; the digest must equal h(s)
     in the receipt; write it, then read all targets again
  4. Write the journal once more to confirm ownership of the request
  5. Check and delete the remaining sources in batches (6.6)
  6. If no deletion failed, write DIRECTORY_COMMITTED, switch the folder
     (changed files kept on purpose are not failures)
```

Step 1 lists twice because the first listing also parses metadata and takes longer; a file changed in the meantime is caught by the second. A size of 0 may mean unknown and does not prove that a file is unchanged (I5).

Step 3 deals with what older versions left behind. When their recovery failed, they rewrote target metadata with a different rule for filling in the time, so the content differed in the single field `sourceModifiedAtMs`, and they could leave individual files under a backup name. A repair does not accept "looks about right": the digest of the recomputed bytes must equal the digest verified originally, and the existing target may differ only in that one field. An early version merely required "equal apart from the time". Review pointed out that this would accept wrong references, so the original digest became the criterion.

When a target is missing or its identifier is no longer valid, the content check flag is set in the journal before the target is relinked or rebuilt. If the process is killed after the rebuild, the next run cannot see that a target had been missing. A missing target also means that the assumption "nobody has touched the files since they were verified" no longer holds, so deleting a source must compare content from then on, not only size and time.

If the remaining files do not match the plan, control returns to the full procedure. If the journal already has kept sources or the content check flag, however, the full procedure would rebuild the journal and lose them, so the migration stops and waits for the user.

### 6.6 Checks before deletion

In an ordinary migration, deletion follows verification directly and sources are not compared one by one again. A resumed cleanup may run hours later, and the user may have edited files in between. Each source is therefore compared with the plan before it is deleted: first name, size and modification time. With the content check flag set, the target's SHA-256 must also still be $h(s)$, and the source's SHA-256 must equal the value recorded during the copy. Older receipts may lack a source digest. Audio, covers and lyrics are copied byte for byte and can be compared with the target digest instead; metadata is rewritten, so it cannot be shown to be unchanged and is always kept.

The longer the time between check and deletion, the more changes can be missed, while checking and deleting one file at a time is too slow (Section 3.4). The compromise works in waves of 64:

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

Three details come from problems found in review or testing.

1. **"Changed" is final.** One version merely removed a changed file from the batch and then checked it again. If the user restored the original size and time at that moment, the file could still be deleted.
2. **The quick check queries the source last.** The query closest to the deletion is then the one on the file about to be deleted.
3. **The condition is part of the delete statement.** MediaStore matches size and time in its row, so the deletion has no effect if it already knows that size or time changed. A change with the same size within the same second is not covered. Its row may lag behind the file, which makes this an additional layer and not a substitute for the checks before it. In a sample of 2,001 files, the size and time in the rows all agreed with `stat`.

### 6.7 Progress

A resumed cleanup has its own steps: checking, repairing metadata, checking again, deleting. An early version always showed "Deleting old files, 17 / 4500". While it repaired 608 files, nothing moved for about three and a half minutes, and the tester thought it had frozen. Each step now shows its own count, and the bar does not move backwards. After a kill and restart, progress starts from a stored lower bound, but a stored 100% from the previous run is not carried over.

### 6.8 Windows that cannot be closed

SAF has no compare-and-delete. If the last check ends at $t_c$ and the deletion takes effect at $t_d$, a change made by another app within $(t_c,t_d)$ may disappear together with the file. For a single deletion the window is one provider call. For a batch it is the time the rest of the wave needs for its quick checks plus the batch call of 80 to 130 ms, partly covered by the condition in the delete statement. The same kind of window exists for renames and replacements.

One further guarantee is weaker. A "changed" verdict found within a wave is written to the kept list only after the batch deletion of that wave returns. If the process is killed exactly in between, the verdict is lost and the next run has to judge again. If the change still shows in size or time, the remaining files do not match the plan, the migration returns to the full procedure or stops, and the user may have to start it again. If only the content check reveals it, that file is kept and the rest continues. If the file has meanwhile been restored to its original size and time and the content check is off, the change can no longer be recognized.

## 7. Evaluation setup

**Device and data.** OnePlus 15 (Snapdragon 8 Elite Gen 5, 16 GB, Android 17, ColorOS), internal storage, adb over Wi‑Fi. The library was generated by a script and contains no real songs: 1,000 FLAC files, 1,000 metadata files, 1,000 covers and 1,500 lyric files, 4,500 files and about 445 MB in total. Each audio file is much smaller than a real song, so the results reflect the cost of the number of files, not the copying speed of large files. The tests used a build with its own package name and separate test folders.

**Checks after every migration.** The standard procedure compares the SHA-256 of the 3,500 audio, cover and lyric files before and after, confirms that all 1,000 metadata files point to the new folder and none to the old one, and looks for leftover temporary files and backups. A few runs counted differently: the earliest compared 3,502 files, and one repair of an old library compared all 4,500.

**Forced stops.** The process was ended with `am force-stop` in five phases (planning, copying audio, writing metadata, verification, deletion). The app was then reopened and left to continue by itself.

**Deliberate changes.** In the resumed-cleanup tests, scripts also produced two situations: (1) the time field of some target metadata was changed and some targets were renamed to backup names, imitating what older versions left behind; (2) content was appended to 20 source audio files not yet deleted while deletion was running, to see whether they were kept (in one run after 150 files were gone). Some runs also changed file content while restoring size and nanosecond modification time, which attribute checks cannot detect.

**Automated tests.** Host unit tests cover parts of migration, commit, recovery, progress and name locking, with fakes in place of the provider. No automated test runs the complete resumed cleanup end to end; it was tested only on the phone.

**Code review.** GPT-6.3 Astra reviewed the changes statically, round by round. It read the code and ran nothing on the device. We confirmed each reported problem against the code before fixing it and submitting the next round.

## 8. Results

### 8.1 Complete migration

Same phone, 1,000 songs, empty target, no interruption. Phase times come from polling file counts and from logs, with a precision of a few seconds.

| Phase | Before (`24621b0b3`) | Lock per file name (`729baa20b`) | Plus metadata written once and incremental receipts (`90fa95c9c`) |
|---|---:|---:|---:|
| Copy audio | 170 s (with metadata) | 63 s (with metadata) | 40 s |
| Copy covers | 90 s | about 37 s | 51 s |
| Copy lyrics | 115 s | about 70 s | 52 s |
| Write metadata | — | — | about 30 s |
| Rewrite metadata, verify, delete, finish | about 340 s | about 134 s | 25 s |
| **Total** | **11 min 50 s** | **5 min 05 s** (5 min 06 s when repeated) | **3 min 18 s** |

An earlier version (`3e1abcb70`) took 11 min 40 s, not materially different from "before"; both use the folder lock. The first and third columns are single runs. File hashes agreed in all three configurations, and all metadata pointed to the new folder.

The largest gain is in the rewrite phase: with both changes, the work after copying fell from 134 to 146 s (two runs) to 25 s, and every full rewrite of metadata was skipped. Covers took longer in the third column than in the second, which is variation between single runs and should not be read as an effect of the change.

A control program without the app's procedure serves as a rough reference. For the same 4,500 files, writing directly under the final name took about 20 s, and writing a hidden temporary file followed by a rename about 163 s (one run), similar to the app's 173 s of copying. The conditions were not identical. The control program had no journal and no verification, but it called `fsync` for every file, and its cover folder had no `.nomedia`, so the system generated thumbnails at the same time; a planned isolated repetition produced no result. It is therefore not a strict lower bound, but it suggests that commit by rename is an important part of the copying time. Section 9 explains why it was kept.

### 8.2 Continuing after a kill

| Killed during | Version | From starting the migration to final completion | Result |
|---|---|---:|---|
| Planning | `90fa95c9c` | 212 s | All files agree |
| Copying audio (433 copied) | `90fa95c9c` | 287 s | All files agree |
| Writing metadata (347 written) | `90fa95c9c` | 336 s | All files agree |
| Verification | `90fa95c9c` | 388 s | All files agree |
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

The last four runs deleted between 3,459 and 3,674 files each. In every run the remaining files had matching hashes. In the last two runs, the count hardly moved for about 12 s while the 20 changed files were being recorded, because each kept file is written to the journal first. A run without changes was not measured. Another app was in the foreground for part of the last run.

The first row is the counterexample to its design. After the check, a file waited for the rest of its wave before it was deleted, and the changes to 2 files made exactly then were lost. In the second row files are handled one at a time and no longer wait for the rest of the wave. All 20 were kept in that run, but the deletion phase took about four times as long. The third row resulted from a wrong diagnosis, described in Section 9.

In one test late at night, ColorOS froze the app after the phone locked, although the migration ran as a foreground service. Deletion stood still for about two hours, continued by itself when the screen came on at 04:52, and completed; 3,691 files were deleted in total, without a failure. In this instance, freezing only delayed the migration.

### 8.4 Libraries left behind by older versions

The stuck state of Section 6.5 was produced with an old version, and the new version was then installed. The old version had changed the time field in 608 target metadata files. Repairing them one at a time ran at about 3.4 files/s, and the screen did not change for about three and a half minutes. In parallel, 235 files took 21 s, about 11 files/s. Sixteen workers are only about three times as fast, which suggests that renames and other provider operations are still largely serialized. In another run 7 targets existed only under backup names, which the first version of the repair could not handle. After rebuilding of missing targets was added (`a8856d949`), all 335 metadata files were restored, in 69 s overall, but 7 old backups and 3 empty temporary files were left behind. Lookup by name and create-only writes were added later and are not covered by this measurement.

### 8.5 Problems found by review

Resumed cleanup and write rollback went through 24 rounds of review; rounds 21, 22 and 24 concluded that the code was fit for use. The main problems fall into the categories below. The numbers list representative rounds, and a round may appear in several categories.

| Category | Example | Rounds |
|---|---|---|
| Insufficient proof of ownership | Taking a file for one's own by size and time; an empty file is a prefix of anything | 1, 2, 7, 16, 17 |
| Unknown treated as no | A failed query taken as a missing file; `File.exists()` also returns false on a read error | 3, 4, 5, 6, 18, 19, 20 |
| Too long between check and action | Checking once and then deleting in 20 batches; a retry relying on an old verdict | 2, 3, 10, 11, 12, 13, 23 |
| Evidence not made durable | The fact that a target was rebuilt existed only in memory; the kept list was written after deletion | 5, 6, 8, 9, 14, 15, 17 |
| Recovery paths overwriting each other | Verified targets rewritten, or the content check flag lost, after resumed cleanup returned to the full procedure | 4, 6, 9 |

Many of these problems arose where the handling of one failure fails again, for example when a query fails during rollback or the process is killed during recovery. Such paths rarely run in normal use and have to be constructed deliberately.

## 9. Negative results and abandoned approaches

| Approach | Motivation | Problem found | Current design |
|---|---|---|---|
| Write directly under the final name after recording the intention | The control program wrote 4,500 files in about 20 s, about 8 times as fast | An intention proves only that a write was planned, not that the file is ours. If another app creates an empty file of that name after a kill, recovery would delete it. Rejected in review; the code was withdrawn | Temporary file plus rename |
| Prove ownership by "content is a prefix of the source" | A partial file must be a prefix | An empty file is a prefix too, so an empty file just created by someone else would be deleted; after power loss the remains may not be a prefix at all | Requires a matching identity and a strict prefix, FileRoot only |
| Place `.nomedia` in the folder while copying | Pause the system media scan and reduce interference | One run of the control program took 379 s to copy and another 47 s to remove `.nomedia`; a second took 28 s and 13 s. Too variable | Not used |
| Check 64 files first, then delete them one by one | Reads and deletions were thought to block each other | Deletion still took 110 s. The more likely cause is that each single call costs about 30 ms | Conditional batch deletion |
| Check only once per wave | Fewer reads | 2 of 20 changed files wrongly deleted | Quick recheck before the batch |
| Return to the full procedure when resumed cleanup finds a change | Reuse existing code | Deleted sources can no longer take part in the reference mapping, which corrupts verified targets | Changed files stay in the old folder and the rest completes |
| Accept "equal apart from the time" in repairs | Compatibility with metadata rewritten by older versions | Accepts wrong references | The recomputed digest must equal the one verified originally |

On the `.nomedia` row: between runs of the control program, the system media service was still processing files from the previous run, and times could differ more than tenfold. These data show only that there was no stable gain, not that the approach is necessarily slower.

## 10. Limitations and threats to validity

- One phone, one system, internal storage. SD cards, USB storage, cloud document providers and the MediaProvider of other vendors were not tested. Batch deletion is enabled only for the system's external storage provider; other providers take a slower path that was not measured.
- One or two runs per migration configuration (three for the single operations in Section 3.1) and no confidence intervals. The phone was in everyday use and background load was not controlled.
- The three columns in Section 8.1 come from successive development versions. The third contains two changes whose contributions cannot be separated.
- The figures in Section 8 were measured on `8d26f62e8` and earlier commits. `37118248e` merged master and split long functions and files afterwards. Review and unit tests found no change in behaviour, but it was not measured again on the phone.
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
| 2026-12-21 | Measurements begin; lock per file name, metadata written once, resumed cleanup |
| 2026-12-22 | Conditional batch deletion; `8d26f62e8` passes on the phone; [#1072](https://github.com/cwuom/NeriPlayer/pull/1072) |

## References

1. T. S. Pillai, V. Chidambaram, R. Alagappan, S. Al-Kiswany, A. C. Arpaci-Dusseau, R. H. Arpaci-Dusseau. [All File Systems Are Not Created Equal: On the Complexity of Crafting Crash-Consistent Applications](https://www.usenix.org/conference/osdi14/technical-sessions/presentation/pillai). OSDI 2014, pp. 433–448.
2. C. Mohan, D. Haderle, B. Lindsay, H. Pirahesh, P. Schwarz. [ARIES: A Transaction Recovery Method Supporting Fine-Granularity Locking and Partial Rollbacks Using Write-Ahead Logging](https://doi.org/10.1145/128765.128770). ACM TODS 17(1), 1992, pp. 94–162.
3. Android Developers. [Access documents and other files from shared storage](https://developer.android.com/training/data-storage/shared/documents-files). Accessed December 2026.
4. Android Developers. [DocumentsContract](https://developer.android.com/reference/android/provider/DocumentsContract). Accessed December 2026.
5. Android Open Source Project. [Scoped storage](https://source.android.com/docs/core/storage/scoped). Accessed December 2026.
6. R. Fielding, M. Nottingham, J. Reschke. [RFC 9110: HTTP Semantics](https://www.rfc-editor.org/rfc/rfc9110). 2022. See Section 13.1.5 for `If-Range` and Section 14.4 for `Content-Range`.

This article is licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/); see Section 6 of [resource origins and licence scope](./resources-and-licensing_EN.md).
