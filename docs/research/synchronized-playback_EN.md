[English](./synchronized-playback_EN.md) | [中文](./synchronized-playback.md)

# Synchronized playback across devices: scheduled start on a LAN and online listening together

> **Summary** This document describes two forms of multi-device synchronized playback. In LAN mode, each device estimates its clock offset to the host with paired probes; once every member has buffered and pre-rolled its output, the host announces a common future instant, and each device uses AudioTrack hardware timestamps to place the first frame at that instant. Clock synchronization and the start lead are ported from BeatSync. Online mode only requires roughly matching positions: clients derive the expected position from the server clock and correct deviations by small speed changes or seeks. As of 2026-12-21 the evidence covers only software timestamps and a loopback network on one computer; no acoustic synchronization error has been measured, and no drift correction is applied after the start. Section 9.2 gives a protocol for an acoustic measurement.

| Item | Content |
|---|---|
| Document version | 1.0, 2026-12-21 |
| Code described | master `24621b0b3`, LAN room protocol version 9; the rule for silent members (section 3.3.4) is a change of 2026-12-28 |
| First implementation | Online: 2026-03-27, commit [`fbf9674eb`](https://github.com/cwuom/NeriPlayer/commit/fbf9674eb), [#85](https://github.com/cwuom/NeriPlayer/pull/85) (merged 2026-04-02). LAN: 2026-10-29, commit `ec0ff660c` (squashed on merge and therefore absent from the master history), [#632](https://github.com/cwuom/NeriPlayer/pull/632) (merged 2026-11-21) |
| Public releases | Online: `NeriPlayer-8a1b999.04022058`. LAN: `NeriPlayer-c8ecee1a.11221449`. The current all-member start barrier first shipped in `NeriPlayer-b8855dfd.12020034` |
| Main code | [`modules/ltwlan`](../../modules/ltwlan/), [`core/player/lan`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/lan/), [`modules/listentogether`](../../modules/listentogether/) |
| Authors | Lollipop2233 (#632, first version of LAN sync); TheSmallHanCat (#85, online listening and its server); cwuom (#359, #704, #781) |
| External algorithm source | [BeatSync](https://github.com/freeman-jiang/beatsync) commit `94c38ab`, MIT licence |

## Abstract

This article describes the two multi-device synchronized playback functions of NeriPlayer. The LAN mode targets several phones in one physical space. Each device estimates its clock offset to the host with pairs of probes; once every member has finished buffering and output warm-up, the host announces one common instant in the future, and each device uses the hardware timestamps of AudioTrack to schedule the first frame of music at that instant. The online mode targets listeners in different places and requires only approximately equal playback progress. The client derives the expected position from the server clock and corrects deviations by a small speed change or a seek.

The clock formulas, the probe-pair filter, the selection by minimum round-trip time (RTT) and the start lead are ported from BeatSync. The idea of paired probes originates in Huygens [1], and the four-timestamp formula and minimum-delay selection appear in NTP [2]. The contributions of this project are the Kotlin port, a two-stage barrier on source loading and on output readiness, first-frame placement based on silent preroll and hardware timestamps, manual compensation that does not interrupt the output, and a relay that forwards audio while it is still downloading. No systematic survey of comparable products was carried out, and no claim of novelty is made for these techniques.

As of 2026-12-21, no source reports the synchronisation error of the emitted sound; the available evidence covers only software timestamps and a loopback network. Section 6.3 re-analyses the loopback data kept in the repository and obtains the offset error of the clock algorithm within a single computer, a result that likewise does not represent two phones. The current version performs no automatic drift correction after the start. Section 9.2 gives an executable protocol for an acoustic measurement.

## 1. Problem and constraints

### 1.1 Perceptual relevance of tens of milliseconds

When two loudspeakers in one space play the same content, the listener receives two copies of the same sound in succession. For a very small arrival-time difference, the copies fuse into a single auditory image located towards the earlier copy; for a larger difference, the later copy is perceived as a separate echo. Hearing research refers to this group of phenomena as the precedence effect, and the boundary between fusion and separation varies with signal type and listening conditions [5]. Consequently there is no single millisecond threshold that applies to all music. This project has not conducted a listening experiment to determine its own target either; the request in [#540](https://github.com/cwuom/NeriPlayer/issues/540) only asks for the absence of obvious echo or latency.

A further quantity, independent of software, must be considered as well. At 343 m/s, sound needs about 2.9 ms to travel 1 m in air. A difference of 2 m in the distances from two phones to the listener therefore already produces an arrival-time difference of about 6 ms.

### 1.2 Three sources of error

Emitting the same sample on two devices at the same instant requires three problems to be addressed separately.

1. Clocks. The monotonic clock of each device counts from its own boot, so the origins are unrelated, and the crystal rates differ slightly. Rate differences are usually given in ppm; 1 ppm corresponds to 1 μs of difference per second.
2. Output latency. After the application writes PCM into an AudioTrack, the data still passes through the mixer, the driver and the digital-to-analogue converter before it reaches the loudspeaker. This latency varies with the device model, the output route and whether the output is already running.
3. Preparation time. Devices differ in the time they need for address resolution, buffering and decoding, and a slow device may miss the agreed instant.

All three are necessary. Even with perfectly aligned clocks, the result is not synchronous if the phones differ in the latency between the play call and the emitted sound; and if one device has not finished buffering at the agreed instant, the precision of the first two is of no effect.

### 1.3 Design trade-offs between the two modes

| Item | LAN mode | Online mode |
|---|---|---|
| Setting | One room, everyone hears every loudspeaker | Different places, usually nobody hears the others' loudspeakers |
| Time base | Monotonic clock of the host phone | Server clock |
| Audio source | Host fetches and relays it to members | Each device fetches from the platform; the controller may share a direct link |
| Start | A common instant once everyone is ready | Play as soon as the state arrives, then catch up |
| Correction during playback | None automatically | Speed change or seek |
| Error at which correction starts | Not applicable | 600 ms |
| Effect of one slow device | The whole room stops and waits | Only that device is affected |

The online mode crosses the public Internet, where round trips are longer and less stable; its goal is therefore relaxed to approximately equal lyrics and progress. The code of the two modes is independent, and one device cannot be in both kinds of room at the same time.

## 2. Theoretical basis and attribution

NTP [2] estimates the clock offset between two machines from four timestamps and identifies the sample with the smallest delay as the most reliable. Huygens [1] sends pairs of probes with a known spacing: if the receiver observes a spacing different from that at the sender, at least one probe was queued on the way, and the pair should be discarded. BeatSync is an open-source project for synchronised music playback in browsers that applies both principles over WebSocket.

| Part | Origin |
|---|---|
| Four-timestamp offset and round-trip formulas | NTP, through BeatSync |
| Probe pairs and the ±5 ms spacing check | Idea from Huygens, parameters from BeatSync |
| Window of 16 samples, minimum-RTT selection, 25 ms probe spacing, 2.5 s steady period | BeatSync |
| Start lead $\mathrm{clamp}(1.5\thinspace RTT + 200, 400, 3000)$ ms | BeatSync |
| 25 ms repetition interval before synchronisation | This project (50 ms in BeatSync) |
| Barriers on loading and on output readiness, generation checks | This project |
| Silent preroll, timestamp window, first-frame placement | This project |
| Manual compensation, progressive relay, room queue | This project |

The original BeatSync sources, the licence and a hash for each file are kept in [`tools_pub/beatsync-prototype/js/upstream`](../../tools_pub/beatsync-prototype/js/upstream/) and are used to generate the reference results for the Kotlin port.

## 3. LAN synchronisation method

The figure shows the message sequence of one complete start; the following sections proceed in the same order.

```mermaid
sequenceDiagram
    participant H as Host
    participant A as Member A
    participant B as Member B
    A->>H: probe pair t0
    H-->>A: t1, t2
    H->>A: LAN_HOLD, stop old output
    H->>B: LAN_HOLD, stop old output
    H->>A: load source
    H->>B: load source
    A-->>H: AUDIO_SOURCE_READY
    B-->>H: AUDIO_SOURCE_READY
    H->>A: LAN_ARM_PLAYBACK
    H->>B: LAN_ARM_PLAYBACK
    A-->>H: LAN_OUTPUT_READY
    B-->>H: LAN_OUTPUT_READY
    H->>A: SCHEDULED_ACTION, instant O
    H->>B: SCHEDULED_ACTION, instant O
    Note over A,B: each plays its first frame at O
```

The host phone runs the server and an ordinary member simultaneously, and the member joins through a loopback connection on the same phone. Playback on the host therefore follows exactly the same path as on the other members and requires no separate implementation.

### 3.1 Clock offset estimation

#### 3.1.1 Offset and round-trip formulas

A member sends a request at its local time $t_0$, the host receives it at $t_1$ and replies at $t_2$, and the member receives the reply at $t_3$. $t_0$ and $t_3$ are read from the member's clock, $t_1$ and $t_2$ from the host's, all in ms. Both sides read the monotonic clock since boot, `elapsedRealtimeNanos`, which is unaffected by user changes to the system time.

Let $\theta$ be the true offset (host clock minus member clock), $u$ the duration of the outward trip and $d$ that of the return trip, both at least 0. Then

$$t_1 = t_0 + u + \theta,\qquad t_3 = t_2 + d - \theta$$

Adding the two equations eliminates $\theta$ and yields the network round trip; subtracting them eliminates the part common to sending and receiving and yields the offset estimate:

$$RTT = (t_3 - t_0) - (t_2 - t_1) = u + d$$

$$\hat\theta = \frac{(t_1 - t_0) + (t_2 - t_3)}{2} = \theta + \frac{u - d}{2}$$

The processing time of the host, $t_2 - t_1$, is removed from the RTT, so slow processing does not by itself translate into an error.

#### 3.1.2 Error decomposition

The last term above is the estimation error:

$$\varepsilon = \hat\theta - \theta = \frac{u - d}{2},\qquad |\varepsilon| \le \frac{RTT}{2}$$

The error depends only on the difference between the two directions. The four timestamps alone do not determine $u$ and $d$ separately, so the error cannot be detected from within; only the bound $RTT/2$ is known. Splitting each direction into a minimum delay and a queueing delay, $u = u_0 + q_u$ and $d = d_0 + q_d$, separates two errors of different nature:

$$\varepsilon = \frac{u_0 - d_0}{2} + \frac{q_u - q_d}{2}$$

The second term varies with queueing, which also increases the RTT; selecting samples with a small RTT therefore suppresses it. If the RTT of a sample exceeds the minimum of the link by $x$, its queueing error is at most $x/2$. The first term is a fixed asymmetry contained in every sample, which neither selection nor averaging removes. The placement of application-level timestamps contributes to this term: $t_1$ is recorded on entry to the WebSocket callback, $t_2$ before the reply is encoded, and $t_3$ in the client callback. None of them is a network-interface timestamp, so any asymmetry caused by thread scheduling, decoding or send buffers becomes part of the error.

Differences in crystal rate also cause errors, at a different scale. Let $\rho$ be the rate difference between two devices. Within one round trip it causes an error of about $\rho \cdot RTT$, which for 50 ppm and an RTT of 100 ms is 0.005 ms and negligible. Sample ageing has a larger effect: a sample measured $a$ milliseconds ago is now off by $\rho a$. The oldest sample in the window was measured about 37.5 s earlier (section 3.1.4), which gives 1.9 ms at 50 ppm. The value of 50 ppm is an assumption; this project has not measured the rate difference between phones.

The synchronisation error between two members is the difference of their individual errors, $\varepsilon_A - \varepsilon_B$. If their paths to the host have similar asymmetry, the errors partially cancel. The host itself uses the loopback connection and has no radio-link asymmetry, so no such cancellation occurs between a member and the host.

#### 3.1.3 Probe-pair check

A single sample cannot reveal whether it was queued, because the minimum delay of the link is unknown. Two probes sent in succession provide additional information. Let $\Delta_c$ be the sending spacing and $\Delta_s$ the receiving spacing observed by the host:

$$\Delta_s - \Delta_c = (u_2 - u_1) + \rho\thinspace\Delta_c$$

The offset $\theta$ cancels in the subtraction, and the rate term is only about 0.001 ms for a spacing of 25 ms at 50 ppm; the remainder is the difference between the outward delays of the two probes. If neither probe was queued, or both were queued equally long, the difference is close to 0; if only one of them encountered queueing, a retransmission or a stalled thread, the difference becomes visible. The project discards the whole pair when $|\Delta_s - \Delta_c| > 5$ ms.

The check has two blind spots that are relevant to any re-implementation. First, it observes only the outward direction, so queueing on the return trip does not trigger it. Second, it cannot detect two probes queued for similar durations. In both cases only the subsequent minimum-RTT selection mitigates the effect.

The rationale for the 25 ms spacing is given in a comment in the BeatSync source: the spacing must be large enough to prevent two very small writes from being coalesced into one TCP segment.

#### 3.1.4 Window and selection

The estimator keeps the most recent 16 samples that passed the check and outputs the offset of the sample with the smallest RTT. It also reports the mean RTT of the window, from which the host computes the start lead. The two quantities serve different purposes: the offset requires the most reliable sample, whereas the lead should reflect the typical delay; the former therefore uses the minimum and the latter the mean.

```text
on_response(group, index, t0, t1, t2, t3):
    if any field is missing or not finite, or t2 < t1:  return null
    rtt    = (t3 - t0) - (t2 - t1)
    offset = ((t1 - t0) + (t2 - t3)) / 2
    sample = (group, t0, t1, rtt, offset)

    if index == 0:
        pending = sample                  # replaces an unfinished first probe
        return null
    if index != 1 or pending == null:     return null
    if pending.group != group:            return null      # pending is kept
    first = pending;  pending = null

    if abs((sample.t1 - first.t1) - (sample.t0 - first.t0)) > 5:  return null
    best = first if first.rtt <= sample.rtt else sample
    if best.rtt < 0:                      return null

    window.push(best)                     # first in, first out, at most 16
    chosen = sample in window with the smallest rtt, the earlier one on a tie
    return (chosen.offset, mean(window.rtt), synced = window.size == 16)
```

The implementation is [`LanNtpEstimator.kt`](../../modules/ltwlan/src/main/java/moe/ouom/neriplayer/lanltw/core/LanNtpEstimator.kt). Until the window is full, `synced` is false; during that period the member neither reports that it has loaded nor passes the offset to the audio engine. Each update scans 16 elements, and the memory footprint is constant.

The session layer controls the sending schedule. Before synchronisation, the two probes of a pair are sent 25 ms apart, and the next pair follows 25 ms after the second probe, so filling 16 samples takes at least about 0.8 s. After synchronisation, one pair is sent every 2.5 s, and 16 samples span 15 periods, that is 37.5 s. This is the origin of the sample ageing discussed above, and it also implies that after a change of network path an old minimum-RTT sample may remain in use for up to this duration. A reconnection clears the window and restarts synchronisation.

Probe messages also carry the member's current mean RTT and compensation, and their replies serve as the liveness check of the connection; the protocol therefore has no separate heartbeat message.

#### 3.1.5 Worked example

The following is a calculated example generated by a script; the numbers are not measurements. The true offset is set to 5000 ms and the processing time of the host to 0.5 ms.

| Group | Outward trips of the two probes (ms) | Return trips of the two probes (ms) | $\Delta_c$ | $\Delta_s$ | Difference | Passes | RTT chosen | Offset chosen | Error |
|---:|---|---|---:|---:|---:|---|---:|---:|---:|
| 0 | 4, 4 | 4, 4 | 25.2 | 25.2 | 0.0 | yes | 8.0 | 5000.0 | 0.0 |
| 1 | 4, 12 | 4, 4 | 25.1 | 33.1 | 8.0 | no | none | none | none |
| 2 | 9, 9.5 | 4, 4.5 | 25.3 | 25.8 | 0.5 | yes | 13.0 | 5002.5 | +2.5 |
| 3 | 3.6, 3.5 | 3.4, 7.0 | 25.0 | 24.9 | −0.1 | yes | 7.0 | 5000.1 | +0.1 |
| 4 | 4, 4 | 20, 19 | 25.2 | 25.2 | 0.0 | yes | 23.0 | 4992.5 | −7.5 |

For the first probe of group 2, the four timestamps are $t_0 = 1100.9$, $t_1 = 6109.9$, $t_2 = 6110.4$ and $t_3 = 1114.4$, hence

$$RTT = (1114.4 - 1100.9) - (6110.4 - 6109.9) = 13.0,\qquad \hat\theta = \frac{5009.0 + 4996.0}{2} = 5002.5$$

Of the five groups, group 1 is discarded although its first probe is entirely normal; this is the sample loss incurred by the pair check. The return trips of group 4 are about 15 ms slower, which the spacing check does not detect, and its error reaches −7.5 ms. Four samples remain in the window; group 3 has the smallest RTT, so the output offset is 5000.1 ms with an error of 0.1 ms. Averaging the four offsets instead would give 4998.775 ms, an error of −1.225 ms. The mean RTT reported to the host is 12.75 ms. The example contains only 4 samples; in operation, synchronisation is considered complete only after 16 samples have accumulated.

#### 3.1.6 Parameters and tests

| Parameter | Value | Defined in | Origin and purpose |
|---|---|---|---|
| Probe spacing | 25 ms | [`LanSessionManager.kt`](../../modules/ltwlan/src/main/java/moe/ouom/neriplayer/lanltw/session/LanSessionManager.kt) | BeatSync; prevents two writes from being coalesced (source comment) |
| Spacing tolerance | ±5 ms | [`LanNtpEstimator.kt`](../../modules/ltwlan/src/main/java/moe/ouom/neriplayer/lanltw/core/LanNtpEstimator.kt) | BeatSync |
| Window | 16 | same | BeatSync |
| Wait between pairs before synchronisation | 25 ms | `LanSessionManager.kt` | This project (50 ms in BeatSync) |
| Period after synchronisation | 2500 ms | same | BeatSync |
| Probes in flight | at most 128 | same | This project; bounds memory |
| Connection considered lost | 15 s without a message, then another 5 s | same | This project |

[`LanNtpEstimatorTest.kt`](../../modules/ltwlan/src/test/java/moe/ouom/neriplayer/lanltw/core/LanNtpEstimatorTest.kt) compares offset, RTT and synchronisation state row by row against a 95-row trace generated by the upstream code, with a tolerance of $10^{-6}$. It additionally generates 2,048 pairs from a fixed random seed, compares a digest after every 256 pairs and resets the estimator repeatedly during the run. Further tests cover mismatched pairs, negative RTT, missing fields and overflow of the mean. These tests establish that the port behaves like the upstream code; they do not address the error on a real wireless network.

### 3.2 Room set-up and message protocol

#### 3.2.1 Discovery, joining and authentication

When a host creates a room, it starts two services on random ports: a WebSocket server for control messages and an HTTP server for audio. It then announces `_neriplayer._tcp.` through Android network service discovery (NSD), with the room identifier, name and protocol version attached. The search page of a member lists rooms with the same protocol version. A member may also join by entering an address and port manually, in which case the room identifier becomes known only when the welcome message arrives.

The first message of a member must be `HELLO`, carrying the protocol version and a name; a connection that has not completed it within 5 s is closed. A device whose protocol version is not 9 receives a `VERSION` error; a missing version field is interpreted as version 2 and is rejected as well. A mismatched room identifier indicates that the member reached an old room that has since been replaced, and the server uses a dedicated close code to instruct the member to stop reconnecting. The host role is authenticated by a random token generated when the room is created, which only the host's own loopback connection holds.

Joining a room requires no passcode. Any device on the network that can reach the port may join, and both control messages and audio are carried over unencrypted WebSocket and HTTP. After joining, a member receives its own media token, which must accompany every audio request and is revoked as soon as the member leaves. The design presupposes that devices on the LAN are trusted, a premise that does not hold on public Wi-Fi.

#### 3.2.2 Messages

Control messages are JSON text of at most 64 KiB per frame. All messages share one structure, unused fields are omitted, and non-finite numbers are rejected. The table lists the messages relevant to synchronisation; they are defined in [`LanModels.kt`](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/lan/LanModels.kt).

| Message | Direction | Main fields | Purpose |
|---|---|---|---|
| `HELLO` | member to host | `protocolVersion`, `roomId`, `name`, plus `hostToken` for the host | Join |
| `WELCOME` | host to member | `clientId`, `room`, `mediaPort`, `mediaToken` | Confirms joining, with a snapshot of the room |
| `NTP_REQUEST` | member to host | `t0`, `probeGroupId`, `probeGroupIndex`, `clientRTT`, `clientCompensationMs`, `clientNudgeMs` | Probe, with the member's own delays |
| `NTP_RESPONSE` | host to member | `t0`, `t1`, `t2`, group and index | Reply to a probe |
| `LAN_HOLD` | host to member | `revision` | Mute immediately and cancel the old plan |
| `LAN_HOST_PLAY` | server to host | `loadGeneration`, `track` | Ask the host to resolve the source |
| `LAN_STREAM_PUBLISHED` | host to server | `loadGeneration`, `streamResource` | The source can be read |
| `ROOM_EVENT` / `LOAD_AUDIO_SOURCE` | host to member | `track`, `trackTimeSeconds`, `loadGeneration`, `revision`, `streamResource` | Load the source |
| `AUDIO_SOURCE_READY` | member to host | `loadGeneration`, `mediaId` | Buffered and clock synchronised |
| `LAN_ARM_PLAYBACK` | host to member | `revision`, `loadGeneration`, `mediaId`, `scheduledAction` | Start warming the output |
| `LAN_OUTPUT_READY` | member to host | `revision`, `loadGeneration`, `mediaId`, compensation | The output is stable |
| `SCHEDULED_ACTION` | host to member | `serverTimeToExecute`, `scheduledAction`, `revision`, `loadGeneration` | The common instant |
| `LAN_PAUSED_STATE` | host to member | `track`, `trackTimeSeconds`, `revision`, `streamResource` | Load the current track and stay at this position without sound |
| `LAN_LOAD_FAILED` | member to host | `revision`, `loadGeneration`, `mediaId`, `code` | This device cannot start as planned |
| `SYNC` | member to host | `intent`, `revision`, `mediaId`, `bufferedUntilSeconds` | Fetch the current state again, or ask all members to prepare again |
| `PLAY`, `PAUSE` | member to host | `intent`, `track`, `trackTimeSeconds` | Playback control, subject to permissions |
| `LAN_ERROR` | host to member | `code` | Reason of a failure |
| `LIVENESS_PING`, `LIVENESS_PONG` | both | none | Host checks whether a silent member is still present |

Queue edits, volume, permissions, artwork and lyrics use further dedicated messages. They take no part in time synchronisation; their rules are given in the [design note](../lan-synchronized-start-design.md).

#### 3.2.3 Server limits

| Limit | Value | When exceeded |
|---|---:|---|
| Members of a room | 16 | Joining is refused |
| Connections at the same time | 20 | New connection closed |
| Messages per second on one connection | 100 | Disconnected |
| Size of one frame | 64 KiB | Disconnected |
| Time for which a peer fails to take data | 2 s | Disconnected as too slow |
| Silence of a member | queried after 60 s, then 5 s more | Removed from the room |
| Queue length | 2000 songs | Refused |

The silence check handles one easily overlooked case: if the host phone itself has been suspended for some time, every member appears to have been silent for long when it resumes. When the code detects more than 5 s between two checks, it queries the members again instead of removing all of them at once; see [`LanPeerLiveness.kt`](../../modules/ltwlan/src/main/java/moe/ouom/neriplayer/lanltw/core/LanPeerLiveness.kt).

### 3.3 All-member barrier and host state machine

#### 3.3.1 Rationale for two barriers

If the host fixed an instant immediately upon receiving a play command, slow members would have no data to play at that instant. Early versions allowed a member that had missed the instant to reschedule itself and catch up from the corresponding position, with the result that the devices in a room began to sound at different times. The current rule is that no device emits sound while any device is not ready.

Preparation is divided into two stages because they differ in failure causes and duration. The first stage concerns the source and requires that the data be buffered and the clock synchronised. The second concerns the output and requires that the AudioTrack be running and its hardware timestamps stable. A device that has completed only the first stage cannot guarantee a punctual first frame, because the time a cold output needs before it emits sound is unknown.

First playback, a change of track, a seek, resumption from pause, a member joining a playing room, and a buffer underrun on any device during playback all pass through both barriers again.

A silent member is not waited for. This is a phone that stopped sounding because of a call or lost headphones and has not resumed. The barriers prevent devices from sounding at different times; a silent member makes no sound, so waiting for it does not improve synchronisation and only stops the others. Section 3.3.4 gives the exact rule. When the host's own sound is interrupted, the whole room still pauses.

#### 3.3.2 States and transitions

```mermaid
stateDiagram-v2
    [*] --> Paused
    Paused --> Resolving: play, no reusable source
    Paused --> Loading: play or seek, source reused
    Resolving --> Loading: source published
    Resolving --> Paused: 45 s timeout, failure, pause or someone leaves
    Loading --> Arming: every source ready
    Loading --> Paused: 30 s timeout, failure, pause or someone leaves
    Loading --> Paused: all ready, but only preparation was asked for
    Arming --> Playing: every output ready, instant O sent
    Arming --> Paused: 30 s timeout, failure, pause or someone leaves
    Playing --> Loading: seek, join, out of data, request to prepare again
    Playing --> Resolving: change of track
    Playing --> Paused: pause, failure or someone leaves
```

`Arming` and `Loading` are represented in the code by one preparation object distinguished by a flag. The main logic of the host is shown below; the implementation is [`LanRoomEngine.kt`](../../modules/ltwlan/src/main/java/moe/ouom/neriplayer/lanltw/core/LanRoomEngine.kt).

```text
participants = every member whose silent flag is not set        # Section 3.3.4

request_source(track, position, wantPlay):
    revision += 1
    pending = {track, position, wantPlay, generation: revision, deadline: now + 45 s}
    broadcast LAN_HOLD(revision)            # stop every old output first
    send LAN_HOST_PLAY(generation) to host

on LAN_STREAM_PUBLISHED(generation, resource):
    if pending == null or generation != pending.generation:  ignore
    start_loading(resource)

start_loading(resource):
    prep = {..., ready: {}, outputReady: {}, armed: false, deadline: now + 30 s}
    send LOAD_AUDIO_SOURCE(track, position, generation, revision, resource) to participants

restart_loading(position, wantPlay):        # seek, join, out of data
    revision += 1;  broadcast LAN_HOLD(revision);  start_loading(present source)

on AUDIO_SOURCE_READY(peer, generation, mediaId):
    if prep == null or generation or mediaId differs:  ignore
    prep.ready += peer
    if host not ready or prep.ready lacks a participant:  return
    if not prep.wantPlay:  publish(paused);  return
    if prep.armed:  send LAN_ARM_PLAYBACK to this member only;  return
    prep.armed = true;  prep.deadline = now + 30 s
    send LAN_ARM_PLAYBACK to participants

on LAN_OUTPUT_READY(peer, revision, generation, mediaId, compensation):
    if not prep.armed or peer not in prep.ready or any identifier differs:  ignore
    if now >= prep.deadline:  fail("LOAD_TIMEOUT");  return
    record compensation;  prep.outputReady += peer
    if prep.outputReady contains every participant:
        O = now + D(R, c)                   # Section 3.5
        prep = null;  send SCHEDULED_ACTION(O, revision, generation) to participants
        send LAN_PAUSED_STATE(track, position, revision) to every silent member

on LAN_LOAD_FAILED(peer, revision, generation, mediaId, code):
    if peer.silent or identifiers match neither the preparation nor the playback:  ignore
    if code != "AUDIO_SUSPENDED" or peer is the host:  fail(code);  return
    peer.silent = true                      # without a revision: for this start only
    if prep != null:  check both barriers again without this peer
    else:             send LAN_PAUSED_STATE to this peer only

on SYNC(peer), or play pressed on a silent peer:
    if peer.silent and the SYNC was sent because the clock became ready:  ignore
    returned = peer.silent;  peer.silent = false      # it counts as a participant again
    if playing:                        restart_loading(present position, true)
    else if prep != null:
        if returned:                   restart_loading(prep.position, prep.wantPlay)
        else:                          send LOAD_AUDIO_SOURCE to this peer again and wait for it
    # while the source is still being resolved: the load that follows includes it

fail(code):  revision += 1;  broadcast LAN_HOLD;  broadcast LAN_ERROR(code)

tick(every 2.5 s):
    if the preparation has expired:  fail("LOAD_TIMEOUT")
    check every member for silence
```

#### 3.3.3 Revision and generation checks

`revision` is a monotonically increasing integer that is incremented on every change to the playback plan. Members record the largest value they have seen and discard older messages, and the host accepts only replies carrying the current value. Without this mechanism, the following ordering would cause an error: a member's ready reply is still in transit when the host pauses and begins a new round of preparation, and the late reply would release the new barrier prematurely although that device has not loaded the new position. Inside the barrier `loadGeneration` equals `revision`; its additional purpose is to mark a `SCHEDULED_ACTION` as having passed the barrier. The media identifier `mediaId` provides a third check, preventing old content from being used after a source has been republished within the same revision.

#### 3.3.4 Joining, leaving and disconnection

When a member joins a room that is playing, the host computes the current playback position, stops all members and prepares again from that position. Members already listening experience one interruption in exchange for the new member starting from the same frame as all other devices. If the room is paused, the new member only needs the room snapshot.

When any member leaves, the room stops at the current position and becomes paused until playback is triggered again. If the departure occurs during preparation, the barrier is not released merely because all remaining members are ready.

When a member refuses a start with `AUDIO_SUSPENDED`, the host marks it as silent. For later changes of track, seeks and resumptions the host no longer sends it the commands to load, warm up and start, and does not wait for its replies; once the starting instant is fixed it sends `LAN_PAUSED_STATE` instead, so that the phone shows the correct track and stays at the starting position. A member that falls silent during playback does not notify the host, so the first preparation after the interruption still asks it, and its refusal releases the others at once. When the user taps "Synchronize" or presses play on that phone (an iPhone that is silent because of a call also resumes by itself afterwards when the system allows it, no matter whether the room was playing or paused when the call began; silence caused by the sleep timer or by unplugged headphones is excluded), the mark is removed and the host makes all members prepare again from the current position, exactly as when a new member joins, so all devices still start from the same frame. This only restores the sound of that phone and needs no permission to control playback. If the room is paused at that moment, the returning member merely counts again for the next start; starting the room still requires the permission, and an automatic resumption does not start it either.

How long the mark lasts depends on whether the report carries a `revision`. If it does, the member itself has recorded the interruption and is certain to notify the host when it resumes, so the mark stays until then. During a call an iPhone is refused sound already while loading or positioning, and that report has no `revision` if the member had not recorded an interruption before; the host skips the member for this start only and asks it again at the next one. When the room starts, that member receives `LAN_PAUSED_STATE`, learns from it that it was left out and records an interruption, so pressing play brings it back. A resuming member also clears the record of that refusal, so a `LAN_PAUSED_STATE` sent before it resumed and delivered afterwards does not silence it again. An app from before silent members were introduced does not record it, but still sounds again at the next start after the call.

If the host loses its connection, the server on the host phone keeps running, only the client part reconnects, and the permissions, volume and queue of the room are retained. A source resolution that was interrupted is restarted after the host reconnects, but the room remains paused. The LAN mode does not support transfer of the host role: the room ends when the host closes it or the host phone goes offline.

A disconnected member retries without limit. Retry $k$ waits $\min(1000 \times 1.1^{k-1},\ 10000)$ ms plus a random amount of up to 15%:

| Retry | 1 | 2 | 5 | 10 | 20 | 26 and later |
|---|---:|---:|---:|---:|---:|---:|
| Wait (ms, without the random part) | 1000 | 1100 | 1464 | 2358 | 6116 | 10000 |
| Total (s) | 1.0 | 2.1 | 6.1 | 15.9 | 57.3 | 108.3 (at retry 26) |

#### 3.3.5 Tests

[`LanRoomStartBarrierTest.kt`](../../modules/ltwlan/src/test/java/moe/ouom/neriplayer/lanltw/core/LanRoomStartBarrierTest.kt) drives the host state machine with a simulated clock and verifies the rules above individually: no reply with a mismatched identifier releases the barrier; a late reply cannot restart a preparation that has failed or timed out; a reply arriving exactly at the deadline is treated as a timeout; joining and re-preparation invalidate all earlier replies; and playback starts exactly 1000 ms after the last device becomes ready. These tests verify decisions at the message level only; they include neither real audio output nor network delay and reordering.

Three groups of tests cover the rule for silent members. [`LanSilentMemberTest.kt`](../../modules/ltwlan/src/test/java/moe/ouom/neriplayer/lanltw/core/LanSilentMemberTest.kt) verifies the decisions of the state machine, [`LanSilentMemberDeviceTest.kt`](../../modules/ltwlan/src/androidTest/java/moe/ouom/neriplayer/lanltw/LanSilentMemberDeviceTest.kt) forms a room of three over real connections, and [`LanSilentMemberInstrumentedTest.kt`](../../modules/playback/runtime/src/androidTest/java/moe/ouom/neriplayer/core/player/lan/LanSilentMemberInstrumentedTest.kt) adds the real playback engine. All three cover a change of track, a seek, pausing and playing again, two members silent at once, the return of a silent member, and a silent host.

### 3.4 Member state machine

The scheduler on the member side is driven by messages, and each step may be cancelled by a newer message. The implementation is [`LanPlaybackScheduler.kt`](../../modules/ltwlan/src/main/java/moe/ouom/neriplayer/lanltw/playback/LanPlaybackScheduler.kt).

```text
accept(message):
    if message.revision < seen or message.revision <= reprepareRevision:  return false
    seen = message.revision;  return true

on LOAD_AUDIO_SOURCE:
    if not accept:  return
    cancel old loading, warming and plans
    ok = prepare(track, position)                       # at most 20 s
    if not ok:                     send LAN_LOAD_FAILED(reason);  return
    if the loaded media id changed: send LAN_LOAD_FAILED("AUDIO_CONTENT");  return
    wait until synchronised, at most 30 s
    if still not synchronised:  send SYNC later, at most 3 retries;  return
    send AUDIO_SOURCE_READY

on LAN_ARM_PLAYBACK:
    if not accept or generation != revision:  return
    wait for loading to finish
    ready = arm_output(position)                        # Section 3.6, at most 5 s
    if ready and synchronised:  armed = revision;  send LAN_OUTPUT_READY(compensation)
    else:                       reject()

on SCHEDULED_ACTION(O):
    if not accept:  return
    if not synchronised or armed != revision or mediaId differs:  reject();  return
    if not commit_output(O, offset, nudge):                       reject();  return
    state becomes playing

reject():  stop output;  send LAN_LOAD_FAILED("LOAD_TIMEOUT")

on LAN_HOLD:  if accept:  cancel everything;  stop output
```

A member that cannot start at $O$ remains silent and reports the failure; the host then reorganises the start, and the member never reschedules by itself. The earlier rescheduling logic remains in the code, but only calls without a barrier identifier reach it.

The iOS client follows the same rule. Its player already waits at the starting point after the warm-up; it starts on time if $O$ has not yet passed when the message arrives, and refuses otherwise. The lead of 100 ms described in section 3.5 concerns the AudioTrack on Android and does not apply to iOS. While a call keeps the application from producing sound, the iOS client gives `AUDIO_SUSPENDED` as the reason, whether the track has to be loaded or is already at hand, and does not report a source fault. A track already at hand is kept after the refusal and only has to be positioned again after the call; when the host shares a format that iOS cannot play, such as WebM, and the iPhone has already found the same track by itself, it need not be resolved again, unless the source that was kept can no longer be loaded. If the call has already ended when the refusal arrives, the iPhone asks the system once more at once instead of reporting the refusal to the host; if another call begins and ends before that answer arrives, it asks again in the same way.

Loading is considered complete when the player reaches its ready state. A network source must be buffered to 2000 ms beyond the starting point and a local file to 600 ms, or to the end of the track when less remains. If the buffer runs dry after the start, the device mutes immediately and notifies the host, and the whole room stops and prepares again.

When the audio focus is taken by an incoming call or a similar event, the host pauses the whole room, whereas an ordinary member pauses only itself and the other devices continue. If this occurs during preparation, the member reports a failure instead, so that the other members do not wait until the timeout. Until it resumes, an ordinary member refuses new warm-up commands and gives `AUDIO_SUSPENDED` as the reason; the host then treats it as a silent member, and the other devices start as usual (section 3.3.4). An iPhone that hosts the room goes back to the state before the call once it ends: a room that was playing continues, and in a room that was paused only the sound of this device is restored, while the room stays paused.

Losing the output follows the same rule. When wired headphones, a Bluetooth headset or a USB DAC is disconnected, an ordinary member stops only itself and the host pauses the whole room; that device stays silent until its user resumes by hand. A resuming member sends `SYNC`, and all members prepare again from the current position of the room. Android reports the loss twice, first with the `ACTION_AUDIO_BECOMING_NOISY` broadcast and about 1 s later by removing the device; in a few cases it omits the broadcast. Either report is sufficient to stop the sound, and once the device is silent the later one changes nothing. The normal player first confirms that a Bluetooth headset is really gone and not just dropping out briefly; a room does not wait for this, because the check in section 3.8 stops playback in any case as soon as the audio track moves to another device. If that check notices the change before either report arrives, the device reports a failure as described there and the whole room pauses.

### 3.5 Choice of the common instant

The host must place $O$ far enough ahead that the slowest member can still commit its first frame after receiving the message; placing it too far ahead lengthens the wait after the user triggers playback.

Let $R$ be the largest smoothed RTT among all members and $c$ the largest compensation, both in ms. The lead is

$$D = \max\lbrace\mathrm{clamp}(1.5R + 200,\ 400,\ 3000),\ c + 200,\ 1000,\ c + 600\rbrace$$

and the common instant is $O = \text{current host clock} + D$. The first term comes from BeatSync, whose source comment states that the factor 1.5 provides a margin for jitter and processing time. The second term, $c + 200$, does not occur in the upstream files kept in the repository. The last two terms were added by this project for starts that pass the barrier: committing the first frame requires a lead of at least 100 ms, and additional time must be reserved for message delivery and thread scheduling.

The compensation enters the formula because a positive manual compensation requires the device to start earlier (section 3.7). A device with a compensation of 2000 ms must start at $O - 2000$; if $D$ were only 1000, its deadline would already have passed when the message arrived. The compensation reported by a member is $\max(0,\ \text{output latency} + n)$, where $n$ is the manual compensation; the current Media3 adapter reports an output latency of 0, so a negative manual compensation counts as 0. The host further limits the received compensation to the range 0 to 5000 ms.

Members report the mean RTT of their own window, and the host applies a second exponential smoothing, $R_i \leftarrow 0.8R_i + 0.2x$. The first valid value is adopted directly, and values outside 0 to 10000 ms are ignored. If a member reports 8, 8, 200, 8, 8, 8 in succession, the host obtains 8, 8, 46.4, 38.7, 32.6, 27.7, so a single outlier does not immediately lengthen the wait of the whole room by much.

| $R$ (ms) | $c$ (ms) | BeatSync term | $D$ (ms) | Determined by |
|---:|---:|---:|---:|---|
| 5 | 0 | 400 | 1000 | fixed lower limit |
| 80 | 0 | 400 | 1000 | fixed lower limit |
| 600 | 0 | 1100 | 1100 | RTT |
| 1000 | 0 | 1700 | 1700 | RTT |
| 2000 | 0 | 3000 | 3000 | upper limit |
| 5 | 800 | 400 | 1400 | $c + 600$ |
| 5 | 2000 | 400 | 2600 | $c + 600$ |
| 1000 | 2000 | 1700 | 2600 | $c + 600$ |

The table is computed from the formula. For $1.5R + 200$ to exceed 1000, $R$ must be larger than about 533 ms, which practically never occurs in a home network; in a room without manual compensation the lead is therefore essentially fixed at 1 s. `LanRoomStartBarrierTest` asserts the cases with an RTT of 0 and 1000 ms and a compensation of 20 and 2000 ms.

### 3.6 Silent preroll and phase estimation

#### 3.6.1 Uncertainty of cold-start output latency

The latency between a call to `AudioTrack.play()` and the actual emission of sound depends on whether the mixer thread is already running, whether the hardware has just resumed from a low-power state, and which route the output takes; the application cannot know this value in advance. #704 recorded the start-up time of each route on its previous use and started earlier by the same amount the next time. That approach depends on consistent historical samples and fails as soon as the route changes.

The current approach handles the uncertain part in advance. The output is first made to run and to play silence continuously; only after the hardware reports stable timestamps is the frame at which music begins determined. At that point the output is already advancing at a constant rate, and the question changes from "how long does start-up take" to "which frame will be played at a given instant", which can be computed.

#### 3.6.2 Output thread loop

Warm-up and writing both run on the playback thread of the player, once every 10 ms. Silence and music are written into the same AudioTrack, and the silent frames preceding the first music frame are counted separately, so the playback position reported externally does not advance during warm-up. The implementation is in [`LanHardwareAudioOutput.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/lan/timing/LanHardwareAudioOutput.kt) and [`LanHardwareAudioClock.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/lan/timing/LanHardwareAudioClock.kt).

```text
pump(every 10 ms):
    if plan changed or already failed:  abort
    read playback head, frames written, underrun count
    if it was ready before and no new stable timestamp for 250 ms:  fail
    if the underrun count increased:    fail, marked as underrun
    if it was ready before and data is queued and the head did not move for 250 ms:  fail

    stamp = poll_timestamp()            # may be null
    if stamp:  window.add(stamp);  reference = window.reference(now)
    if reference exists and is older than 250 ms:   abort

    if a commit was requested and the first frame is not set:
        firstFrame = plan(reference saved at commit, deadline)
        if it cannot be placed:         abort

    target = head + frames for 200 ms
             (while the head is still 0: the larger of start threshold and buffer size)
    write silence in blocks of at most 20 ms up to target or firstFrame,
        stopping exactly at firstFrame
    run again in 10 ms

write_music(buffer):
    if first frame not set or silence has not reached firstFrame:  refuse, music stays upstream
    if this is the first block and less than 10 ms remain to the deadline:  abort
    write the music
```

Maintaining about 200 ms of queued data is a compromise between two risks: too little queued data invites underruns, while too much may leave the position of `firstFrame` already occupied by silence when the first frame is committed.

The output must be an unused PCM output. 8-bit PCM, hardware passthrough and tunnelled playback are not supported and are reported as a failure.

#### 3.6.3 Timestamp acquisition

`AudioTrack.getTimestamp` [4] returns a pair of values: a frame position $f$ and the time at which that frame was or will be presented. This time is referenced to `System.nanoTime`, whereas the clock estimate uses `elapsedRealtimeNanos`; the two clocks behave differently while the device is suspended, so a conversion is required. The code reads both clocks in one operation:

```text
poll_timestamp():
    if there is no single known output device:  return null
    if not getTimestamp(ts):                   return null
    e1 = elapsedRealtimeNanos();  m = nanoTime();  e2 = elapsedRealtimeNanos()
    if e2 - e1 > 2 ms:              return null        # interrupted in between
    t = (e1 + e2) / 2 + (ts.nanoTime - m)
    if now - t > 250 ms:            return null        # too old
    return (ts.framePosition, t, device, sample rate)
```

When $e_2 - e_1$ does not exceed 2 ms, using the midpoint as the time of $m$ introduces an error of at most 1 ms. This error is randomly distributed across samples, and the subsequent median operation further reduces its effect.

#### 3.6.4 Phase and stability criteria

If the output advances uniformly at sample rate $r$, the time at which frame 0 would be played is a constant. Each timestamp is converted into this quantity, referred to as the phase:

$$p_i = t_i - \frac{1000\thinspace f_i}{r}$$

When all $p_i$ are close to one value, the output is stable; jumps in $p_i$ indicate that the output has stalled or that the timestamps reported by the device are themselves jittery. The estimator takes the samples with distinct frame positions from the last 1000 ms, at most 64, and uses the median phase $c$ as its estimate. The median is used because an occasional faulty timestamp tends to deviate strongly and would bias a mean.

```text
reference(now):
    current = samples in the window from the last 1000 ms   # one per frame position
    if size(current) < 5:                          return null
    c       = median(p)
    inliers = { i : |p_i - c| <= 5 ms }
    if size(inliers) < 5:                          return null
    if size(inliers) < 80% * size(current):        return null
    if median(|p_i - c|) > 2 ms:                   return null   # over all samples
    if time span of the inliers < 500 ms:          return null
    f = largest frame position among the inliers
    t = c + 1000 * f / r                           # from the median phase, not its own stamp
    if now - t > 250 ms or no inlier has been presented yet:     return null
    return (f, t)
```

| Parameter | Value | Purpose |
|---|---:|---|
| Window | 1000 ms, at most 64 | Covers several hardware updates |
| Minimum inliers | 5 | Avoids a decision based on one or two timestamps |
| Share of inliers | at least 80% | Tolerates a few faulty samples |
| Inlier distance | 5 ms | Rejects jumps |
| Median deviation | at most 2 ms | Rejects outputs with strong overall jitter |
| Time span | at least 500 ms | Rejects a brief steady phase right after start-up |
| Validity of a timestamp | 250 ms | Rejects a stalled output |
| Queue limit | at most 350 ms beyond the reference frame | Ensures that the first-frame position has not yet been written |

These parameters are defined in [`LanPrerollTimestampWindow.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/lan/timing/LanPrerollTimestampWindow.kt) and `LanHardwareAudioClock.kt`. Together they impose an implicit requirement on the device: timestamps must be updated at least every 250 ms, otherwise 5 distinct frame positions cannot be collected within 1000 ms. A device with slower updates never becomes ready, and the whole room then cannot start. Warm-up waits at most 5 s before a failure is reported.

### 3.7 First-frame placement

#### 3.7.1 From the common instant to a frame index

On receiving $O$, the member first converts it to its local clock. $n$ denotes the manual compensation set by the user; a positive value indicates a longer external latency on this device and therefore an earlier start:

$$T = O - \hat\theta - n$$

$T$ is the time at which the requested position should be played. In general, the first PCM delivered by the decoder after a seek does not begin exactly at the requested position. Let $P$ be the requested media position and $A$ the actual position of the first music frame in the pipeline. If $A$ were scheduled at $T$, this device would lead the others by $A - P$. The correct presentation time is

$$T' = T + (A - P)$$

with silence between $T$ and $T'$. $A$ is normally not earlier than $P$. When the file begins with encoder padding (Section 3.7.3), $A$ may be earlier than $P$, by at most 150 ms. The lead check uses the earlier of $T$ and $T'$, so a difference in media position cannot conceal a late start.

The frame index then follows from the reference point $(f, t)$:

$$f_{start} = \left\lceil f + \frac{(T' - t)\thinspace r}{1000} \right\rceil = \left\lceil \frac{(T' - c)\thinspace r}{1000} \right\rceil$$

The second equality follows from $t = c + 1000f/r$ and shows that the result depends only on the median phase. Rounding up delays the first frame by at most the duration of one frame, about 0.021 ms at 48 kHz. If $f_{start}$ is smaller than the number of silent frames already written, that position can no longer be overwritten and the commit fails.

```text
commit_output(O, offset, nudge):
    if output state, compensation or position differ from when it was armed:  return false
    T  = O - offset - nudge
    T' = T + (A - P)
    every 20 ms:
        if min(T, T') - now < 100 ms:          return false
        if the preroll is ready and a phase is available:  save the reference, commit, leave loop
    wait until T'
    return first frame written and nothing failed
```

#### 3.7.2 Worked example

This is again a calculated example. The sample rate is 48 kHz and the output has reported 12 timestamps:

| Frame position | Time (ms) | Phase (ms) | Distance from the median (ms) |
|---:|---:|---:|---:|
| 9600 | 4201.1 | 4001.1 | 0.05 |
| 12000 | 4250.9 | 4000.9 | 0.15 |
| 14400 | 4301.2 | 4001.2 | 0.15 |
| 16800 | 4351.0 | 4001.0 | 0.05 |
| 19200 | 4400.8 | 4000.8 | 0.25 |
| 21600 | 4451.1 | 4001.1 | 0.05 |
| 24000 | 4509.2 | 4009.2 | 8.15 |
| 26400 | 4551.0 | 4001.0 | 0.05 |
| 28800 | 4601.2 | 4001.2 | 0.15 |
| 31200 | 4650.9 | 4000.9 | 0.15 |
| 33600 | 4701.0 | 4001.0 | 0.05 |
| 36000 | 4751.1 | 4001.1 | 0.05 |

With the phases sorted, the median is the mean of the sixth and seventh values, $c = 4001.05$. The seventh row deviates by 8.15 ms and is not an inlier; the remaining 11 are inliers, 91.7% of the total. The median deviation is 0.10 ms and the inliers span 550.0 ms, so all conditions are satisfied. The reference frame is the last inlier, 36000, with a recomputed time of $4001.05 + 750 = 4751.05$ ms.

Let $O = 125000.0$, the offset $\hat\theta = 118500.4$ and the compensation $n = 20$. Then $T = 6479.6$ ms, and the first frame is

$$f_{start} = \left\lceil \frac{(6479.6 - 4001.05) \times 48000}{1000} \right\rceil = \lceil 118970.4 \rceil = 118971$$

This frame is presented at 6479.6125 ms, 0.0125 ms after the target. Deriving the result from a single raw timestamp would give values that differ by 2 to 12 frames, or 0.04 to 0.25 ms, for the other samples, and by 391 frames, or 8.15 ms, for the faulty sample in the seventh row.

If the requested position is $P = 83.000$ s while the first PCM frame lies at $A = 83.021333$ s, then $T' = 6500.933$ ms, the first frame becomes 119995, and the approximately 21 ms in between are silent.

#### 3.7.3 Encoder padding and a common time origin

MP3 and AAC encoders add a short blank section before the recording, from a few hundred to more than two thousand samples. Some files state its length and some do not, and the platforms treat it differently, so the same position in seconds can refer to different sound:

- Media3 removes a stated blank only when the output is newly opened, not after a direct seek. It removes nothing if the length is not stated.
- AVFoundation always removes a stated blank. For AAC it accepts only two forms: `elst` together with an `sbgp` sample group, and `iTunSMPB` in a file that has no `elst` and is not fragmented. In all other cases it removes 2112 samples by convention (47.9 ms at 44.1 kHz, 95.8 ms for HE-AAC); if there is an `elst`, the length in it is removed in addition. The AAC of YouTube and Bilibili belongs to this group.

A room uses one rule: if the file states the blank, positions count from the beginning of the recording itself; otherwise they count from the first decoded sample. On Android, Media3 is kept from trimming and all times are moved forward by the stated length, so that opening and seeking agree. If the stated length exceeds 150 ms (AAC at 12 kHz, for example, where 2112 samples last 176 ms), Media3 still trims it, because the first frame would otherwise lie too early for the room to start. The padding at the end is still removed by Media3. On iOS, the length actually removed by the system is read and added back only if it was removed by convention. What `elst` removed in addition is not added back, which gives the same result as Android. If this cannot be determined, nothing is changed.

The table was measured with test audio that contains one pulse every 0.5 s. The values are the deviation of the pulses from the agreed time in ms; positive means late. The Android columns come from the room engine on an Android 16 emulator, converted with AudioTrack timestamps. The iOS columns come from AVPlayer on macOS. Neither includes a loudspeaker.

| File | Android before (opened / after a seek) | Android after | AVPlayer before | AVPlayer after |
|---|---:|---:|---:|---:|
| MP3, length stated | 0 / +13.0 | 0 | 0 | 0 |
| MP3, not stated | +13.1 / +13.1 | +13.1 | +13.1 | +13.1 |
| M4A, stated in `elst` | 0 / +23.2 | 0 | 0 | 0 |
| M4A, stated in `iTunSMPB` | 0 / +47.9 | 0 | 0 | 0 |
| M4A, not stated | +23.2 / +23.2 | +23.2 | −24.7 | +23.2 |
| M4A, stated in `elst` without `sbgp` | 0 / not measured | 0 | −47.9 | 0 |
| Fragmented M4A, not stated | +23.2 / +23.2 | +23.2 | −24.7 | +23.2 |
| Fragmented M4A, stated in `elst` without `sbgp` | 0 / 0 | 0 | −47.9 | 0 |
| Fragmented HE-AAC, not stated | +95.8 / not measured | +95.8 | 0 | +95.8 |
| FLAC | 0 / 0 | 0 | 0 | 0 |

Files without a stated length keep a constant positive deviation, but it is the same on both platforms, so there is no difference between devices. Two cases are not handled: a seek in a VBR MP3 that relies on an approximate table lands at an inexact position, and Opus is about 73 ms early after a direct seek with the Android decoder, which its timestamps do not show.

### 3.8 Failure detection and interruption handling

Between the commit and the presentation of the first frame, the estimate may still become invalid. The table lists the monitored conditions and the corresponding handling. The common principle is to stop and prepare again rather than play sound at an uncertain position.

| Condition | Detection | Handling |
|---|---|---|
| Output switched, for example headphones plugged in | Device or sample rate in the timestamp changes | Failure |
| Timestamps stall | Ready before, then no new stable observation for 250 ms | Failure |
| Phase drift | Before the first frame, phase differs from the commit by more than 5 ms | Failure |
| Playback head stalls | Data is queued but the head does not move for 250 ms | Failure |
| Underrun | The underrun count of the AudioTrack increases | Failure, marked as insufficient buffer |
| Music arrives too late | Less than 10 ms to the deadline when the first block is written | Abort |
| AudioTrack rebuilt, flushed, or paused before the whole song has been written | Output identifier changes | Failure |

After a failure the device sets its volume to 0 and pauses immediately. During playback the check runs every 200 ms. If the cause is an insufficient buffer, the member sends `SYNC`, and the host stops all members and prepares again from the current position; for any other cause the member reports `LAN_LOAD_FAILED`, and the room becomes paused until a user triggers playback again. The two cases are treated differently because an insufficient buffer is usually resolved by refilling, whereas a route change or abnormal timestamps may recur.

One case needs a second look. When a phone call or another application takes the audio focus, Media3 itself pauses the AudioTrack on its playback thread, and the reason reaches the main thread only afterwards. The check may therefore find a paused output before it knows why, in particular when the main thread was busy. If the player itself paused the output, the check first waits until the playback thread and the main thread have handled the messages already queued on them, normally a few milliseconds and at most 1 s. The reason has arrived by then, and the check looks again: a loss of audio focus is an interruption and follows section 3.4, so an ordinary member stops only itself while the host pauses the whole room; an empty buffer leads to `SYNC`; and a pause that is still unexplained counts as a failure. All other failures are reported without this wait.

The 5 ms phase check applies only before the first frame is presented; afterwards the reference becomes the rolling window. Otherwise the normal rate difference between the output clock and the system clock would accumulate to 5 ms and normal playback would be classified as a failure; the description of #781 records this correction. One test runs the output clock 100 ppm slow for 80 s of continuous playback and requires that no failure be reported.

[`LanPrerollTimestampWindowTest.kt`](../../modules/playback/runtime/src/test/java/moe/ouom/neriplayer/core/player/lan/timing/LanPrerollTimestampWindowTest.kt), `LanPrerollFramePlanTest.kt`, `LanPrerollMediaAnchorTest.kt` and `LanPrerollClockTest.kt` cover these formulas and failure conditions. For example, with a timestamp placing frame 48000 at 1000 ms and a deadline of 2000 ms, the first frame must be 96000; with a deadline of 1000.01 ms it must be 48001. The emulator test [`LanPrerollPlaybackInstrumentedTest.kt`](../../modules/playback/runtime/src/androidTest/java/moe/ouom/neriplayer/core/player/lan/LanPrerollPlaybackInstrumentedTest.kt) confirms on a real Media3 pipeline that no music byte is written before the deadline, that a late commit is rejected, and that the output remains silent after cancellation. None of these tests examines the time at which the loudspeaker emits sound.

### 3.9 Manual compensation during playback

Hardware timestamps do not reflect the latency of Bluetooth coding, external amplifiers or processing inside a loudspeaker, so the user can apply a manual compensation between −2000 and 2000 ms. Rebuilding the output for an adjustment during playback would cause an interruption; the code therefore modifies the PCM stream directly, dropping frames to move earlier and inserting frames of silence to move later.

Let $n_0$ be the compensation already included at the start and $n$ the new target. The net number of dropped frames is then

$$N = \mathrm{round}\left(\frac{n\thinspace r}{1000}\right) - \mathrm{round}\left(\frac{n_0\thinspace r}{1000}\right)$$

```text
when the target changes:  target = N
before every write:
    if queued data < 100 ms or timestamps are stale or the write is not frame-aligned:
        write unchanged
    if net > target:  insert silence in blocks of 20 ms, net -= frames inserted
    if net < target:  skip min(available, target - net) frames of the buffer, net += frames skipped
    record (hardware frame, music frame, whether music advances from here)
```

The target is expressed as an absolute value and differences are never accumulated, so repeated slider movements that return to the origin leave no residual rounding error. At 44.1 kHz, for example, changing the compensation from 0 to 1 ms corresponds to 44 frames (exactly 44.1) and 2 ms to 88 frames (exactly 88.2), and returning to 0 makes the net value exactly 0. At 48 kHz, 20 ms corresponds to 960 frames.

After insertions and drops, the number of frames played by the hardware no longer equals the number of music frames advanced. The code records the correspondence in a list of breakpoints and converts the playback position accordingly: the music position is held constant during inserted silence and jumps forward at a drop. Breakpoints more than 1 s behind the playback head are pruned so that the list does not grow without bound during prolonged adjustment. The implementation and tests are [`LanPcmNudgeFrameMap.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/lan/timing/LanPcmNudgeFrameMap.kt) and [`LanPcmNudgeFrameMapTest.kt`](../../modules/playback/runtime/src/test/java/moe/ouom/neriplayer/core/player/lan/timing/LanPcmNudgeFrameMapTest.kt). No fade is applied at the edit point, so a faint click may occur; its audibility has not been evaluated in a listening test.

If the compensation changes during preparation, the first-frame plan becomes invalid; the member waits 150 ms to confirm that the user has finished adjusting and then requests that all members prepare again.

### 3.10 Drift handling after the start

Playback speed is fixed at 1.0. After the start, hardware timestamps continue to be used to detect a stalled output, and the deviation from the planned position is also computed, but it is written only to the diagnostic log and is not used for correction.

#704 implemented automatic correction. It compared the output position with the planned position, played at 1.002 or 0.998 times the nominal speed after two successive deviations of at least 5 ms in the same direction, and stopped once the deviation returned within 2 ms; it abandoned correction if the deviation exceeded 250 ms or two successive observations differed by more than 12 ms. A speed change of 0.2% removes 2 ms per second, so reducing a 5 ms deviation to the 2 ms stopping line takes about 1.5 s. #781 removed this mechanism and plays at 1.0 speed throughout; no acoustic comparison of the two approaches exists.

The effect of the removal can be estimated. If the audio clocks of two devices differ in rate by $\rho$, the deviation grows linearly with time:

| Assumed rate difference | 4 minutes | 10 minutes | 60 minutes | Time to reach 5 ms |
|---:|---:|---:|---:|---:|
| 10 ppm | 2.4 ms | 6.0 ms | 36.0 ms | 500 s |
| 20 ppm | 4.8 ms | 12.0 ms | 72.0 ms | 250 s |
| 50 ppm | 12.0 ms | 30.0 ms | 180.0 ms | 100 s |
| 100 ppm | 24.0 ms | 60.0 ms | 360.0 ms | 50 s |

The table is arithmetic based on assumed rate differences, not a measurement. Every change of track, seek and resumption realigns the devices and resets the drift to zero, so tracks of ordinary length are affected only slightly, whereas long mixes and spoken-word content are affected noticeably. Speed correction carries risks of its own: the deviation on which it acts includes the clock-estimation error, so a jump of a few milliseconds in the estimate triggers an unnecessary speed change, and any speed change requires resampling or time stretching. As of 2026-12-21, no data indicate which of the two approaches sounds better.

### 3.11 Audio distribution

#### 3.11.1 Source selection on the host

The host tries the following sources in order: a complete playback cache already on the phone, a local file, the music server, an address already resolved by the player, and a newly resolved address. For a complete cache it first computes the SHA-256 and checks the cache version before and after copying, to prevent reading while the cache is being written. Members access only the HTTP server of the host; origin addresses and login data never leave the host phone, and error responses do not contain origin addresses. As of 2026-12-21, sources that offer only HLS cannot be relayed, because the relay operates on byte offsets whereas HLS is a list of segments.

The host makes the source available as soon as it has been opened, without waiting for the download to complete, so members can play while the download continues.

#### 3.11.2 Consistency via ETag

Several devices read the same track from different positions, and the host may have to issue further requests to the origin. If the origin replaced the file between two requests, or a load balancer routed a request to a copy with a different encoding, the concatenated bytes would form corrupted audio. A strong HTTP ETag guarantees that identical tags denote identical bytes; a weak ETag or the absence of an ETag provides no such guarantee. The code accordingly follows two paths.

| Item | With a strong ETag | Without a strong ETag |
|---|---|---|
| Storage | Memory, 256 blocks of 16 KiB, 4 MiB in total | Private temporary file, unlinked right after creation |
| Requests to the origin | Reopened on demand with `If-Match` and `Range` | A single response, read from start to end |
| Checks when reopening | ETag, total length and start position must all agree | Never reopened |
| Seek forward | Reads directly from the new position | Waits until the download reaches the position |
| Repeated reads | Requested again after eviction | Read from the temporary file |
| Failure | `SOURCE_CHANGED`, the source is resolved again | Insufficient disk space fails only the affected reader |

```text
read_block(offset):                     # path with a strong ETag
    if block is cached:                 return block
    if a task is already fetching it:   wait for it; several members share one download
    if blocks waiting >= 16:            refuse
    worker (4 in total):
        find an upstream connection positioned exactly at offset (at most 4 are kept)
        if none:  open with  Range: bytes=offset-,  If-Match: etag
        if ETag, total length or start position of the response differ:  fail SOURCE_CHANGED
        read 16 KiB, put it into the cache, evict the least recently used block
```

Calculated from the bit rates, 4 MiB holds about 105 s at 320 kbps and about 24 s of lossless PCM at CD resolution. The read positions of the devices usually differ by only a few seconds and fall within the window, so most data is fetched from the origin only once. The temporary-file path checks the disk after every 4 MiB written and always keeps 16 MiB free. The implementation is in [`LanRelayWindow.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/lan/relay/LanRelayWindow.kt) and [`LanRelaySpool.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/lan/relay/LanRelaySpool.kt).

#### 3.11.3 Access limits for members

The HTTP server of the host accepts only `GET` and `HEAD`. The identifier in the path is a random UUID, every request must carry the member's own token, and responses are declared non-cacheable. Each member may hold at most 2 progressive transfers at a time, and the whole room at most 16; when all 24 worker threads are busy, the server answers 503 and requests a retry after 1 s. A request may contain only one byte range. There is no separate rate control: when a member reads slowly, its TCP receive window pauses the writes on the host side, and the shared block cache is not blocked for the other members by a single slow member. The implementation is in [`LanMediaServer.kt`](../../modules/ltwlan/src/main/java/moe/ouom/neriplayer/lanltw/media/LanMediaServer.kt).

Responses containing a web page, a playlist or JSON are detected and rejected, so that an error page of the origin is not relayed as audio. `LanRelayWindowTest`, `LanRelaySpoolTest` and `LanRemoteRelayTest` use a simulated local origin to verify the validation on reopening, incorrect range responses, replay of only the first 4 MiB, slow and fast readers in parallel, and insufficient disk space. The behaviour of real platforms is outside the scope of these tests.

### 3.12 Error budget

The table collects the error contributions from the clock to the listener's ear. The column "Known size" is filled in only where a basis exists.

| Stage | Content | Known size | Basis |
|---|---|---|---|
| Clock | Asymmetry of the two directions | At most $RTT/2$; not measured on Wi-Fi | Section 3.1.2; loopback data inside one computer in section 6.3 |
| Clock | Rate difference while a sample ages | At most about 1.9 ms at 50 ppm | Calculated, assumed rate difference |
| Clock conversion | Gap between reading two system clocks | At most 1 ms per sample | Limit in the code |
| Phase estimate | Timestamp jitter | Accepted only with a median deviation of at most 2 ms; not measured on real phones | Limit in the code |
| First-frame rounding | Rounded up to a frame | At most 0.021 ms (48 kHz) | Calculated |
| Media position | Position of the decoder's first frame | Compensated by $A - P$; encoder padding is unified as described in Section 3.7.3, and the two platforms differ by at most 0.1 ms on the test files | Sections 3.7.1, 3.7.3 |
| Device output | Converter and loudspeaker after the timestamp | Not measured | None |
| External equipment | Bluetooth, amplifier, processing in the loudspeaker | Not measured, manual compensation only | None |
| During playback | Rate difference of the audio clocks | 30 ms in 10 minutes at 50 ppm | Calculated, assumed rate difference |
| Propagation in air | Difference in distance from the listener to the devices | About 2.9 ms per metre | Calculated |

The contributions most likely to dominate are precisely those that have not been measured, so the known rows cannot be summed to obtain a total error. The output errors of two devices of the same model may be similar and cancel, a premise that does not hold for different models.

## 4. Online listening-together method

### 4.1 Roles and authority

The client communicates over WebSocket with a separate server, [NeriPlayer-LTW](https://github.com/TheSmallHanCat/NeriPlayer-LTW). A room has one controller, and all other participants are listeners. The server holds the room state and assigns a number to every change; client operations are first sent to the server, which merges them and distributes the new state to all participants. The server source resides in another repository; this article describes its behaviour solely on the basis of the client code and has not verified the server implementation.

The server does not relay audio. Each participant streams from the music platform independently, and the controller may choose to share the resolved direct link together with the state, for listeners who are not entitled to play the track.

When the controller goes offline, the room enters a "controller offline" state, and the client displays the remaining time of a 10-minute grace period. A disconnected client retries at most 70 times, with intervals of 1.5, 3, 5 and 8 s and 12 s thereafter, each with a random variation of ±20%. A source comment explains the figure of 70: even if every interval takes its shortest value, the total duration must exceed these 10 minutes. With the shortest intervals it amounts to 647.6 s, which does exceed 600 s.

### 4.2 Messages

The room state centres on a compact playback description, from which listeners derive the position at which they should currently be, so the server does not need to push positions continuously.

| Field | Meaning |
|---|---|
| `state` | `playing` or `paused` |
| `basePositionMs` | Playback position at some moment |
| `baseTimestampMs` | Server time of that moment |
| `playbackRate` | Speed |
| `repeatMode`, `shuffleEnabled` | Playback mode |

| Message or event | Direction | Purpose |
|---|---|---|
| `welcome` | server to client | Complete state after connecting |
| `room_state_updated` | server to client | New state with `version`, `causedBy`, `nowMs` and `expectedPositionMs` |
| `PLAY`, `PAUSE`, `SEEK`, `SET_TRACK`, `SET_QUEUE` | controller to server | Change the state directly |
| `REQUEST_PLAY` and so on | listener to server | Request a change, subject to the room settings |
| `HEARTBEAT` | controller to server | Report its own actual position |
| `np_ping`, `np_pong` | both | Clock synchronisation and keep-alive |
| `REQUEST_LINK`, `LINK_READY`, `LINK_UNAVAILABLE` | both | Request and provide direct links |

The controller sends a heartbeat when it has sent no other event for 22 s, or 25 s while paused. The heartbeat keeps the room state aligned with the actual progress of the controller, whose playback may itself stall for buffering.

Based on `version`, a client accepts only states that are not older than its current one. Operations sent by the controller itself are recognised and ignored when the server echoes them; otherwise a seek just performed locally would be executed a second time by its own echo. Playback operations triggered remotely are flagged and are not reported again as local operations.

### 4.3 Clock

The client sends a ping every 20 s and obtains the server time $s$ from the reply. With $w$ the local time of sending and $\mathrm{RTT}$ the round trip, the sample is

$$x = s - \left(w + \frac{RTT}{2}\right)$$

This is the special case $t_1 = t_2 = s$ of the formula in section 3.1: the server processing time is not removed, and the error is again half the difference between the two directions. With 80 ms outward and 220 ms back, the error is −70 ms. Samples with a round trip above 30 s are discarded. The first round-trip sample is adopted directly, and subsequent samples are smoothed exponentially:

$$\theta \leftarrow 0.7\thinspace\theta + 0.3\thinspace x$$

Before the first round-trip sample is available, the server time carried by other messages may provide a rough initial value that does not account for network delay. Once a round-trip sample exists, such one-way samples are no longer used.

The step response of the exponential smoothing is $0.7^n$. For a sudden change of 100 ms in the true offset, the residual error is as follows:

| Samples received | 0 | 1 | 2 | 3 | 5 | 7 | 10 |
|---|---:|---:|---:|---:|---:|---:|---:|
| Residual error (ms) | 100.0 | 70.0 | 49.0 | 34.3 | 16.8 | 8.2 | 2.8 |
| Time elapsed (s) | 0 | 20 | 40 | 60 | 100 | 140 | 200 |

The table is computed from the formula. The code uses integer arithmetic that truncates towards zero, so convergence from below stops 3 ms short of the target. Compared with the correction threshold of 600 ms, both effects are negligible.

The clock used here is the wall clock of the device, whereas the LAN mode uses the monotonic clock. If the system adjusts its time during playback, the offset shifts abruptly by the same amount and requires several samples to recover; a shift of more than 600 ms triggers an unnecessary speed change or seek. A reconnection clears the offset and adopts the first sample again.

Neither probe pairs nor minimum-delay selection are used here; smoothing suppresses random fluctuation but not a fixed asymmetry. Relative to the threshold of 600 ms, this precision is sufficient. The implementation is in [`ListenTogetherSocketHealthOwner.kt`](../../modules/listentogether/src/main/java/moe/ouom/neriplayer/data/ltw/session/connection/ListenTogetherSocketHealthOwner.kt).

### 4.4 Expected position

$$P = P_0 + (t_{local} + \theta - t_0)\cdot v$$

$P_0$, $t_0$ and $v$ are the base position, base time and speed in the state, and $t_{local}$ is the current local time. While paused, $P = P_0$. With repeat-one the result is taken modulo the track duration; otherwise it is limited to the duration. If `baseTimestampMs` is invalid, the current time is substituted, so that the difference does not push the position to an implausibly large value.

For example, with $P_0 = 60000$ ms, $t_0 = 1000000$, a local time of 1004850, $\theta = 150$ and $v = 1$, the result is $P = 60000 + 5000 = 65000$ ms.

If a server message already contains `expectedPositionMs`, the client uses that value directly. The value was computed on the server and then subject to one downlink delay, which is not compensated and leaves the listener behind by tens to hundreds of milliseconds. Subsequent periodic checks use the local formula and are not affected.

### 4.5 Correction

On every new state, and in the periodic check that listeners run every 8 s, the client compares the expected position with the local one. Let $e = P - P_{local}$, positive when the local device is behind.

| $\lvert e \rvert$ | Action |
|---|---|
| Below 600 ms | None |
| At least 600 ms and below 1500 ms | Speed change of 3% (0.97 or 1.03) |
| At least 1500 ms and below 2500 ms | Speed change of 5% (0.95 or 1.05) |
| Above 2500 ms (5000 ms when caused by a heartbeat, 800 ms while paused, 500 ms on a change of track) | Seek |

The graduation matches the action to the magnitude of the error: a very small error does not justify interrupting playback, a medium error is recovered smoothly by a speed change, and for a large error a speed change would take too long, leaving a seek as the only option.

```text
on_state(state, cause):
    if state.version is older than the accepted one:        return
    if muted because headphones were unplugged, and not resumed by hand:  return
    if track or queue position changed:  load the new track, note the time
    e = expected position - local position

    if within 800 ms of a change of track and cause is a passive update:  treat e as 0
    if a passive update asks for position 0 and more than 2 s were played:  treat e as 0   # suspicious state
    if a seek is needed(e, cause):   reset speed to 1.0, seek to the expected position
    else if a speed change is allowed:  set the speed from the table
    else:                            reset speed to 1.0
    play or pause as the room state says

recheck(every 1 s while the speed is not 1.0):
    if disconnected, now controller, paused, other track or player not ready:  reset to 1.0, stop
    if |e| >= 2500:  synchronise again from the room state, stop
    if |e| < 600:    reset to 1.0 and stop if this is the second time in a row
    else:            update the speed from the table
```

A speed change is permitted only if the device is playing, its buffer is ready, no load is pending, and USB exclusive output is not in use. The controller never corrects itself, since the other participants follow it. A comment in [`ListenTogetherPlaybackSyncPolicies.kt`](../../modules/listentogether/src/main/java/moe/ouom/neriplayer/data/ltw/playback/ListenTogetherPlaybackSyncPolicies.kt) gives the reason for excluding USB exclusive output: that output pins the engine speed to 1, and any other speed would force it off the native path.

A gap exists between the 5000 ms threshold for heartbeats and the 2500 ms upper limit for speed changes. With an error of 3000 ms, a check caused by a heartbeat neither seeks nor changes the speed, and the seek occurs only at the next 8 s periodic check, which uses the 2500 ms threshold. An error of exactly 2500 ms behaves similarly: the speed-change range excludes 2500 ms and the seek condition requires strictly more than 2500 ms, so a check triggered by a state update takes no action.

### 4.6 Convergence of a 1 s error

A speed change of 3% advances playback by an additional 30 ms per 1 s. On this basis an error of 1000 ms would require 33.3 s to be eliminated, but the controller does not correct all the way to 0: it returns to normal speed once the error has been below 600 ms in two consecutive checks. Stepping through one check per second gives the following results:

| Initial error (ms) | Course | Speed 1.0 restored after | Residual error (ms) |
|---:|---|---:|---:|
| 620 | 3% for two steps | 2 s | 560 |
| 1000 | 3% throughout; 610 ms at 13 s, 580 ms at 14 s | 15 s | 550 |
| 2000 | 5% for the first 11 s down to 1450 ms, then 3% | 41 s | 550 |
| 2400 | 5% for the first 19 s down to 1450 ms, then 3% | 49 s | 550 |

This is a simulated calculation assuming exact readings of the local position, a speed change that takes effect immediately and no new room state in the meantime. After an error arises, up to another 8 s may elapse before the periodic check detects it; this interval is not included in the table.

The speed change thus only brings the error back below 600 ms, and the remaining several hundred milliseconds persist until the next change of track or seek. The requirement of two consecutive confirmations prevents momentary fluctuations in the position reading from toggling the speed. The most direct way to obtain higher precision would be a stopping threshold below the triggering threshold; as of 2026-12-21, both are 600 ms.

### 4.7 Disconnection, stalls and safety pauses

The periodic check of a listener runs every 8 s and handles three kinds of anomaly. A gap in the received version numbers indicates a missed update, and the next check fetches the complete state over HTTP; the same occurs when the WebSocket has delivered no message for more than 45 s, with at least 30 s between two such fetches. If the device reports that it is playing but its position has not advanced for 8 s, it is considered stuck, resynchronises and requests the direct link again, at most once in 12 s. When the application returns to the foreground it also sends a ping and reconnects if no reply arrives within 5 s.

User operations made while disconnected are kept in a queue of at most 8 entries and sent after reconnection. A listener request that is not reflected in the room state is retried at intervals of at least 3 s, sent at most 4 times, and abandoned after 18 s.

When a listener unplugs the headphones, the device mutes and pauses, and subsequent room updates do not cause it to resume through the loudspeaker until the user explicitly resumes. Resumption first fetches the latest state and then seeks to the current position of the room.

### 4.8 Tests

The unit tests under [`modules/listentogether`](../../modules/listentogether/) use a simulated clock and a simulated player to verify the following rules: clock smoothing, one-way samples used only as an initial value, the four speed levels, continued correction at exactly 600 ms, return to normal speed only after two consecutive confirmations, the grace period after a change of track, outdated states having no effect, and the rate limit of the periodic check. No test covers the real server, a real network or the actual error between two devices.

## 5. Verification setup

| Level | Content | What it can establish |
|---|---|---|
| Algorithm comparison | The pinned BeatSync source run on a computer and compared with the port field by field, tolerance 10⁻⁶ | The port agrees with upstream |
| Loopback network | Windows desktop JVM, client and server on one machine, 4 rounds with 240 probe pairs in total for each server | Cost of the WebSocket library and of scheduling |
| Unit tests | Barrier, generations, slow members, preroll window, first-frame placement, compensation | Decision logic |
| Emulator | Media3 playback on Android 15 and API 37 emulators | Control path; emulator timestamps do not represent a real loudspeaker |
| Two phones | Functional check with two phones in #632 | The feature works; no error value |

The loopback experiment proceeded as follows. The two servers were run alternately for 4 rounds each. Each round first discarded 10 warm-up pairs and then recorded 60 pairs, while a second connection exchanged control messages concurrently to emulate other members in the room. The probes of a pair were 25 ms apart. The raw data of every pair is stored in [`websocket-loopback.json`](../../tools_pub/beatsync-prototype/results/websocket-loopback.json), and the procedure for running the experiment is given in the [prototype notes](../../tools_pub/beatsync-prototype/README.md).

The "pure rate" is the share of probe pairs that pass the ±5 ms spacing check; p50, p95 and p99 denote percentiles.

## 6. Results

### 6.1 Algorithmic agreement

The prototype agreed with upstream in 1,516 scenarios (16 edge cases and 1,500 generated ones). The Kotlin estimator additionally passed a 95-row reference trace and a continuous trace of 2,048 probe pairs ([#704](https://github.com/cwuom/NeriPlayer/pull/704)). This establishes that the port did not alter the algorithm, but it does not establish the accuracy of the algorithm on a wireless network.

### 6.2 Loopback round-trip time

| WebSocket server | p50 (ms) | p95 (ms) | p99 (ms) | Max (ms) | Pure rate |
|---|---:|---:|---:|---:|---:|
| Java-WebSocket | 1.1323 | 1.6761 | 1.8668 | 2.6281 | 240/240 |
| Ktor CIO | 1.3848 | 2.0774 | 3.8499 | 15.9717 | 237/240 |

The data is in [`websocket-summary.json`](../../tools_pub/beatsync-prototype/results/websocket-summary.json). The project uses Java-WebSocket. The two servers record $t_1$ at different points, so the difference reflects both the cost of the library and the different measurement points. The experiment did not involve Wi-Fi and cannot be used to infer delays between phones.

### 6.3 Offset error in the loopback data

The same data can be used to address a question not discussed in the original report. Client and server read the same `System.nanoTime` within one process, so the true offset is exactly 0 and each estimated offset is itself the error. The table is a recalculation by this article from the saved data; the experiment was not rerun. "Best of each pair" denotes the sample with the smaller RTT after the spacing check. "Window of 16" denotes a sliding selection by the rules of section 3.1.4 within a round; neighbouring windows overlap heavily and are not independent samples. Percentiles use the nearest-rank method.

| Server | Treatment | Count | p50 (ms) | p95 (ms) | p99 (ms) | Max (ms) |
|---|---|---:|---:|---:|---:|---:|
| Java-WebSocket | Single probes | 480 | 0.1719 | 0.4432 | 0.5913 | 0.8272 |
| Java-WebSocket | Best of each pair | 240 | 0.1650 | 0.4137 | 0.5082 | 0.5613 |
| Java-WebSocket | Window of 16 | 180 | 0.1218 | 0.2357 | 0.2357 | 0.2357 |
| Ktor CIO | Single probes | 480 | 0.3832 | 0.6110 | 0.8373 | 7.4692 |
| Ktor CIO | Best of each pair | 237 | 0.3528 | 0.5877 | 0.7541 | 0.7985 |
| Ktor CIO | Window of 16 | 177 | 0.2173 | 0.3246 | 0.4007 | 0.4007 |

Four observations follow from the table. First, no sample has an error above $RTT/2$; the largest ratio is 0.9361, consistent with the bound of section 3.1.2. Second, window selection is effective: the maximum error for Java-WebSocket falls from 0.8272 ms to 0.2357 ms. Third, the error has a fixed sign. The mean offset of single probes is +0.205 ms (Java-WebSocket) and +0.436 ms (Ktor CIO), so the outward trip is consistently slightly slower than the return trip. This is the fixed asymmetry described in section 3.1.2, which neither selection nor averaging removes.

The fourth observation concerns the pair check. The 3 discarded pairs all come from Ktor CIO and share the same pattern: the first probe has an RTT of about 16 ms and an error of about 7 ms, while the second is entirely normal. Selecting the smaller RTT within these pairs would have chosen the normal probe in any case. When the check is omitted from the calculation, the maximum error of the window output is unchanged at 0.2357 and 0.4007 ms. On this data set the effective mechanism is therefore the minimum-RTT selection, and the pair check provides no additional benefit; whether it is effective on a congested wireless network requires a separate measurement.

### 6.4 Test coverage

| Version | Result |
|---|---|
| #704 | 124 LAN and 2,292 playback runtime JVM tests and 13 tests on an Android 15 emulator passed |
| #781 | 779 related JVM cases (270 LAN, 254 LAN playback runtime, 163 model, 92 app) and 12 cases on an API 37 emulator passed |

The figures are taken from the pull request descriptions. The number of cases reflects the coverage of the rules and is unrelated to synchronisation precision.

### 6.5 Acoustic synchronisation error

Not measured. The description of [#704](https://github.com/cwuom/NeriPlayer/pull/704) states that the P95 of the start offset over 30 runs and the drift over ten minutes still require recordings with a shared clock; the description of [#781](https://github.com/cwuom/NeriPlayer/pull/781) states that software synchronisation does not imply zero acoustic latency. #632 includes screenshots of two phones captured in the same second; the seconds displayed on screen show at most that the error is below 1 s and cannot serve as a measure of synchronisation precision. The online mode likewise has no error measurement, and the thresholds in section 4 specify only when correction begins; they must not be interpreted as the achieved precision.

## 7. Negative results and abandoned approaches

None of the following changes is accompanied by a before-and-after acoustic comparison; only the change itself and the reason given at the time can be stated.

In the first version of #632, playback used Web Audio inside a WebView. This allowed the front-end logic of BeatSync to be reused directly and provided sample-accurate start timing. Its drawback was that the whole track had to be downloaded and decoded first, with limits of 200 MiB for the file and 512 MiB after decoding, so slower members faced long waits. That version corrected deviations above 150 ms by a seek. #704 replaced it with progressive playback through Media3. As of 2026-12-21, rooms no longer use this engine, but `LanWebAudioEngine` and its web assets remain in the source tree, referenced only by one device test.

Early versions executed the BeatSync clock script inside the application with QuickJS, which guaranteed agreement with upstream. #704 replaced it with a Kotlin port, removing a script engine, and relies on the comparison tests of section 6.1 to ensure identical results.

Drift correction by a 0.2% speed change was introduced in #704 and removed in #781; section 3.10 gives its parameters and effect. The design note of #704 reports that injected errors of about ±35 ms on an emulator triggered correction in both directions as intended. This verifies the control logic; it does not demonstrate any improvement in perceived quality or precision.

#704 also learned the start-up latency of each output route and started correspondingly earlier at the next start. The mechanism required two consistent samples first and was ineffective for a first start or a freshly switched output. #781 replaced it with silent preroll, and the old logic is retained for calls that do not pass the barrier.

Early rules allowed a member that missed the instant to reschedule itself. #781 changed this to waiting for all members, with the consequence that one slow device, or one with a poor network connection, holds up the whole room; in the worst case, resolution, loading and warm-up exhaust 45 s, 30 s and 30 s in succession before a failure is reported.

Before #781 the host left a member that failed to load or timed out out of that start. #781 dropped this together with the rescheduling, so silent members were counted as well; they were made to report a failure at once so that nobody waited the full 30 s. As a result, after one member answered a phone call the others could not change the track, seek or resume until that member resumed by hand. The reason for waiting for everyone is that slower devices would catch up on their own and sound at different times, which does not apply to a device that makes no sound. Since 2026-12-28 silent members no longer count for a start; failures for any other reason still stop the room.

## 8. Limitations and threats to validity

1. No acoustic measurement exists, which is the largest gap. The potentially dominant error contributions in section 3.12 are all unknown.
2. The offset estimate assumes symmetric trips. Wi-Fi power saving, roaming or one-directional congestion on phones can produce a persistent asymmetry that the pair check does not detect and that minimum-delay selection only mitigates. The code holds a CPU wake lock and a Wi-Fi lock while a room exists to reduce the effect of power saving; the effect of these locks has not been measured.
3. An old sample with a very small RTT may remain in use for up to about 37.5 s. If the device roams from one access point to another in that interval, the offset is not updated promptly.
4. Drift is not corrected after the start, so the error over long tracks depends on the crystals of the two devices.
5. A device whose timestamps are updated at intervals longer than 250 ms cannot pass the preroll and prevents the whole room from starting. Which device models behave in this way has not been surveyed.
6. The LAN mode uses only the system audio output. A device with USB exclusive output enabled rejects loading with an `OUTPUT` error during preparation, and the start of the room fails as a consequence.
7. Samples discarded by the decoder after a seek cannot be recovered and manifest as a short silence.
8. Any member leaving or losing its connection pauses the room. Under unstable signal conditions, one member dropping out repeatedly interrupts all participants repeatedly.
9. Joining a LAN room requires no passcode and the transport is unencrypted, so the mode is suitable only for trusted networks.
10. All devices must use protocol version 9; older versions are rejected.
11. Speed changes in the online mode only bring the error below 600 ms, so a residual difference of about half a second may persist after settling.
12. The online mode depends on the platforms returning the same version of a recording. If versions differ in the length of their intros, equal positions do not imply equal content.
13. Section 6.3 rests on a single run on one computer; the window samples overlap, and the percentiles describe only that run.

## 9. Reproducibility

### 9.1 Software reproduction

The client code, design note, tests and prototype data are public. The server resides in a separate repository maintained by TheSmallHanCat.

```bash
./gradlew :ltwlan:testDebugUnitTest
./gradlew :playback:runtime:testDebugUnitTest --tests "*lan*"
./gradlew :app:testDebugUnitTest --tests "*ListenTogether*"
node tools_pub/beatsync-prototype/js/ntp-trace.mjs
```

The results of section 6.3 can be recomputed directly from `websocket-loopback.json`: for every pair, take the probe with `pure` true and the smaller `rttMs`; in the order of each round, select the smallest `rttMs` within a window of length 16; and evaluate the absolute value of `offsetMs`.

### 9.2 Proposed acoustic measurement protocol

As of 2026-12-21 this protocol has not been executed; it is documented here for use by the maintainers or other researchers.

The objective is to measure the difference $\delta$ between the times at which two devices emit sound, separated into the start offset and the drift during playback, and to test the error budget of section 3.12.

Recording requires one two-channel recorder whose channels share a single sampling clock, at a sample rate of at least 48 kHz. The headphone output of device A is connected to the left channel and that of device B to the right; this set measures the electrical output. Loudspeakers are measured separately: two microphones of the same model are placed close to the loudspeakers of the two devices at equal, recorded distances, with crosstalk minimised. Bluetooth is measured in a further separate set. The three sets must not be pooled.

For calibration, the same signal is first split to both channels and recorded 30 times to obtain the channel difference of the recording chain itself, which is subtracted from all subsequent results. Part of the measurement is then repeated with the channels of A and B exchanged; if the sign of the result does not flip with the exchange, the offset originates in the recording chain.

The test signal is a lossless file beginning with a 1 s logarithmic sweep, followed by an identical sweep every 10 s, with low-level noise in between. The autocorrelation of a sweep has a narrow peak, which suits time-difference estimation, and the noise keeps the output active. No fade-in may be present at the start.

In the analysis, the segments of both channels are cross-correlated for each sweep, and the peak position is refined to sub-sample precision by parabolic interpolation. One sample at 48 kHz is 0.021 ms, far below the quantity to be measured. Segments whose main peak is close to the second-highest peak are classified as invalid; their number must be recorded, and they must not be removed silently.

The test conditions should include at least one pair of identical models and one pair of different models; an idle 5 GHz network, an idle 2.4 GHz network and a 2.4 GHz network with a sustained download; and both the host and the member in the role of A once each. Under each condition, start, resumption from pause and seek are each performed 30 times, each passing through the complete barrier. Then 10 minutes are played continuously with one data point every 10 s, and the slope is fitted by least squares; a change of 1 ms per 1000 s corresponds to a rate difference of 1 ppm.

For each condition the report should give the median, P95, maximum, number of failures and all raw values. The nearest-rank P95 of 30 runs is the 29th value in ascending order, adjacent to the maximum, so a confidence interval should be obtained by resampling (bootstrap). The offset, RTT and phase from the software log should be recorded as well, to determine whether the error originates mainly in clock estimation or in the output.

The controls should include at least two variants, one without silent preroll and one without minimum-RTT selection, with all other code unchanged; otherwise the improvement cannot be attributed to a specific step. A baseline without any synchronisation, in which both phones are started manually at the same time, should be added as well.

The acceptance criterion must be fixed before the data are examined. As of 2026-12-21, this project has not defined a target value; if a millisecond threshold is used as the criterion, its origin, whether a listening experiment or the literature, should be stated.

## 10. Timeline

Dates are in UTC+8.

| Date | Event |
|---|---|
| 2026-03-27 | TheSmallHanCat commits the first implementation of online listening together |
| 2026-04-02 | [#85](https://github.com/cwuom/NeriPlayer/pull/85) merged; first release containing it on the same day |
| 2026-08-17 | [#359](https://github.com/cwuom/NeriPlayer/pull/359): online session and playback synchronisation reworked |
| 2026-10-18 | Lollipop2233 requests LAN synchronisation in [#540](https://github.com/cwuom/NeriPlayer/issues/540) |
| 2026-11-21 | [#632](https://github.com/cwuom/NeriPlayer/pull/632) merged: first version of LAN synchronisation |
| 2026-11-22 | [#704](https://github.com/cwuom/NeriPlayer/pull/704): Kotlin clock estimator, hardware timestamps, progressive playback |
| 2026-12-01 | [#781](https://github.com/cwuom/NeriPlayer/pull/781): barrier on every output, silent preroll, protocol version 9 |

## References

1. Y. Geng, S. Liu, Z. Yin, A. Naik, B. Prabhakar, M. Rosenblum, A. Vahdat. [Exploiting a Natural Network Effect for Scalable, Fine-grained Clock Synchronization](https://www.usenix.org/conference/nsdi18/presentation/geng). NSDI 2018.
2. D. Mills, J. Martin, J. Burbank, W. Kasch. [RFC 5905: Network Time Protocol Version 4](https://www.rfc-editor.org/rfc/rfc5905). 2010.
3. F. Jiang et al. [BeatSync](https://github.com/freeman-jiang/beatsync), commit `94c38ab16ec861835ce0b4bc3a7db82dabbb9b88`, MIT licence.
4. Android Developers. [AudioTrack.getTimestamp](https://developer.android.com/reference/android/media/AudioTrack#getTimestamp(android.media.AudioTimestamp)).
5. R. Y. Litovsky, H. S. Colburn, W. A. Yost, S. J. Guzman. [The precedence effect](https://doi.org/10.1121/1.427914). Journal of the Acoustical Society of America 106(4), 1633–1654, 1999.
