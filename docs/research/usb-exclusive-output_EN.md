[English](./usb-exclusive-output_EN.md) | [中文](./usb-exclusive-output.md)

# USB Audio Class 1/2 output in Android user space

> **Summary** This document describes a USB audio output driver that runs inside an Android application process, claims the audio interfaces of a USB DAC through libusb, bypasses the system mixer, and supports UAC1/UAC2 Type I PCM output on adaptive, synchronous and explicit-feedback asynchronous endpoints. The core methods are integer-remainder scheduling of isochronous packet sizes, a Q32 fixed-point feedback estimator and clock state machine that outputs silence until the first lock, bus-speed inference from descriptor evidence on old kernels, and a bit-perfect status reported only from verifiable conditions. At master `24621b0b3`, 39 host test entries run in three checking configurations; by calculation, the Kaiser-windowed sinc resampler attenuates 44.1→48 kHz by −0.22 dB at 20 kHz, against about −5.5 dB recorded in #502 for the earlier linear interpolation. The only check with physical DACs is #1031 (one Android 17 phone, three DACs, data delivered on the native path after the fix). The main limitations are that most changes were not verified on a physical DAC, that no acoustic measurements exist, and that the feedback range of ±100,000 ppm cannot separate 44.1 kHz from 48 kHz, so an asynchronous DAC without reliable rate readback may play at the wrong speed without an error.

| Item | Detail |
|---|---|
| Document version | 1.0, 2026-12-21 |
| Code described | master `24621b0b3` (the USB code covered here is unchanged since `c20c97121`) |
| First implemented | 2026-07-10, commit [`ab469e58f`](https://github.com/cwuom/NeriPlayer/commit/ab469e58f) (UAC1); 2026-07-14, commit [`ee746bd54`](https://github.com/cwuom/NeriPlayer/commit/ee746bd54) (UAC2); 2026-07-20, commit [`30397b1f8`](https://github.com/cwuom/NeriPlayer/commit/30397b1f8) (explicit feedback runtime) |
| Public release | First release with the feature: `NeriPlayer-19954576.07130356`. `NeriPlayer-29bc2168b.12181817`, published on 2026-12-18, contains every merged PR mentioned here |
| Main code | [`modules/native/src/main/cpp/usb/`](../../modules/native/src/main/cpp/usb/), [`core/player/usb/`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/usb/), [`core/player/policy/usb/`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/policy/usb/) |
| Authors | cwuom; sample-rate label fix by jijiayi0626 ([#870](https://github.com/cwuom/NeriPlayer/pull/870)) |
| Licence | The repository is GPL-3.0. The project's own native code also has an alternative licence with an attribution condition, see the [native README](../../modules/native/src/main/cpp/README.md). libusb 1.0.30 is LGPL-2.1-or-later |

## Abstract

This document describes a USB audio output driver that runs inside an Android application process. The driver claims the audio interfaces of a USB DAC exclusively through libusb, bypasses the system mixer and sends PCM directly to an isochronous endpoint. It supports Type I PCM output for USB Audio Class (UAC) 1.0 and 2.0, on adaptive endpoints, synchronous endpoints, and asynchronous endpoints with explicit feedback. The sections that follow give the rules for parsing descriptors and the clock graph, endpoint selection, sample-rate negotiation, integer scheduling of isochronous packet sizes, conversion and estimation of feedback values, the resampling filter, bus-speed inference on old kernels, fault recovery, volume protection and device matching. Each core algorithm is accompanied by pseudocode and a worked example.

Descriptor formats, explicit feedback and isochronous transfer follow the USB specifications. The correction of feedback formats by powers of two is stated in the code comments to match Linux snd-usb-audio. The resampler is a conventional Kaiser-windowed sinc polyphase filter. The contribution of this project lies in combining these methods inside an application process: a Q32 fixed-point estimator and clock state machine, a silence gate before the first lock, bus-speed inference when the kernel does not expose the speed, bounded recovery with quarantine of handles, and a bit-perfect status that is reported only from conditions that can be verified. No systematic search of patents or commercial players was made, so no claim of novelty is made for any of these techniques.

This document contains no acoustic measurements, no bus captures and no recordings of a DAC's digital output. Most changes were tested only on a host computer and not on a physical DAC; sections 7 and 9 identify each case. Values marked "calculated" were obtained from a formula or a short script and were not measured on a device.

## 1. Problem and constraints

### 1.1 Resampling in the system mixer

Music, notification sounds, navigation prompts and game audio may sound simultaneously on one phone, while the audio hardware carries a single data stream. The Android audio service uses a mixer thread to sum the data of all applications and pass the result to the audio HAL. Summation requires all inputs at the same sample rate, so the mixer thread runs at the rate at which the output is currently opened, and data at other rates is resampled first. When a 44.1 kHz CD track plays through an output opened at 48 kHz, for example, every sample is recomputed; the mixer also applies the system volume and system effects, and writes at the bit depth with which the HAL was opened. This processing is reasonable for everyday use, but as a consequence the DAC cannot receive the same data as the file, and its sample rate cannot follow the track. [#100](https://github.com/cwuom/NeriPlayer/issues/100) requested a way to bypass this resampling stage.

Since Android 14 the system offers preferred mixer attributes for USB devices. Their `BIT_PERFECT` behaviour performs no mixing, volume or effects processing, but its availability depends on the vendor's audio HAL [1]. A driver inside the application can control sample rate and bit depth on more devices; in return, every item listed below has to be handled by the application.

### 1.2 Definition of USB exclusive mode

When a USB DAC is connected, the kernel's snd-usb-audio driver normally claims its audio interfaces and the system uses the DAC as a sound card. Exclusive mode, as used in this document, means that the application obtains the device's file descriptor from `UsbManager` after the user grants permission, lets libusb detach the kernel driver from the audio interfaces, claims those interfaces itself and submits USB transfers directly. Until the application releases the interfaces, neither the system nor any other application can output sound through this DAC. Sample rate, bit depth, channels, volume and fault recovery all become the responsibility of the application.

### 1.3 Constraints

First, the driver runs in user space. libusb submits the transfers and completion callbacks execute on an ordinary user thread, so scheduling carries no hard real-time guarantee. An event thread waking tens of milliseconds late is a common occurrence, and the driver can absorb it only with data queued in advance.

Second, the DAC may be the clock master. An asynchronous endpoint consumes data at the pace of its own crystal, and the phone's USB frame clock and the DAC's audio clock always differ by some tens of ppm (parts per million). At 50 ppm, 44.1 kHz audio gains or loses 2.205 frames per second, 7938 frames per hour, or 180 ms of audio (calculated). If the host sends only at the nominal rate, any buffer of fixed size eventually overflows or underruns, so the number of frames per packet must be adjusted from the feedback endpoint.

Third, descriptor quality varies. One audio function may provide several alternate settings and several clock sources, and may report incomplete or contradictory values; feedback values also frequently deviate from the specified format (section 4.6).

Fourth, exclusive output bypasses the system volume. A digital full-scale signal goes directly to the headphone amplifier and a volume error immediately becomes sound pressure, so a defect in the volume logic has more serious consequences than in ordinary playback.

Fifth, releasing resources after a fault is more complex. A cancelled isochronous transfer may not return for a long time, during which the kernel and libusb still hold the buffer address; releasing too early causes a use-after-free, while waiting indefinitely blocks playback.

## 2. Background and related work

### 2.1 USB Audio Class

UAC1 [2] and UAC2 [3] divide an audio function into two kinds of interface. The AudioControl interface describes the internal topology of the device: USB data enters at an Input Terminal, passes a Feature Unit (volume and mute) and leaves through an Output Terminal such as headphones or line out. The AudioStreaming interface carries the data and contains several alternate settings. Alternate setting 0 has no endpoint and occupies no bandwidth; every other alternate setting corresponds to one combination of channel count, bit depth and endpoints. Playback starts by selecting a non-zero alternate setting and stops by returning to setting 0.

The two versions differ mainly in how the sample rate is represented. A UAC1 format descriptor lists the supported sample rates, and the request that sets the rate is addressed to the endpoint. UAC2 removes the sample rate from the format description and adds three kinds of entity: Clock Source, Clock Selector and Clock Multiplier. The sample rate is a property of the clock source, so the host must follow the clock graph from the terminal to the clock source before it can send the request.

### 2.2 Isochronous transfer, frames and microframes

Isochronous transfer on USB reserves bandwidth and is never retransmitted, which suits audio. The host visits an endpoint at a fixed pace: once per 1 ms frame on a full-speed bus (12 Mbit/s) and once per 125 µs microframe on a high-speed bus (480 Mbit/s). The `bInterval` field of the endpoint descriptor can slow this pace by a power of two. In the following, the time between two consecutive visits to the endpoint is called an interval, and the number of intervals per second is denoted $N$. One packet is sent per interval; packet lengths may vary but must not exceed the maximum packet size declared by the endpoint.

One libusb isochronous transfer contains several consecutive packets and corresponds to one URB (USB Request Block) in the kernel. An application normally keeps several transfers pending, so that when one completes, the following ones are already queued in the controller. The duration of queued data is the longest scheduling delay the application can tolerate.

### 2.3 Synchronisation types and explicit feedback

The `bmAttributes` field of the endpoint descriptor defines the clock relationship between DAC and host. An adaptive endpoint makes its own clock follow the incoming data and a synchronous endpoint locks to the USB frame clock; in both cases the host only needs to send at the nominal rate. An asynchronous endpoint runs from its own crystal and reports to the host, through a feedback endpoint in the IN direction, the number of samples it consumes per interval. Section 5.12.4.2 of the USB 2.0 specification [4] defines the explicit feedback format: full-speed devices report samples per 1 ms frame as a 10.14 fixed-point number, and high-speed devices report samples per 125 µs microframe as a 16.16 fixed-point number, where "10.14" denotes 10 integer bits and 14 fractional bits. Implicit feedback, in which the device indicates its rate through the amount of data on a recording endpoint, also exists; this driver supports it for UAC2 devices that declare it in their descriptors, see section 4.7.

### 2.4 Reference implementations

Linux snd-usb-audio [5] is the public reference implementation; its file header comment likewise describes the feedback payload as Q10.14 or Q16.16 in 3 or 4 bytes. libusb [6] provides a user-space transfer interface and can wrap an Android file descriptor. This project does not copy code from snd-usb-audio. Its code comments identify two behaviours modelled on it, namely the matching of the feedback endpoint and the shift correction of the feedback format.

## 3. Overview

```mermaid
flowchart LR
    A[PCM decoded by Media3] --> B[Format choice and write planning<br/>Kotlin]
    B --> C[PCM ring buffer<br/>conversion resampling volume]
    C --> D[Isochronous packet scheduling]
    D --> E[Isochronous OUT endpoint]
    F[Feedback IN endpoint] --> G[Decoding and normalisation]
    G --> H[Estimator and clock state machine]
    H --> D
    I[Descriptors and clock graph] --> B
    I --> D
```

The Kotlin layer handles permission, device selection, format candidates, audio focus, recovery budgets and the user interface. The C++ layer handles descriptors, control transfers, isochronous transfers, feedback and PCM processing. Only an increasing handle number crosses the boundary between the layers, and the C++ side maps numbers to objects in a locked table. A call with an expired number finds no object and fails immediately, so a stale pointer is never dereferenced.

Opening a DAC follows the steps below; each step has a counterpart in [`usb_exclusive_device_session.cpp`](../../modules/native/src/main/cpp/usb/exclusive/usb_exclusive_device_session.cpp).

```text
nativeOpen(fd, rate, channels, valid_bits, subslot):
  service quarantined handles left from before, once
  if rate outside 8000..768000, channels outside 1..8, valid_bits outside 8..32,
     subslot outside 1..4 or valid_bits > subslot*8: fail
  if less than 1500 ms since interfaces were last released: wait for the rest
  reserve 1 quarantine slot (8 in total); refuse to open when none is free
  duplicate the fd -> initialise libusb (device discovery off) -> wrap the fd
  enable automatic detach of the kernel driver
  determine the bus speed                                   # Section 4.9
  select alternate setting and endpoints                    # Sections 4.1, 4.2
  claim the AudioControl and AudioStreaming interfaces
  store the feature units' original values, unmute, set 0 dB
  UAC1: select the alternate setting -> set the rate
  UAC2: set the rate -> select the alternate setting
  compute the transfer window                               # Section 4.5
  go back to alternate setting 0 and wait for playback
  register the handle number and return it
  any step fails: release what was acquired, in reverse order
```

UAC1 and UAC2 activate in opposite orders for protocol reasons. UAC1 addresses the rate request to the isochronous endpoint, which exists only after its alternate setting is active. UAC2 addresses it to a clock entity, and fixing the clock before opening the data stream prevents the DAC from locking to the old rate first. The 1500 ms wait allows the device state to settle after the interfaces were last released.

The threads involved at run time are listed below.

| Thread | Responsibility | Priority |
|---|---|---|
| Playback thread (ExoPlayer) | Format conversion, resampling, writing the PCM ring buffer | `THREAD_PRIORITY_URGENT_AUDIO` |
| USB event thread | Handles libusb events; in completion callbacks fetches data, sets packet lengths and resubmits; feedback callbacks also run here | Requests −19; a failure is only logged |
| `NeriUsbVolume` | Monitors the system volume and sends DAC volume control requests | Default |
| Quarantine pump thread | Waits for cancelled transfers that did not return in time, then releases the handle | Default |
| Single-lane IO coroutine | Reconfigures buffers when the application moves between foreground and background | Default |

The last row originates from [#949](https://github.com/cwuom/NeriPlayer/pull/949). Native pause and flush hold the handle lock, for several seconds on a slow DAC, and buffer reconfiguration requires the same lock. It previously ran on the main thread and could freeze the user interface as well.

## 4. Method

### 4.1 Descriptors and endpoint selection

#### Parsed fields

Descriptors are records laid end to end, each beginning with a length byte and a type byte. The parser advances record by record and stops with a truncation error at a record shorter than 2 bytes or one that extends past the end of the buffer. UAC1 is parsed in [`usb_uac1_format.cpp`](../../modules/native/src/main/cpp/usb/uac1/usb_uac1_format.cpp) and UAC2 in [`usb_uac2_format.cpp`](../../modules/native/src/main/cpp/usb/uac2/usb_uac2_format.cpp). All offsets in the table below count from the first byte of the respective descriptor.

| Descriptor (type/subtype) | Fields used and offsets | Accepted when |
|---|---|---|
| UAC1 AS_GENERAL (0x24/0x01, at least 7 bytes) | `wFormatTag` 5–6 | Equals 0x0001 (PCM) |
| UAC1 FORMAT_TYPE (0x24/0x02, at least 8 bytes) | Format type 3, channels 4, subslot bytes 5, valid bits 6, number of rates 7, rate table from 8 with 3 bytes each | Type I; valid bits not above subslot×8; with a count of 0, bytes 8–10 and 11–13 are the lower and upper end of a continuous range |
| UAC1 endpoint general (0x25/0x01, at least 7 bytes) | Bit 0 of attributes 3 | 1 means the rate can be set |
| UAC2 AS_GENERAL (0x24/0x01, at least 16 bytes) | Terminal ID 3, format type 5, format bitmap 6–9, channels 10 | Type I, bitmap bit 0 (PCM) set |
| UAC2 FORMAT_TYPE (0x24/0x02, at least 6 bytes) | Format type 3, subslot bytes 4, valid bits 5 | As above |
| UAC2 input terminal (0x24/0x02, at least 17 bytes) | ID 3, clock 7 | Matches the terminal ID in AS_GENERAL |
| UAC2 output terminal (0x24/0x03, at least 12 bytes) | ID 3, clock 8 | As above |
| UAC2 clock source (0x24/0x0A, at least 8 bytes) | ID 3, attributes 4, control bitmap 5 | Low 2 bits 01 mean read-only, 11 read/write, any other value no control |
| UAC2 clock selector (0x24/0x0B) | ID 3, pin count 4, pin sources from 5 | Pin count above 0 and length sufficient |
| UAC2 clock multiplier (0x24/0x0C) | ID 3, source 4 | Source above 0 |
| Standard endpoint (0x05) | Address 2, attributes 3, maximum packet size 4–5, `bInterval` 6, and for UAC1 `bSynchAddress` 8 | See below |

The input terminal and the UAC2 FORMAT_TYPE descriptor share subtype 0x02. The former occurs only in an AudioControl interface and the latter only in an AudioStreaming interface, so the parser distinguishes them by the enclosing interface.

The attribute byte of a standard endpoint has three fields: bits 0–1 give the transfer type (1 is isochronous), bits 2–3 the synchronisation type (0x04 asynchronous, 0x08 adaptive, 0x0C synchronous), and bits 4–5 the usage (0x00 data, 0x10 explicit feedback, 0x20 implicit feedback).

#### Worked example: byte-level parsing of a UAC1 descriptor

The descriptor below was constructed for illustration and is not taken from any real device. It describes a stereo, 24-bit adaptive endpoint supporting 44.1 kHz and 48 kHz, in 46 bytes.

```text
Offset  Bytes                                      Meaning
  0   09 04 01 01 01 01 02 00 00                   interface 1, alternate 1, 1 endpoint, audio/streaming/UAC1
  9   07 24 01 01 01 01 00                         AS_GENERAL: terminal 1, wFormatTag = 0x0001
 16   0E 24 02 01 02 03 18 02 44 AC 00 80 BB 00    FORMAT_TYPE: Type I, 2 channels, 3-byte subslot,
                                                   24 bits, 2 rates: 0x00AC44, 0x00BB80
 30   09 05 01 09 26 01 01 00 00                   endpoint 0x01 (OUT), attributes 0x09, max packet 0x0126
 39   07 25 01 01 00 00 00                         endpoint general: the rate can be set
```

`44 AC 00` is little-endian 0x00AC44, i.e. 44100; `80 BB 00` is 48000. Attributes 0x09 decompose into isochronous (1), adaptive (0x08) and data usage. `26 01` is 0x0126 = 294 bytes; at 2 × 3 = 6 bytes per frame this holds 49 frames, while 48 kHz at full speed requires exactly 48 frames per packet, leaving a margin of 1 frame. The candidate scores 10000 + 300 (discrete rates) + 100 (rate can be set) + 40 (adaptive) = 10440.

#### Worked example: byte-level parsing of a UAC2 descriptor

This example is also constructed. It describes a stereo asynchronous endpoint with 24 valid bits in a 4-byte subslot, whose clock passes through a selector. The clock-related descriptors of the AudioControl interface are as follows.

```text
11 24 02 02 01 01 00 28 02 03 00 00 00 00 00 00 00   input terminal 2, type 0x0101 (USB streaming), clock 0x28
08 24 0A 29 03 07 00 00                              clock source 0x29, internal programmable, controls 0x07 -> read/write
08 24 0A 2A 00 05 00 00                              clock source 0x2A, external, controls 0x05 -> read-only
08 24 0B 28 02 29 2A 00                              clock selector 0x28, 2 pins: 0x29, 0x2A
```

Alternate setting 1 of the AudioStreaming interface occupies 53 bytes.

```text
Offset  Bytes                                            Meaning
  0   09 04 01 01 02 01 02 20 00                         interface 1, alternate 1, 2 endpoints, protocol 0x20 (UAC2)
  9   10 24 01 02 00 01 01 00 00 00 02 03 00 00 00 00    AS_GENERAL: terminal 2, Type I, PCM, 2 channels
 25   06 24 02 01 04 18                                  FORMAT_TYPE: 4-byte subslot, 24 bits
 31   07 05 01 05 C8 00 01                               endpoint 0x01 (OUT), attributes 0x05, 200 bytes, bInterval 1
 38   08 25 01 00 00 00 00 00                            class-specific endpoint descriptor
 46   07 05 81 11 04 00 04                               endpoint 0x81 (IN), attributes 0x11, 4 bytes, bInterval 4
```

Attributes 0x05 denote isochronous and asynchronous; 0x11 denotes isochronous with feedback usage. The format descriptor contains no sample rate, so the host must go from terminal 2 to clock 0x28 and through the selector to 0x29 or 0x2A before it can query the rate. The data endpoint sends one packet per microframe; 200 bytes ÷ 8 bytes per frame = 25 frames, while 192 kHz requires 24 frames per microframe, so the capacity suffices. `bInterval = 4` on the feedback endpoint means one report every $2^{3}$ microframes, i.e. every 1 ms. With the selector set to 0x29, the score is 11000 + 300 (read/write clock) + 20 (asynchronous with feedback) = 11320.

#### Candidate checks and scoring

The driver first requires an exact match of channel count, valid bits, subslot bytes and sample rate. The C++ layer never substitutes a format implicitly; a change of format is requested explicitly by the upper layer in the order given in section 4.4. A candidate that passes the format check is then subjected to the following three endpoint checks.

1. An isochronous OUT endpoint with data usage exists.
2. The endpoint capacity suffices, i.e. $\lceil f_s / N \rceil \cdot b \le P_{max}$, where $f_s$ is the sample rate, $b$ the number of bytes per frame (channels × subslot bytes), and $P_{max}$ the endpoint's maximum packet size rounded down to whole frames.
3. The synchronisation type is supported. Adaptive and synchronous endpoints are accepted directly; an asynchronous endpoint requires either a valid explicit feedback profile or a matching recording endpoint for implicit feedback (UAC2 only), and is sent at the nominal rate when it has no feedback endpoint at all (see below); an endpoint that declares implicit feedback without a usable recording endpoint is always rejected.

The interval count follows from the bus speed and `bInterval`, which is first clamped to the range 1 to 16:

$$N = \frac{N_0}{2^{bInterval-1}},\qquad N_0 = \begin{cases}8000 & \text{high speed and above}\cr 1000 & \text{full speed, low speed or unknown}\end{cases}$$

A feedback endpoint must satisfy three conditions together: IN direction, isochronous transfer and feedback usage. Older UAC1 descriptors leave the usage field empty and give the feedback endpoint address only in `bSynchAddress` of the data endpoint; this form is accepted as well. Exactly one endpoint must match; zero or several matches lead to rejection, since the wrong feedback endpoint would yield a meaningless rate. A feedback profile additionally requires a definite full or high speed; at unknown speed or SuperSpeed, asynchronous endpoints are rejected for the reason given in section 4.9.

Some DACs mark the data endpoint as asynchronous but leave `bSynchAddress` empty and have no isochronous IN endpoint in the same alternate setting, so the host cannot learn their actual rate. Linux snd-usb-audio sets up no sync endpoint for such devices and sends at the nominal rate; this driver does the same and uses the scheduling without feedback of section 4.5 ([#1391](https://github.com/cwuom/NeriPlayer/issues/1391)). If the device really runs from its own crystal, the deviation cannot be corrected and long playback may show an occasional gap, as it would with system output. If the alternate setting contains an isochronous IN endpoint of unclear usage, that endpoint may be an unlabelled feedback endpoint and the candidate is still rejected. For UAC2 devices the driver first looks for implicit feedback by the rules below and does the same when none is found.

The recording endpoint used for implicit feedback belongs to another audio streaming interface. A candidate must meet all of these conditions: IN direction, isochronous transfer, usage field marked as implicit feedback (0x20) and not adaptive; Type I PCM format; enough capacity for the current sample rate; and, when traced through the clock graph, a rate that is certain to equal that of the playback endpoint: both belong to the same audio control interface, their routes meet at some entity, and neither route has a clock multiplier or a selector with an unreadable pin before that point. The playback interval must not exceed 8 bus units (1 ms at high speed). When the clocks differ, the number of recorded frames is no usable feedback. Among several candidates the one with the smallest maximum packet size is chosen, because the driver only counts frames and need not occupy more bus bandwidth. A recording endpoint without the usage mark is not used even if it shares the clock, which is also the default of snd-usb-audio. UAC1 has no clock graph to prove that both directions run at the same rate, so implicit feedback is still rejected there. The rules are implemented in [`usb_implicit_feedback_source.cpp`](../../modules/native/src/main/cpp/usb/exclusive/usb_implicit_feedback_source.cpp).

The selection procedure is given in the following pseudocode.

```text
select_alternate(configuration descriptor, target format):
  for protocol in {UAC1, UAC2}:
    best = none
    for each alternate setting of each AudioStreaming interface (descriptor order):
      wrong protocol, unparsable format or format != target -> note the reason, skip
      UAC2: follow the clock graph to the source                     # Section 4.2
            without rate control, GET_CUR must equal the target
      no valid OUT endpoint, too small or unsupported sync type -> note the reason, skip
      s = score()
      if best exists and s <= best.score: skip        # on a tie the first one stays
      best = this candidate
  both found: take UAC2 when its score >= the UAC1 score
  none found: fail, listing why each alternate setting was rejected
```

The score is an integer sum with the terms listed below.

| Condition | UAC1 | UAC2 |
|---|---:|---:|
| Base | 10000 | 11000 |
| Rate fixed / discrete / continuous | +400 / +300 / +200 | n/a |
| Rate can be set | +100 | +300 |
| Rate read-only | n/a | +100 |
| Adaptive / synchronous / asynchronous with feedback | +40 / +30 / +20 | +40 / +30 / +20 |

UAC1 reaches at most 10540 and UAC2 at least 11000. Any usable UAC2 candidate therefore outscores every UAC1 candidate, and the rule that selects UAC2 on a tie never takes effect with the present values. The higher score of adaptive over asynchronous endpoints biases the selection towards the path that does not depend on the feedback runtime. Asynchronous endpoints with feedback are often regarded as superior in discussions of sound quality; the score does not use that as a criterion.

The implementation is in [`usb_exclusive_device_selection.cpp`](../../modules/native/src/main/cpp/usb/exclusive/usb_exclusive_device_selection.cpp). The repository also contains [`usb_uac2_candidate_model.cpp`](../../modules/native/src/main/cpp/usb/uac2/usb_uac2_candidate_model.cpp) with different scores; it is compiled only into host tests and does not represent the behaviour of the application. Host tests cover descriptor parsing, feedback endpoint matching and the synchronisation policy. The production selection function depends on libusb device objects and is not compiled into the host tests, so the scoring has no direct test.

### 4.2 UAC2 clock graph

This step determines the entity that receives the sample-rate request. An early implementation assumed that the terminal connects directly to a clock source. In the XMOS reference firmware the terminal connects to a clock selector first, which produced the error `uac2_terminal_link_not_found`, so desktop DACs of this kind could not enter exclusive mode ([#502](https://github.com/cwuom/NeriPlayer/pull/502)).

```text
find_clock_source(terminal ID):
  entry = clock ID in the terminal descriptor
  if entry is itself a clock source, or there are no selectors or multipliers: return entry
  walk along source IDs from the terminal, remembering the entities visited:
    16 entities already visited  -> fail DepthExceeded
    ID does not exist            -> fail MissingEntity
    ID already visited           -> fail Cycle
    clock source                 -> success, return its ID
    clock selector: read the current pin with GET_CUR; use pin 1 if unreadable or out of range
    clock multiplier: go to its only source
  the same ID occurs twice       -> fail DuplicateEntity
```

With the example of section 4.1, terminal 2 names clock 0x28, which is a selector. If GET_CUR returns 1, the walk reaches 0x29, a read/write clock source, and the function returns 0x29. If GET_CUR returns 2, the walk reaches the external clock 0x2A, which is read-only and usable only if its current frequency happens to equal the target. [`usb_uac2_clock_graph_test.cpp`](../../modules/native/src/main/cpp/tests/usb/uac2/usb_uac2_clock_graph_test.cpp) asserts both walks on a similar topology (selector 40, internal clock 41, external clock 42), as well as the walk to the internal clock when the pin cannot be read.

Clock multipliers are handled with a simplification. The graph code can reduce multiplier ratios by their greatest common divisor and check for overflow, and tests cover this code, but the production path never reads a multiplier's numerator and denominator, which keep their default of 1/1. For a device with a multiplier, the target rate is therefore sent unchanged to the source clock; if the ratio differs from 1, the readback after setting detects the mismatch and the format is rejected. As of 2026-12-21 the project has received no report of such a device.

#### External clock without a signal

The selector may rest on an external input such as optical or coaxial while that input carries no signal; the DAC then has no usable clock. [#502](https://github.com/cwuom/NeriPlayer/pull/502) recorded this as a known limitation. [`usb_uac2_clock_fallback.cpp`](../../modules/native/src/main/cpp/usb/uac2/usb_uac2_clock_fallback.cpp) now moves the selector to an internal clock by the following rules:

```text
settle_clock(terminal):                      # once after the claim, and before each reconfiguration
  a pin on the route is unreadable           -> keep everything as it is
  current source is internal                 -> keep   # some internal clocks always report "invalid"
  validity of the external source:
    no validity control, or read fails       -> keep
    valid now, or valid 50 ms later          -> keep
  for each writable selector on the route, for each of its pins:
    the pin leads to an internal source that does not report "invalid"
                                             -> SET_CUR the pin, read it back, done
       pin unreadable after the write        -> give up, the DAC may use either clock
                                                this holds for the whole session until the pin is read again
  none found                                 -> keep, log a warning
```

This step has to run after the audio control interface is claimed. Before that, the kernel driver may still hold the interface, control requests fail, and the selection stage can only assume pin 1 (inferred from the interface check in the kernel's usbfs, not verified with a physical device). If every pin on the playback route can be read after the claim, the output format is therefore selected once more along the real clock route. Only selectors on the playback route count; a failed read of another selector in the same interface does not prevent the switch.

The second selection follows three rules:

- It stays within the claimed playback interface. Once the pins are known, another interface may score higher, but the claimed one still works, so this is no reason to abandon opening. If the recording interface for implicit feedback is recognised only now, it is claimed in addition.
- It uses the pins confirmed during the switch and does not read them again. An occasional failure of a second read would fall back to pin 1 and send the sample-rate request to the external clock without a signal. During a reconfiguration, a failed read likewise falls back to the pin the device last reported.
- When the external clock has no sample-rate control, only its current frequency can be read before the claim, and without a signal that value is meaningless. If a switch to an internal clock is still possible, the format is kept, ranked below all verified formats, and checked after the claim.

The selector moves only when the device explicitly reports an invalid clock, and only to an internal clock: moving to another external input would mean guessing the user's signal source. The previous pin is not restored on close, as in Linux `snd-usb-audio`. The result is added to `formatSelection` in the runtime report, for example `clockFallback=42->41`. [`usb_uac2_clock_fallback_test.cpp`](../../modules/native/src/main/cpp/tests/usb/uac2/usb_uac2_clock_fallback_test.cpp) asserts switching, keeping and failed writes with a simulated DAC, and [`usb_exclusive_device_selection_test.cpp`](../../modules/native/src/main/cpp/tests/usb/exclusive/usb_exclusive_device_selection_test.cpp) asserts the three rules of the second selection.

### 4.3 Setting and reading back the sample rate

Sending a set request does not guarantee that the DAC has changed its clock. Before [#988](https://github.com/cwuom/NeriPlayer/pull/988), some DACs kept reporting the old clock while the player packetised at the requested rate. If the DAC remains at 48 kHz while the player assumes 44.1 kHz, playback runs 8.8% fast and about 1.47 semitones high (calculated). Since #988, a format is rejected when the readback definitely differs from the requested value.

For UAC1 the request is SET_CUR (0x01) with value field 0x0100, addressed to the endpoint, with the frequency in 3 little-endian bytes; the readback uses GET_CUR (0x81). For UAC2 the request is addressed to the clock entity with the frequency in 4 little-endian bytes. Control transfers time out after 1000 ms. When a UAC2 clock is read/write, the driver first obtains the supported range with a RANGE request (0x02, 512-byte buffer). A RANGE reply consists of a 2-byte count followed by 12 bytes per range, holding minimum, maximum and step in that order; a step of 0 is valid only when the minimum equals the maximum.

```text
negotiate_rate(target f):
  UAC2 read/write clock:
    read RANGE; success and f in no range -> fail unsupported_by_range
    RANGE fails (other than device gone)  -> ignore, still try SET_CUR
  no rate control:
    UAC1 descriptor lists only f          -> accept, mark fixed_descriptor_no_control
    other UAC1 cases                      -> fail
    UAC2 read-only or no control          -> GET_CUR must equal f, otherwise fail
  send SET_CUR(f)
    UAC1 descriptor lists only f and the device does not support the request
                                          -> accept, mark fixed_descriptor_set_cur_unsupported
  for attempt = 0, 1, 2, 3:
    r = GET_CUR
    r <= 0 or the read fails -> accept, record the real rate as 0 (unknown)
    r = f                    -> accept, mark set_cur_verified or set_cur_verified_after_settle
    attempt < 3              -> wait 5, 10, 20 ms and read again
  still different -> fail; the error names the requested and the actual value
```

The worst case adds 35 ms; a code comment states that these waits allow the clock to lock. Playback continues when no readback is available, for the reason given in #988: some devices have no reliable readback, and rejecting them would deprive DACs that otherwise work of exclusive mode. The user interface can then only report "unverified".

After a rejection, [`UsbActivationClockRetry.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/usb/session/UsbActivationClockRetry.kt) in the Kotlin layer may retry with another rate: it removes the rejected rate from the candidates and moves the rate reported by the DAC to the front. A retry is allowed once per device within 30 s, which prevents oscillation between two rates that both fail to lock. A rate-family mismatch measured from the feedback after the start (section 4.7) uses the same mechanism.

When the track changes during playback, the open device is reused where possible: leftover transfers are drained, the interface returns to alternate setting 0, the rate is negotiated again and a new stream starts. The device is closed and reopened only when the new format requires a different interface. Reactivation discards the previous negotiation result, because switching alternate settings may cause the DAC to change its clock.

[`usb_uac2_format_test.cpp`](../../modules/native/src/main/cpp/tests/usb/uac2/usb_uac2_format_test.cpp) asserts the classification of readback results, the table of waits and RANGE parsing, and [`usb_streaming_interface_lifecycle_test.cpp`](../../modules/native/src/main/cpp/tests/usb/exclusive/usb_streaming_interface_lifecycle_test.cpp) asserts the activation order. The control transfers themselves require a real device and are not tested.

### 4.4 Candidate formats and bit-perfect mode

[`UsbExclusiveOutputFormatResolver.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/usb/sink/UsbExclusiveOutputFormatResolver.kt) produces an ordered list of candidates. When the native layer opens the device it starts with the first candidate and moves to the next one when it reports that no format matches.

Rates are ordered by the following rules. The source rate, or the rate fixed by the user, comes first. If the user allows compatibility fallback, rates of the same 44.1 kHz or 48 kHz family as the source follow, and the remaining rates are ordered by their distance from the source rate, with the higher rate first on equal distance; the list holds at most 12 rates. Rates of the same family come first because their conversion ratios are simple, for example exactly 2:1 for 88.2→44.1 kHz. Bit depth and container are tried in the order shown below.

| Source valid bits | Candidates (valid bits/subslot bytes) |
|---:|---|
| 16 | 16/2, 24/3, 24/4, 32/4 |
| 24 | 24/3, 24/4, 32/4, 16/2 |
| 32 | 32/4, 24/3, 24/4, 16/2 |

Float PCM is requested as 32-bit. Each rate tries every depth layout, and each layout tries the channel counts in turn, so the channel count changes before the sample rate is lowered; a code comment documents this trade-off. Consider 16-bit 44.1 kHz stereo on a small USB dongle that supports only 48 kHz/16-bit: all four layouts fail at 44.1 kHz, 88.2 kHz and the other rates of the same family fail as well, and the search settles on 48 kHz/16/2. When the system reports no channel capability, for example because the developer option "Disable USB audio routing" is enabled, channel counts are read from the descriptors instead (section 4.14).

Bit-perfect mode always follows the sample rate and bit depth of the source, ignores a rate or depth fixed by the user, and disables software volume, fades and channel balance. The conversion path depends on the relation between input and output (implementation in [`usb_pcm_pipeline.cpp`](../../modules/native/src/main/cpp/usb/pcm/usb_pcm_pipeline.cpp)), as shown below.

| Condition (same rate and channel count) | Path | Sample value |
|---|---|---|
| Little-endian integer, same valid bits and subslot | `memcpy` | Unchanged byte for byte |
| Little-endian integer 16→24, 16→32, 24→32, or 24-bit moving from a 3-byte to a 4-byte subslot | Through float32 | Original value times $2^{k}$, low bits zero |
| Big-endian integer, output not narrower than input | Integer shift | Original value times $2^{k}$, low bits zero |
| float32 input | Multiply by $2^{n-1}$, round, clip | Floats decoded from integers of up to 24 bits are restored |
| Output narrower than input | Rounding | Lossy |

The second row is exact because float32 has a 24-bit significand: 16-bit and 24-bit integers are represented without error, and multiplication by a power of two introduces none. 32-bit integers behave differently; 0x12345679 becomes 0x12345680 after a float32 round trip (calculated, consistent with the example in the code comment). In bit-perfect mode, 32-bit little-endian input to 32-bit output takes the first row and is unaffected; a 32-bit sample passes through floating point only in normal mode with the volume reduced.

Compatibility fallback can still occur in bit-perfect mode, because the code gives priority to producing sound. An enabled switch is therefore not equivalent to a bit-exact path, and the user interface reports the actual state according to the conditions in section 4.10.

### 4.5 Packet scheduling without feedback

#### Frames per packet

At 44.1 kHz on a full-speed bus, 44.1 frames are due every millisecond, while a packet can hold only whole frames. Sending 44 frames in every packet loses 100 frames per second; accumulating 44.1 in floating point accumulates rounding error over long playback. This implementation carries the remainder into the next interval and uses integer arithmetic throughout:

$$r_k = r_{k-1} + f_s,\quad n_k = \lfloor r_k/N \rfloor,\quad r_k \leftarrow r_k \bmod N$$

Here $n_k$ is the number of frames sent in interval $k$, and $r$ is the remainder in units of $1/N$ frame, always satisfying $0 \le r < N$. Summing over the first $K$ intervals, the remainder terms telescope:

$$\sum_{k=1}^{K} n_k = \frac{K f_s + r_0 - r_K}{N}$$

The number of frames sent therefore differs from the ideal $K f_s/N$ by less than 1 frame at any time, and the error does not grow. At $K = N$ the remainder returns to its initial value, so exactly $f_s$ frames are sent in any one second. The implementation consists of 8 lines in [`usb_iso_packet_scheduler.h`](../../modules/native/src/main/cpp/usb/iso/usb_iso_packet_scheduler.h); the remainder is cleared whenever a stream starts.

The sequence at 44.1 kHz on a full-speed bus, starting from $r = 0$, is shown below (calculated).

| Interval | 1 | 2 | 3 | … | 9 | 10 | 11 |
|---|---:|---:|---:|---|---:|---:|---:|
| Frames | 44 | 44 | 44 | … | 44 | 45 | 44 |
| Remainder | 100 | 200 | 300 | … | 900 | 0 | 100 |

A 45-frame packet thus occurs once every 10 ms. At high speed, $44100/8000 = 5.5125$, and the sequence is 5, 6, 5, 6…, with remainders 4100, 200, 4300, 400, 4500, 600. Because 0.5125 slightly exceeds 0.5, two consecutive 6-frame packets occur about once every 40 microframes. One second contains 4100 packets of 6 frames and 3900 packets of 5 frames, 44100 frames in total.

The required endpoint capacity follows directly, as shown below.

| Rate | Bus | Max frames per packet | 16-bit stereo (4 bytes/frame) | 24-bit stereo (6 bytes/frame) | 24/4 or 32-bit stereo (8 bytes/frame) |
|---:|---|---:|---:|---:|---:|
| 44.1 kHz | Full | 45 | 180 | 270 | 360 |
| 44.1 kHz | High | 6 | 24 | 36 | 48 |
| 192 kHz | Full | 192 | 768 | 1152 (above 1023, does not fit) | 1536 (does not fit) |
| 192 kHz | High | 24 | 96 | 144 | 192 |

A full-speed isochronous packet is limited to 1023 bytes and a single high-speed transaction to 1024 bytes. A full-speed DAC can therefore carry 16-bit stereo at 192 kHz but not 24-bit stereo; this limit is imposed by the bus and is independent of the capabilities of the DAC chip.

[`usb_iso_packet_scheduler_test.cpp`](../../modules/native/src/main/cpp/tests/usb/iso/usb_iso_packet_scheduler_test.cpp) asserts that 1000 intervals at 44.1 kHz contain only 44 and 45 and sum to exactly 44100, that a reset restarts the sequence, and that 48 kHz at high speed always yields 6 frames. The test does not verify that libusb or the controller transmits packets of these lengths.

#### Transfer window and latency

The number of packets per transfer and the number of transfers pending together determine the scheduling delay the application can tolerate, and also the time a volume change takes to become effective.

```text
plan_window(N, feedback or not):
  explicit feedback:
    packets per transfer p = clamp(N*8/1000, 8, 128)
    transfers c = 16
  no feedback:
    p = clamp(32*(N/1000 rounded down, at least 1), 32, 128)
    if N > 1000: p = min(p, clamp(N*8/1000, 32, 128))       # at most 8 ms per transfer, at least 32 packets
    target in flight = 160 ms (N > 1000) or 320 ms
    c = clamp(ceil(target packets / p), 8, 16)
  buffer per transfer = p * max bytes per packet             # endpoint limit with feedback, ceil(fs/N) frames without
```

| Case | Per transfer | Transfers | Effective in flight | Completion callbacks |
|---|---|---:|---:|---:|
| High speed, no feedback, $N$ = 8000 | 64 packets, 8 ms | 16 | 128 ms | 125 per second |
| High speed, explicit feedback, $N$ = 8000 | 64 packets, 8 ms | 16 | 128 ms | 125 per second |
| Full speed, no feedback, $N$ = 1000 | 32 packets, 32 ms | 10 | 320 ms | 31.25 per second |
| Full speed, explicit feedback, $N$ = 1000 | 8 packets, 8 ms | 16 | 128 ms | 125 per second |

Two entries in this table are easily misread. First, at high speed the 160 ms target requires 20 transfers, which the limit of 16 truncates to 128 ms in flight. Second, at full speed without feedback, 16 transfers are allocated for a reserve of 3000 ms, but only 10 are submitted and the remaining 6 stay idle. The idle transfers are a remnant of a failed approach: an early implementation submitted additional transfers after warm-up, and a code comment records that some UAC1/UAC2 endpoints without feedback then stopped completing requests altogether. The window has since been fixed for the lifetime of the stream, and the slack is held in the PCM ring buffer. [`usb_iso_transfer_window_test.cpp`](../../modules/native/src/main/cpp/tests/usb/iso/usb_iso_transfer_window_test.cpp) pins the values in the table with a regression case attributed to a stall on a KM-HIFI device.

The time from writing PCM to sound leaving the phone equals the fill level of the ring buffer plus the duration in flight. The default buffer is 250 ms in the foreground, with a running level of half that, 125 ms; in the background the default is 1500 ms and the level 750 ms. For a high-speed DAC the buffering delay is thus about 253 ms in the foreground and about 878 ms in the background (calculated, excluding decoder and DAC-internal delays, not measured). Effects such as the equaliser are applied before data enters the ring buffer, so an adjustment takes approximately this long to become audible. Volume is applied when data leaves the ring buffer and takes effect after the 128 ms in flight plus the 80 ms ramp.

#### Completion callback

For every completed transfer, libusb invokes the completion callback once on the event thread; the callback settles accounts, fetches data and resubmits.

```text
on_complete(transfer):
  record the status
  count completed packets and bytes; also count packets completed without a gap from the start
  if the transfer was cancelled during a pause: put the unplayed frames in the replay buffer
  otherwise: settle the number of frames played
  if the stream generation is stale: return
  all packets succeeded -> error score minus 1 (not below 0), update the last completion time
  some packets failed   -> error score += failed packets + 1, capped at 8; at 8 report a transport failure and return
  the transfer failed   -> report a transport failure; mark a detached device separately; return
  if a stop was requested: return
  take the refill lock:
    ask the scheduler for the frame count of each packet, write the packet lengths
    fetch data: forced silence -> replay buffer -> PCM ring -> start ramp -> zero if hardware volume failed
    take the submit lock: check the stop flag again, resubmit
  submission failed -> transport failure
  exceptions are all caught inside the function
```

The two locks are separate so that the stop path needs only the submit lock to guarantee that no further submission occurs, without waiting for a refill to finish. The error score tolerates sporadic errors: an occasional bad packet is offset by the next few successful transfers, and only consecutive bad packets trigger a rebuild of the stream.

The event thread normally waits for at most 100 ms. With explicit feedback the wait is reduced to one feedback period, bounded to 1 to 10 ms, so that the timing of feedback loss is not delayed by the wait. When libusb returns an error, the thread backs off starting at 4 ms and doubling up to 200 ms; 64 consecutive errors are treated as fatal.

### 4.6 Conversion of feedback values

#### Conversion formula

An asynchronous DAC periodically reports the number of frames it consumes per interval. At full speed the raw value counts frames per millisecond with 14 fractional bits and has a standard length of 3 bytes. At high speed it counts frames per microframe with 16 fractional bits in 4 bytes, and the top 4 bits must be zero. The scheduler requires frames per audio interval, and the two paces also differ when the audio endpoint's `bInterval` is not 1. Let $v$ be the raw integer, $q$ its number of fractional bits, $N_{src}$ the intervals per second of the feedback unit, $N$ the intervals per second of the audio endpoint, and $num/den$ the correction ratio given by the feedback profile. The result $R$ is a fixed-point number with 32 fractional bits, referred to as Q32 below:

$$R = \mathrm{round}\left(\frac{v \cdot N_{src} \cdot num \cdot 2^{32}}{2^{q} \cdot N \cdot den}\right)$$

The expression follows step by step. $v/2^q$ is the number of frames per feedback unit; multiplying by $N_{src}$ gives frames per second; dividing by $N$ gives frames per audio interval; multiplying by $2^{32}$ converts the result to fixed point. Common factors of numerator and denominator are cancelled first and the remainder is multiplied in 64-bit integers. If this still overflows, a 128-bit long division over four 32-bit words is used, with rounding to nearest. A result of 0, or one above the limit corresponding to 768 kHz, is rejected.

As a worked example, let the DAC crystal run 50 ppm fast, at 44102.205 Hz. The conversion results are shown below.

| | Full speed, 10.14 | High speed, 16.16 |
|---|---:|---:|
| Frames per unit | 44.102205 | 5.512775625 |
| $v$ after multiplying by $2^q$ and rounding | 722571 = 0x0B068B | 361285 = 0x00058345 |
| Bytes on the bus (little-endian) | `8B 06 0B` | `45 83 05 00` |
| Recovered rate | 44102.2339 Hz | 44102.1729 Hz |
| Deviation from nominal | +50.66 ppm | +49.27 ppm |
| Step of the lowest bit | 1.38 ppm | 2.77 ppm |
| $R$ (per feedback unit, Q32) | 189417652224 | 23677173760 |

The step of the lowest bit is $N_{src}/(2^q f_s)$, and the rounding error is half of that step. At 44.1 kHz the high-speed format has the lower resolution, because a microframe holds fewer frames and the integer part is smaller. Even so, an error of 1.4 ppm corresponds to only 0.06 frames per second, and the DAC corrects it in subsequent reports.

#### Accepted payloads and format correction

Payloads of 3 and 4 bytes are both accepted, with the number of fractional bits still determined by the bus speed. Any other length, all zeros, all ones, and a 4-byte high-speed payload whose top 4 bits are non-zero are treated as invalid. A zero-length packet indicates that the DAC has no new value; it only advances the timeout clock and is not counted as an error.

Many DACs do not report according to the specification; high-speed devices keep the 10.14 format, for example, or count per 1 ms frame. Before [#502](https://github.com/cwuom/NeriPlayer/pull/502), a payload of unexpected length was rejected, the clock never locked and playback fell back to system output. All of these deviations multiply the true value by some power of 2 and can therefore be identified from the order of magnitude.

```text
correct(R, nominal R0):
  if the shift s is unknown:
    s = 0
    while R < 0.75*R0 and s < 8:  R *= 2, s += 1
    while R > 1.5*R0 and s > -8:  R /= 2, s -= 1
  R' = R * 2^s
  if R' is outside [0.75*R0, 1.5*R0]: set s to unknown, reject this sample
  return R'; later samples reuse s
```

The upper bound of the band is exactly twice the lower bound, so for every value that is off by a power of two there exists an $s$ that brings it into the band. The two following examples assume 44.1 kHz plus 50 ppm, with $R_0$ corresponding to 5.5125 frames (calculated). A high-speed device that reports frames per microframe in 3-byte 10.14 format sends the raw value 90321, which read with 16 fractional bits gives 1.3782, a quarter of nominal; hence $s = 2$ and the corrected value is 5.512756. A high-speed device that reports frames per millisecond in 16.16 format sends 2890282, which reads as 44.1022, 8 times nominal; hence $s = -3$ and the corrected value is 5.512775. The code comment states that this handling matches snd-usb-audio.

[`usb_feedback_decoder_test.cpp`](../../modules/native/src/main/cpp/tests/usb/feedback/usb_feedback_decoder_test.cpp) asserts the interchangeability of 3-byte and 4-byte payloads, the overflow path, detection of $s$ = +2, −3 and +1, and renewed detection after a value leaves the band. The test inputs are constructed; the project has not recorded feedback from a real DAC.

### 4.7 Rate estimation and clock state machine

A single converted sample cannot yet determine the packet size. Samples carry quantisation jitter, and occasionally a value is wrong; treating a value 5% too high as true would send 2.2 additional frames every millisecond and quickly unbalance the buffer. Feedback may also stop, in which case the driver can neither stop immediately nor reuse the last value indefinitely. The driver therefore uses three layers: the estimator filters out anomalous samples, the state machine decides when the rate can be trusted, and the gate decides when music output begins.

#### Estimator

```text
ingest(sample x in Q32, sequence, timestamp):
  sequence or timestamp did not increase                    -> reject
  x is 0 or above the value for 768 kHz                     -> reject
  |x/nominal - 1| > 100,000 ppm                             -> reject (outside the nominal range)
  history >= 3 and |x/median(history) - 1| > 10,000 ppm     -> reject (local outlier)
  push into a window of 5; m = window median (upper one for an even count)
  first sample: R = m
  otherwise:    move R towards m by max(1, |m - R| shifted right by 2)
  consecutive accepted += 1
  stable = consecutive accepted >= 3 and the last 3 samples lie within 2,000 ppm of their median
  any rejection: consecutive accepted = 0, stable = false
```

The median window suppresses isolated spikes and the quarter step provides further smoothing. If the input changes abruptly by 1000 ppm and stays there, the median switches to the new value only at the third new sample, after which the error shrinks to three quarters per step (calculated), as shown below.

| Sample index after the change | 1 | 2 | 3 | 4 | 5 | 8 | 12 | 16 | 20 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Offset of the estimate (ppm) | 0 | 0 | 250 | 437.5 | 578.1 | 822.0 | 943.7 | 982.2 | 994.4 |

With a report period of 1 ms, the error falls below 6% after 12 ms. The frequency of a real crystal drifts slowly with temperature, so this response is more than sufficient; its main purpose is fast convergence at the start of playback. [`usb_feedback_estimator_test.cpp`](../../modules/native/src/main/cpp/tests/usb/feedback/usb_feedback_estimator_test.cpp) asserts that a 1000 ppm step is approached monotonically and without overshoot within 24 samples.

The hard range of ±100,000 ppm cannot separate the two rate families. 48 kHz deviates from 44.1 kHz by +88,435 ppm, and the reverse deviation is −81,250 ppm; both lie inside the range (calculated). If the DAC in fact remains at 48 kHz while the player assumes 44.1 kHz, the estimator accepts the rate and playback runs fast and high; without a reliable readback, the check in section 4.3 does not notice it either. A rate-family check therefore runs before the first lock, as described below. Errors by a factor of two (for example 96 kHz instead of 48 kHz) are still treated as a shift by the format correction and remain invisible with explicit feedback.

#### Rate-family check

A real crystal is off by a few hundred ppm at most. A feedback value that matches the ratio of the other family therefore shows that the DAC does not run on the requested clock. The check applies only while acquiring and only to a stable estimate; see [`usb_feedback_rate_family.cpp`](../../modules/native/src/main/cpp/usb/feedback/usb_feedback_rate_family.cpp).

```text
check_family(stable estimate R, nominal R0, requested rate f):
  f is a multiple of 11025 -> other = 160/147
  f is a multiple of 12000 -> other = 147/160
  anything else            -> no check, lock as usual
  |R / (R0 * other) - 1| <= 3,000 ppm
      -> wait for the switch: restart the acquisition, keep sending silence
  already waiting          -> keep waiting, unless R is within 3,000 ppm of R0
  R is not within 3,000 ppm of R0, for the first time
                           -> discard the samples and measure once more
  otherwise                -> lock as usual

while waiting, max(1 s, 16 T) after the first such estimate, with or without feedback:
  fail feedback_rate_mismatch, report f * other
```

The wait of 1 s allows for DACs that switch their clock late: as soon as the requested rate is measured, the stream locks and plays as usual. Only the requested rate completes the switch, so a rate passed on the way does not lock. Missing or jittering feedback neither ends the wait early nor extends it. With a long report period $T$ the limit is 16 periods. Only silence is sent while waiting, so the listener never hears audio at the wrong pitch. After a failure, the retry described in section 4.3 reopens the device at its actual rate and the audio is resampled. A deviation that does not match the other family is left alone, because some DACs use the feedback value to adjust their own buffer at the start. The first time it appears, however, the samples are discarded and the rate is measured once more, with the acquire timeout restarted this one time, because the average of old and new samples also lies between the families when the clock switches right at the start. A sudden change before the lock discards the old samples as well; otherwise the new rate would be treated as an outlier for ever. [`usb_explicit_feedback_runtime_test.cpp`](../../modules/native/src/main/cpp/tests/usb/feedback/usb_explicit_feedback_runtime_test.cpp) asserts these cases with synthetic feedback: a DAC stuck in the other family, a late switch, missing or jittering feedback during the switch, a rate passed on the way, and an ordinary deviation.

#### State machine

| Parameter | Value | Note |
|---|---|---|
| Acquire timeout | $\max(250\ \text{ms}, 64T)$ | $T$ is the nominal feedback period; during the wait for a clock switch not shorter than that wait |
| Soft miss | $\max(32\ \text{ms}, 8T)$ | Holdover starts after this |
| Hard holdover | $\max(500\ \text{ms}, 64T)$ | Counted from the start of holdover |
| Relock | 3 consecutive stable samples, error at most 1,000 ppm | Each sample moves the rate by at most 2,000 ppm |
| Threshold for reacquisition in place | Soft miss plus half of hard holdover | 282 ms for a 1 ms period |
| Consecutive transfer errors | 8 | Reaching the limit is a failure |

The code combines an absolute lower bound with a lower bound in periods: the former prevents a false alarm when a high-speed device omits reports for a few milliseconds, the latter ensures that a slow feedback endpoint has the opportunity to report several times. See [`usb_feedback_clock.cpp`](../../modules/native/src/main/cpp/usb/feedback/usb_feedback_clock.cpp) and [`usb_explicit_feedback_runtime.cpp`](../../modules/native/src/main/cpp/usb/feedback/usb_explicit_feedback_runtime.cpp).

```mermaid
stateDiagram-v2
    [*] --> Acquiring: stream starts
    Acquiring --> Locked: estimate stable
    Acquiring --> Acquiring: rate of the other family
    Acquiring --> Failed: acquire timeout or lasting mismatch
    Locked --> Holdover: soft miss
    Holdover --> Relocking: valid sample
    Relocking --> Locked: 3 stable in a row within tolerance
    Relocking --> Holdover: sample rejected
    Holdover --> Failed: hard holdover timeout
    Relocking --> Failed: hard holdover timeout
    Failed --> [*]
```

```text
on_event(kind, estimate E, now t):
  if t is earlier than the previous event -> Failed NonMonotonicTime
  # deadlines first, so that a late sample cannot bypass them
  Acquiring and t - start >= acquire timeout              -> Failed AcquireTimeout
  Locked and t - last valid sample >= soft miss:
      -> Holdover, start of holdover = last valid sample + soft miss   # the time it was due, not now
  Holdover or Relocking and t - start of holdover >= hard holdover     -> Failed HoldoverTimeout
  kind = tick: done
  kind = sample rejected:
      Relocking -> back to Holdover
      done
  kind = valid estimate:
      last valid sample = t
      Acquiring: rate = E; if stable -> Locked
      Locked:    rate = E
      Holdover:  -> Relocking, then as in the next line
      Relocking: move the rate towards E by at most 2,000 ppm
                 if stable and remaining error <= 1,000 ppm: count += 1, else count = 0
                 count reaches 3 -> Locked
```

Consider a typical short interruption. With $T$ = 1 ms and the last valid sample at 0 ms, holdover begins at 32 ms and transmission continues at the last trusted rate. If feedback resumes at 90 ms with a deviation of 300 ppm, the first step covers the deviation completely, since the per-step limit is 2,000 ppm, and after 3 consecutive samples the clock relocks at about 92 ms without an audible interruption. If feedback never resumes, the clock fails at 532 ms and the upper layer rebuilds the stream. Had the true rate drifted by 100 ppm during holdover, the accumulated error at 532 ms would be only about 2.3 frames (calculated), so reusing the last value for a short time is safe; the length of holdover is limited by the driver's inability to confirm that the DAC is still operating.

An interruption that ends after more than 282 ms is handled separately: the feedback runtime clears the estimator and the gate and restarts in the acquiring state. This threshold must be smaller than 532 ms, a constraint that resulted from a fix. The two values were previously equal, and because the event thread advances the clock every 1 to 10 ms, it always declared failure first and tore the stream down, so reacquisition in place never executed. Taking half of the hard holdover leaves a margin on both sides. Output is silent again during reacquisition, which produces a short pause, but the device does not have to be reopened.

Errors of feedback transfers are handled according to their type. Cancellation and a detached device fail immediately. Transfer errors, packet errors and length errors count as rejected samples and cause failure only after 8 in a row. A callback from another stream generation is counted and does not affect the current stream.

#### Silence gate before the first lock

Before lock the driver knows only the nominal rate. Releasing music at the nominal rate would let the DAC's buffer drift and then cause a step change in rate. The driver therefore sends silence first.

```text
next_packet(music available or not):
  failed state -> terminate
  not locked yet, and not in a short holdover after music was released:
    silent packets reached the limit -> return "not ready"; the upper layer treats it as a transport failure
    take the packet length from the nominal rate, content zero, count += 1
  otherwise:
    mark music as released; in Holdover or Relocking pick up the latest trusted rate
    take the packet length from the trusted rate; fill with music if available, zero if not
```

If any packet of a transfer is silent, the entire transfer is filled with zeros, and the music data stays in the ring buffer until lock and is then played from the beginning. The lock time therefore appears as a start-up delay; the beginning of the track is not lost and no pitch error occurs. At start-up all 16 transfers are filled with silence before the first feedback report can arrive, which at high speed means at least 128 ms of silence. [#502](https://github.com/cwuom/NeriPlayer/pull/502) enlarged each transfer from 1 ms to 8 ms and the duration in flight from about 16 ms to about 128 ms, which for this reason delays the first sound by up to about 110 ms.

The limit on silent packets is based on time: the longest acquire timeout, including the wait for a clock switch, plus 500 ms and one full window of packets. With a period of 1 ms this gives 13,024 packets at high speed (64×16) and 1,628 packets at full speed (8×16), about 1.63 s in both cases (calculated). A longer period raises the limit, so the acquire timeout always fires first and the limit serves only as a backstop.

After lock, the packet length is obtained from a Q32 phase accumulator:

$$\phi \leftarrow \phi + R,\quad n = \lfloor \phi/2^{32} \rfloor,\quad \phi \leftarrow \phi \bmod 2^{32}$$

This is the integer-remainder scheme of section 4.5 with a rate that can change at any time. $\phi$ is preserved when $R$ changes, so an update neither adds nor drops a frame. The rounding error of $R$ is at most half of the lowest bit, which at 8000 intervals per second takes at least about 12 days to accumulate to 1 frame (calculated); as feedback continuously corrects the rate, this error is negligible. With $R$ = 23677173760 from the worked example above, one second carries 44102 frames, with 4102 packets of 6 frames, 2 more than nominal. A new rate whose packet length would exceed the endpoint capacity is refused.

#### Implicit feedback

An implicit feedback device does not report a rate, but recording and playback run from the same crystal, so the number of frames that the recording endpoint delivers over a period equals the number that the DAC consumes over the same period. During playback the driver opens the recording interface, requests about 4 ms of data at a time and divides the actual length of each packet by the bytes per frame. Only packet lengths are read; the recorded audio is neither read nor stored. When playback stops, the recording interface returns to alternate setting 0, which transfers no data.

The rate is the ratio of total frames to total intervals over at most the last 256 batches. It reaches the estimator and state machine above only after 64 ms have accumulated, and the acquire timeout is extended to 1 s to allow for empty packets while the recording converter starts. A batch that deviates from nominal by more than 25 % plus 2 frames is treated as invalid.

The rate alone would still drift: each batch holds a whole number of frames, and the small error of the estimate keeps accumulating. After lock the driver therefore also passes the frame difference of each batch to the packet scheduler:

$$c = N - R \cdot k$$

where $N$ is the number of frames received in the batch, $k$ the number of intervals of known length (converted to playback intervals) and $R$ the sending rate before the batch. Once $c$ has accumulated to a whole frame, the scheduler sends one frame more or fewer in one packet, at most one frame per packet. When the batch changes the rate by $\Delta R$, the driver adds $\Delta R \cdot D$, where $D$ is the number of playback packets already scheduled minus the number of intervals already recorded: packets scheduled at the old rate are corrected, and $D$ is negative when recording callbacks arrive first. The difference therefore depends neither on when a callback arrives nor on the order of recording and playback callbacks. Without this term, a simulation that handles four recording batches before each refill drifts by 6.6 frames in 40 minutes in an unfavourable case (88.2 kHz, +354 ppm, full speed); with it the level stays within 2.3 frames in all combinations tried. Lost packets count towards neither $N$ nor $k$; the driver sends at the current rate in the meantime. The same holds when a whole batch fails, but its duration still counts in $D$. How many frames the lost packets contained cannot be known, so losses make the level wander randomly; the range grows slowly with the number of losses but does not keep building up in one direction.

[`usb_implicit_feedback_drift_test.cpp`](../../modules/native/src/main/cpp/tests/usb/feedback/usb_implicit_feedback_drift_test.cpp) simulates a DAC running from its own crystal, with callback jitter and lost recording packets, and records the range of the DAC's buffer level after lock (simulated, not measured).

| Scenario | Implicit feedback | Sent at the nominal rate |
|---|---:|---:|
| Full speed, 44.1 kHz, +100 ppm, 10 minutes | 2.08 frames | 2,646.9 frames |
| High speed, 48 kHz, +80 ppm, 1 % of recording packets lost, 40 seconds | 3.82 frames | 153.6 frames |
| High speed, 384 kHz, −500 ppm, 5 seconds | 1.99 frames | 960.0 frames |

Extended to 1 hour, the first scenario gives 2.12 and 15,876.9 frames. With the rate alone and without the difference correction above, the level shifts by 50.1 frames within 10 minutes.

The simulation assumes that recording and playback run at exactly the same rate, and includes neither the buffering policy of DAC firmware nor the behaviour of a phone's USB controller. The feature has not been verified on a physical DAC.

#### Test coverage

[`usb_feedback_clock_test.cpp`](../../modules/native/src/main/cpp/tests/usb/feedback/usb_feedback_clock_test.cpp) checks the state transitions at deadlines exact to the nanosecond. [`usb_explicit_feedback_runtime_test.cpp`](../../modules/native/src/main/cpp/tests/usb/feedback/usb_explicit_feedback_runtime_test.cpp) exercises the complete flow at a period of 0.5 ms and 96 kHz: lock after 3 samples, acquire failure at 250 ms, relock after a gap of 125 ms, reacquisition in place after a gap of 298.5 ms, failure beyond 532 ms, and failure after 8 packet errors. The replay test is described in section 5. Not covered are the feedback distribution of real DACs and the interleaving of feedback and audio callbacks on a real event thread.

### 4.8 PCM conversion and resampling

#### Integer and floating-point conversion

Integers are scaled to floating point by $2^{n-1}$, and floating-point values return to integers with the same factor and rounding to nearest; out-of-range values are clipped, and NaN and infinity map to 0. The earlier Kotlin conversion scaled by 32767 / 8388607 and truncated. For the 16-bit sample 20000, 20000/32768 × 32767 = 19999.39, which truncates to 19999. Evaluating all 65536 16-bit values, only 0 is restored and every other value is off by 1 LSB (calculated). The error is inaudible, but it ruled out a bit-exact result on this path ([#502](https://github.com/cwuom/NeriPlayer/pull/502)).

When channel counts differ, mono is copied to the left and right channels, stereo is averaged for a mono device, and additional device channels are filled with zeros. Channel balance attenuates one side only; the side whose gain is exactly 1 skips the floating-point round trip and retains the low bits of 32-bit samples ([#954](https://github.com/cwuom/NeriPlayer/pull/954)).

#### Design rationale for a long filter

Small dongles that support only 48 kHz are common, and a 44.1 kHz library has to be resampled for them. The early implementation used linear interpolation, which has two deficiencies. First, linear interpolation is equivalent to a low-pass filter with frequency response $\mathrm{sinc}^2(f/f_{in})$ and attenuates high frequencies strongly; #502 records about −5.5 dB at 20 kHz for 44.1→48 kHz, whereas the formula gives −6.3 dB, and since the PR does not state the measurement method, the discrepancy cannot be checked. Second, linear interpolation provides no anti-aliasing, so at 192→48 kHz content between 24 and 96 kHz folds into the audible band.

The ideal method reconstructs the band-limited continuous signal from the discrete samples and evaluates it at the new instants; the corresponding interpolation kernel is the sinc function. The sinc function is infinitely long and must be truncated by a window function. This implementation uses a Kaiser window:

$$f_c = 0.48 \cdot \min\left(1, \frac{f_{out}}{f_{in}}\right),\quad L = \mathrm{clamp}\left(\left\lceil \frac{32}{2 f_c} \right\rceil, 32, 320\right)$$

$$h(t) = 2 f_c\thinspace\mathrm{sinc}(2 f_c t)\thinspace w(t/L),\quad w(x) = \frac{I_0\left(9\sqrt{1-x^2}\right)}{I_0(9)},\quad \lvert t\rvert < L$$

Here $t$ is measured in input samples and $f_c$ in cycles per input sample; 0.48 corresponds to 96% of the lower Nyquist frequency, and $I_0$ is the modified Bessel function of order zero. $L$ is the number of taps per side, chosen to contain 32 zero crossings per side. When downsampling, $f_c$ decreases, the zero crossings move apart and the filter lengthens proportionally. The limit of 320 applies only when $f_{in}/f_{out}$ exceeds 9.6, so common conversions up to a factor of 8 are unaffected.

An output instant generally falls between two input samples. Coefficients are precomputed for 128 phases and stored as 129 rows together with the differences between adjacent rows, and the filter interpolates linearly between phases at run time. Each row is normalised separately to a sum of 1, so the DC gain is independent of the phase.

| Conversion | Taps per side $L$ | Look-ahead | Coefficient memory | Convolution multiply-adds (stereo) |
|---|---:|---:|---:|---:|
| 44.1→48 kHz | 34 | 0.77 ms | 69,904 bytes | 6.53 million per second |
| 48→44.1 kHz | 37 | 0.77 ms | 76,072 bytes | 6.53 million per second |
| 96→48 kHz | 67 | 0.70 ms | 137,752 bytes | 12.86 million per second |
| 192→48 kHz | 134 | 0.70 ms | 275,504 bytes | 25.73 million per second |
| 384→48 kHz | 267 | 0.70 ms | 548,952 bytes | 51.26 million per second |

All values in the table are calculated. Memory is $(129 + 128) \cdot 2L \cdot 4$ bytes and the number of multiply-adds is $2L \cdot 2 \cdot f_{out}$; a further $2L$ coefficient interpolations per output frame are not included. [#502](https://github.com/cwuom/NeriPlayer/pull/502) measured costs of 6 and 23 ms per second for the two conversions on a desktop CPU core, a ratio of 3.8, consistent with the ratio of 3.9 between the multiply-add counts.

Recomputing the coefficients from the same formula gives the frequency response below (calculated, including float32 coefficients and phase interpolation, not measured on a device).

| Frequency | 44.1→48 kHz | 192→48 kHz |
|---:|---:|---:|
| 18 kHz | −0.0005 dB | 0.0000 dB |
| 19.5 kHz | −0.008 dB | 0.000 dB |
| 20 kHz | −0.22 dB | 0.000 dB |
| 21 kHz | −4.4 dB | 0.000 dB |
| 22.05 kHz | −22.6 dB | −0.64 dB |
| 24 kHz | −98.2 dB | −22.2 dB |
| 26 kHz | −100.9 dB | −92.9 dB |
| 30 kHz | −118 dB | −102.5 dB |

The transition band extends from the passband edge to slightly above the Nyquist frequency. At 44.1→48 kHz, images between 22.05 and 23 kHz are not fully suppressed; at 192→48 kHz, part of the content between 24 and about 25 kHz folds into 23 to 24 kHz. Both effects lie near or beyond the upper limit of hearing and result from trading a cutoff factor of 0.96 for a shorter filter. The code comment states design goals of about −90 dB in the stopband and a flat passband up to about 19 kHz at 44.1 kHz; the calculation supports both.

#### Continuity and failure handling

```text
process(input frames):
  append to the history                              # it starts with L-1 zero frames
  while base + L <= index of the last frame:
    position = fraction*128/f_out -> phase + blend factor
    emit one frame = sum of input[base-L+1 ... base+L] * interpolated coefficients
    fraction += f_in
    base += integer part of fraction / f_out; fraction %= f_out
  drop history that is no longer needed

drain(at the end of a track or before a format change):
  append L zero frames, process as usual, then reset
```

The read position is represented by the integer `base` and the remainder `fraction`, which for the reason given in section 4.5 do not drift over long playback. Writing 4410 frames at 44.1→48 kHz first yields $\lfloor((4410-34)\cdot 48000-1)/44100\rfloor + 1 = 4763$ frames, and draining completes the output to 4800 frames; a test asserts both numbers. Splitting the input into irregular chunks of 1, 7, 64, 441, 1000 and 3 frames produces output identical byte for byte to a single write. A seek clears the ring buffer and the history together, so no tail from the old position reaches the new one. When the format changes before the resampler can drain, the lost tail is at most the look-ahead, less than 1 ms.

When the ring buffer is full or an allocation fails, the write must be repeatable without change. The computation therefore runs on a copy of the resampler, and the copy replaces the committed state only after the result has been written to the ring buffer successfully. On failure the committed state is unchanged and no input is reported as consumed.

#### PCM ring buffer

The playback thread writes the ring buffer and the event thread reads it. Its size is

$$B = \min\left(64\ \text{MiB},\ \max(f_s\thinspace b\thinspace D/1000,\ 3\thinspace c\thinspace B_t)\right)$$

where $D$ is the buffer duration in milliseconds, $b$ the number of bytes per frame, $c$ the number of transfers and $B_t$ the number of bytes per transfer; the result is aligned to whole frames. The second term ensures that the ring buffer holds at least three windows in flight, so a short buffer setting does not necessarily produce a small buffer: at 192 kHz, 8 bytes per frame, high speed and no feedback, $3 \times 16 \times 12288 = 589824$ bytes, or 384 ms, exceeds a setting of 250 ms (calculated). With explicit feedback $B_t$ is computed from the endpoint limit and the capacity is larger still. The actual delay is determined by the running level; a larger ring buffer only occupies memory.

The reader proceeds in the following order.

```text
fill(target buffer, playing or not):
  zero the whole buffer
  take the ring lock
  paused: count it as pause silence, done
  read from the ring; the missing part stays zero and counts as underrun bytes
  nothing read at all -> mark as silent, gain = 0, done
  apply gain:
    bit-perfect: zero the block if the volume is 0, otherwise leave it as it is
    normal mode: volume and balance move linearly to their targets over 80 ms
  partial underrun and not bit-perfect: fade the last 5 ms that were read to 0
  update peaks and the count of frames with signal
```

After an underrun the gain ramps up again from 0, which avoids the click produced by a jump from silence to full level. Bit-perfect mode contains no ramps; [#502](https://github.com/cwuom/NeriPlayer/pull/502) states that pausing and resuming may produce a slight click, as a deliberate trade-off.

The fill level is controlled by [`UsbExclusivePcmWritePlanner.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/usb/sink/UsbExclusivePcmWritePlanner.kt) in the Kotlin layer. Each renderer callback writes up to 16 chunks until the target level is reached. The target is at least 120 ms and at least 6 transfers, and at most three quarters of the ring buffer capacity. As soon as zeros are filled in during playback, the target doubles, up to eightfold and at most 1500 ms; after 30 s without zero filling it drops by one step. Only half of the target is reported to the player as its buffer, because dynamic scheduling makes the playback thread sleep for half of the reported value, and a smaller report wakes it earlier. Section 7.2 describes the problem these rules address.

### 4.9 Bus-speed inference on old kernels

libusb obtains the bus speed of a wrapped handle through `USBDEVFS_GET_SPEED`. Old kernels lack this ioctl, and the speed is then unknown. If the driver schedules for full speed while the device operates at high speed, the driver assumes 1000 intervals per second while the bus takes 8000, data is consumed about 8 times too fast, and a 250 ms buffer is exhausted after about 36 ms (calculated: $250/(8-1)$, assuming the producer keeps real time). The reporter of [#428](https://github.com/cwuom/NeriPlayer/issues/428) heard continuous crackling on an Android 10 phone with the buffer shown near 0, while the same DAC worked normally on other phones, which is consistent with this explanation ([#939](https://github.com/cwuom/NeriPlayer/pull/939)).

The two possible misclassifications have asymmetric consequences. Taking high speed for full speed drains data too fast and causes crackling; taking full speed for high speed places only an eighth of a millisecond of data in each interval and delivers one eighth of the audio. Neither outcome is acceptable, so the driver draws a conclusion only from evidence, checking the rules in the order of the table below; the first matching rule applies.

| Order | Evidence | Conclusion | Reason |
|---:|---|---|---|
| 1 | `bcdUSB` ≥ 3.0 | High-speed timing | A 3.x device reports 3.x only when operating at SuperSpeed, where isochronous timing also uses 125 µs |
| 2 | The active configuration contains a high-bandwidth isochronous endpoint (several transactions per microframe, or packets above 1023 bytes) | High speed | Impossible in a full-speed configuration |
| 3 | `bcdUSB` < 2.0 | Full speed | 1.x devices do not support high speed |
| 4 | Endpoint 0 packet size is not 64 | Full speed | Endpoint 0 of a high-speed device must be 64 |
| 5 | The device qualifier gives an endpoint 0 size other than 64 for the other speed | High speed | The other speed is full speed, so the current one is high speed |
| 6 | The other-speed configuration contains a high-bandwidth endpoint | Full speed | The other speed is high speed |
| 7 | Active feedback longer than 3 bytes and 3 bytes at the other speed; the reverse indicates full speed | High / full speed | The standard feedback length differs between the speeds |
| 8 | The device qualifier request is refused and active feedback has 3 bytes | Full speed | Two weaker signals in agreement |
| 9 | Anything else | Unknown, full-speed timing | See below |

The device qualifier (DEVICE_QUALIFIER) describes the configuration of the device at its other speed. The first version of #939 classified any device that answered this request as high speed. Review pointed out that a dual-speed device behind a full-speed hub also answers, and the rule was changed to compare the two speeds. Rule 8 originally required only one of its two signals; [#956](https://github.com/cwuom/NeriPlayer/pull/956) tightened it to require both, because some high-speed devices keep 3-byte feedback and some high-speed devices do not answer the device qualifier request. A full-speed conclusion admits asynchronous feedback with 1 ms packets and, if wrong, causes persistent crackling; remaining at "unknown" rejects the asynchronous endpoint and falls back to system output, where the user still hears correct audio. As a consequence, a few asynchronous DACs that support only full speed cannot use exclusive mode on such kernels.

The probe runs only when the speed is unknown and reads at most three descriptors. A device that does not answer costs a 1 s timeout per probe, while the upper layer may try 8 rates times 4 layouts, i.e. 32 candidates, for a cumulative wait of up to 32 s. The probe result is therefore cached by bus number, address, vendor ID and product ID, and an inconclusive result is retried after 30 s ([#954](https://github.com/cwuom/NeriPlayer/pull/954)). [`usb_bus_speed_inference_test.cpp`](../../modules/native/src/main/cpp/tests/usb/exclusive/usb_bus_speed_inference_test.cpp) covers every rule and the cache; the rules have not been confirmed on a real phone without the ioctl.

### 4.10 Determination of the bit-perfect status

The switch in the settings expresses the user's intent, while the status shown in the user interface must reflect what can currently be confirmed. Before [#988](https://github.com/cwuom/NeriPlayer/pull/988), float conversion and channel expansion were also shown as bit-perfect. The decision function has since resided in [`UsbExclusiveSettingsPresentation.kt`](../../app/src/main/java/moe/ouom/neriplayer/ui/screen/tab/settings/component/usb/UsbExclusiveSettingsPresentation.kt); it evaluates the table below from top to bottom and returns at the first match.

| Order | Condition | Shown |
|---:|---|---|
| 1 | No output rate | Nothing |
| 2 | Bit-perfect is off | Off |
| 3 | No input rate | Nothing |
| 4 | Input rate ≠ output rate | Resampled |
| 5 | A channel count is missing | Unverified |
| 6 | Input channels ≠ output channels | Channels mapped |
| 7 | Output bits or input encoding missing | Unverified |
| 8 | Input is float32 | Float converted |
| 9 | Input encoding is not a known integer PCM | Unverified |
| 10 | Output bits < input bits | Truncated |
| 11 | Input MIME is not `audio/raw`, or the subslot is missing | Unverified |
| 12 | The native runtime report cannot confirm it | Unverified |
| 13 | None of the above | Format matched |

Confirmation in row 12 requires all of the following conditions in the report; a missing field, or the same field occurring twice, does not count as confirmation.

| Field | Requirement |
|---|---|
| Session state | Open, streaming, not in transition, no error |
| `source` | `player_pcm` |
| `bitPerfect`, `running`, `deviceOnline` | All true |
| `transportFailed`, `lastError` | false, none |
| `rateControl` | One of `set_cur_verified`, `set_cur_verified_after_settle`, `fixed_get_cur_verified`, `read_only_get_cur_verified` |
| `negotiatedRate`, `sampleRate` | Both equal the output rate |
| `channels`, `bits`, `subslotBytes` | Same as the requested output format |

Results for several concrete combinations are shown below.

| Input | Output | Rate readback | Shown |
|---|---|---|---|
| 16-bit 44.1 kHz stereo | 44.1 kHz, 16/2 | Equal | Format matched |
| 16-bit 44.1 kHz stereo | 44.1 kHz, 24/4 | Equal | Format matched (low bits zero) |
| 24-bit 96 kHz stereo | 96 kHz, 24/4 | Unreadable | Unverified |
| 16-bit 44.1 kHz stereo | 48 kHz, 16/2 | Equal | Resampled |
| 24-bit 48 kHz stereo | 48 kHz, 16/2 | Equal | Truncated |
| float32 44.1 kHz stereo | 44.1 kHz, 32/4 | Equal | Float converted |
| 16-bit 44.1 kHz mono | 44.1 kHz stereo, 16/2 | Equal | Channels mapped |

A UAC1 device with a single fixed rate and no rate control remains "unverified". Although its descriptor declares only this rate, the program has read no evidence, and the decision does not treat a descriptor declaration as a reading.

"Format matched" is still not a proof of a bit-exact path. The player sees only decoded PCM and cannot know whether the audio was processed upstream, and the phone cannot observe resampling, digital volume or effects inside the DAC. A proof of bit-exactness would require a capture of the DAC's digital output, or isochronous data captured with a bus analyser and compared with the source file. [`UsbBitPerfectStatusTest.kt`](../../app/src/test/java/moe/ouom/neriplayer/ui/screen/tab/settings/component/usb/UsbBitPerfectStatusTest.kt) checks the values the decision function returns for various combinations of fields.

### 4.11 Volume safety

In ordinary playback the system controls the volume. Exclusive output bypasses the system, and if any stage omits its attenuation, the headphones receive a full-scale signal. The design principle of this part is therefore to output silence whenever the state cannot be confirmed.

#### Software volume

In normal mode the gain is the player's gain multiplied by the square of the system media volume fraction. For a fraction $x$ the attenuation is $20\log_{10}x^2 = 40\log_{10}x$ dB: −12.04 dB at 0.5, −24.08 dB at 0.25 and −40 dB at 0.1 (calculated). Compared with multiplying by the fraction directly, the square law attenuates more at low settings. The system volume is read synchronously once before the device opens, so that the first packet already uses the current value. Afterwards the system broadcasts for volume, mute and output device keep the value current; an observer on the settings database serves only as a fallback, because its notification arrives about 500 ms later.

Bit-perfect mode applies no software volume: at unity gain samples are copied unchanged, and at zero volume the block is cleared.

#### DAC hardware volume

In bit-perfect mode the volume keys adjust the DAC's feature unit. The driver searches backwards from the physical output terminals (headphones, line, speaker) along the topology for feature units on the playback path, to a maximum depth of 16. A volume control is usable only if its range extends at least 20 dB below $\min(\text{maximum}, 0\ \text{dB})$. A master control is preferred; without one, controls for every playback channel must be present, and if any is missing none is used.

Volume values are expressed in units of 1/256 dB. For a fraction $x$ the target value is $\mathrm{round}(256 \cdot 40\log_{10}x)$, capped at 0 dB and then rounded down to the device step, counting from the minimum. For a device with a minimum of −127.5 dB and a step of 1 dB, $x = 0.5$ gives a target of −12.04 dB, and 115 steps from −127.5 give −12.5 dB. Because the grid starts at the minimum, the highest level of this device is −0.5 dB and 0 dB cannot be reached; a test asserts both values.

```text
set_hardware_volume(x):
  no adjustable control, or x is not finite -> treat as failure
  if x equals the confirmed value: return success
  if x = 0, or several channels must be written: first make all later PCM output zeros
  write each volume control; any write shorter than 2 bytes -> failure
  if the mute state has to change: write each mute control; any write shorter than 1 byte -> failure
  remember the confirmed value; if x > 0, stop outputting zeros
failure: forget the confirmed value, output zeros for all later PCM, tell the user
```

Several channels are written under silence because the requests for left and right are sent sequentially, and the two sides briefly differ in between. Discarding the confirmed value after a failure ensures that the next attempt writes again even if the target is unchanged. These rules originate from [#986](https://github.com/cwuom/NeriPlayer/pull/986). Previously a single successful channel counted as success; the other side could remain at a very loud level, and returning to the previous setting then skipped the retry because the value had not changed. If the controls cannot be fully initialised when the device opens, the state changes to "reconnect needed" and output likewise remains silent ([#1023](https://github.com/cwuom/NeriPlayer/pull/1023)). On close the DAC's original values are restored.

Toggling bit-perfect mode during playback can also cause a level jump, because the DAC returns to 0 dB when the mode is left, so the software attenuation must be in place beforehand. The implementation first sets the software gain, then starts from the smaller of the currently applied gain and the target while cancelling any remaining ramp, and only then raises the hardware volume. Data already submitted to the USB controller cannot be recalled, so after a failed write up to one window of old data is still played.

#### Loudness warning

The first sound in exclusive mode may be far louder than expected, so the peak level is estimated once before playback starts:

$$P = \max\left(20\log_{10}(g_{sys}\thinspace g_{player}),\ P_{obs}\right)\ \text{dBFS}$$

Here $g_{sys}$ is the system volume gain and $g_{player}$ the player's gain (taken as 1 while nothing is audible yet); in bit-perfect mode their product is taken as 1. $P_{obs}$ is the peak already observed at the native output. Because $P_{obs}$ may belong to the previous track or to a paused stream, it is used only to raise the estimate, never to lower it.

| Risk | Condition | Action |
|---|---|---|
| Critical | $P \ge$ −1.5 dBFS | Ask for confirmation |
| High | $P \ge$ the user's threshold (default −6, adjustable from −24 to −1 in steps of 1) | Ask for confirmation |
| Elevated | $P \ge$ a device reference: UAC1 −7; UAC2 −10 at 96 kHz or above or at 24 bits or above, otherwise −8; unknown −8 | Classified only, no prompt |
| None | Otherwise | None |

The confirmation dialog appears only when the application is in the foreground, the action originated on this device and nothing is audible yet. With the default threshold, normal mode triggers it above a system volume fraction of about 71% (calculated: $10^{-6/40}=0.708$); bit-perfect mode has no software attenuation and triggers it every time. The estimate contains no information about the DAC's output voltage or the headphones' sensitivity; it measures digital amplitude and cannot be interpreted as sound pressure.

[`usb_feature_unit_test.cpp`](../../modules/native/src/main/cpp/tests/usb/control/usb_feature_unit_test.cpp) uses simulated control transfers to assert the quantised values, silence after a partial write, and the rewrite of all controls on the next attempt. The analogue output level of no DAC has been measured.

### 4.12 Recovery and quarantine of handles

#### Staged recovery

A transfer failure admits three remedies of different cost: restarting the stream on the same handle, closing and reopening the device, and stopping playback. Repeated restarts would turn a single short dropout into persistent clicking, so each stage has an attempt limit.

| Rule | Value | Purpose |
|---|---|---|
| First completion timeout | 3000 ms | No transfer completed after the start |
| Completion stall | 1500 ms | Worked before, then nothing completes |
| Error score limit | 8 | A run of bad packets, see section 4.5 |
| Drain after cancel | Warning at 1200 ms, deadline 3000 ms | Waiting for callbacks when the stream stops |
| Recovery on the same handle | At most 2 attempts, cleared after 10 s of stable output | Only for the two timeouts above |
| Reopening the device | At most 3 times per recovery epoch, cleared after 10 s of stable output | Other recoverable faults |
| Minimum interval between opens | 3500 ms | Longer after a failure: 5 s for ordinary faults, 18 s for high-risk faults such as claiming an interface or selecting a setting |
| Interface transition cooldown | 1500 ms | Before opening again after interfaces were released |

Recovery on the same handle is not used for adaptive and synchronous endpoints without feedback; when such an endpoint stalls, the device is reopened directly. When the reopen budget is exhausted, the driver stops playback but retains the intent to play, and playback can continue after a user action or after replugging.

Degraded quality short of a complete failure is assessed separately in the Kotlin layer. Within one sampling step, a packet error score of 4, 4 bad packets or 3 bad transfers trigger recovery; dropped write data triggers recovery when it reaches 40 ms or occurs twice in a row. PCM starvation is only logged and does not reopen the device, because reopening interrupts playback for longer than the missing data lasts.

The native side registers each recovery action once, with a stream generation and an action number, and the Kotlin layer acknowledges it before execution. The acknowledgement has five possible outcomes: acknowledged, acknowledged earlier, generation mismatch, handle closing, and nothing pending. Only the first two proceed, while a mismatch or a closing handle leads to the action being dropped, so a late action never affects a new stream. The Kotlin side removes duplicate reports by generation and number, so the device is not reopened twice.

#### Removal and reinsertion

Removal of the device is signalled by a system broadcast or by a transfer returning "no device". From then on all control requests are skipped, only local resources are released, and playback pauses. Attach and detach events each carry an increasing number. Once the attach number exceeds the detach number, open restrictions imposed by the removal lapse immediately, so a device that was just reinserted is not blocked by an old event, and each attach is processed only once. When the identity of a removed device cannot be read, the detach event is treated as possibly referring to the current device, and the current session is stopped ([#1020](https://github.com/cwuom/NeriPlayer/pull/1020)).

#### Quarantine of handles that time out

Cancelling an isochronous transfer only issues a request; until the kernel returns the transfer, its buffer may still be accessed. Most devices return transfers within milliseconds, but a few retain them for a long time after removal or on firmware faults.

```text
stop_stream:
  set the stop flag (holding the submit lock; nothing is submitted afterwards)
  stop feedback -> cancel all transfers -> wake the event thread and join it
  keep handling libusb events until none is in flight, at most 3000 ms
  some still in flight:
    the handle stays in the slot reserved at open; a separate thread keeps handling events
    first 30 s: wait 100 ms at a time
    afterwards: wait 5000 ms at a time and mark the state as drain timeout
    on errors:  back off from 100 ms, doubling up to 5000 ms
    none in flight: restore volume -> release interfaces -> close the handle -> free the slot
```

After 30 s only the polling frequency is reduced; the thread keeps waiting and never forces a release. This is a trade-off between memory safety and resource usage: occupying one slot is preferred to the risk of accessing freed memory. A device that never returns its transfers occupies a slot permanently, until the application exits.

There are 8 slots, shared by handles in use and handles being drained. A slot is reserved before the device is opened; when no slot is free, opening is refused and fallback to the speaker is blocked ([#989](https://github.com/cwuom/NeriPlayer/pull/989)). The earlier implementation searched for a place only after the timeout, so repeated timeouts could exhaust its arrays and leave further handles unserviced, and a failed allocation could leave a handle without an owner. The PR records one host run with simulated callbacks in which all 8 handles timed out, the next 1000 opens were refused, and after draining 1000 ordinary open/close cycles succeeded. No test with physical removal of a device was performed.

### 4.13 Constraints on the real-time path

An audio callback must above all avoid waits of unpredictable length: a heap allocation may enter the kernel, and a lock may be held by a lower-priority thread. This section separates the constraints that are met from those that are not.

In steady state, writing and reading PCM performs no heap allocation. [`usb_pcm_allocation_test.cpp`](../../modules/native/src/main/cpp/tests/usb/pcm/usb_pcm_allocation_test.cpp) warms up 10 times, then runs 1000 writes and reads and asserts 0 allocations, for both 44.1→48 kHz and 192→48 kHz. The test also forces each possible allocation to fail in turn and asserts that the output after a retry equals the output without failure. It replaces the global allocator and covers only the PCM pipeline; the replay buffer, the real callback, JNI and Kotlin are not included.

The callback is not lock-free. One callback takes, in sequence, at most the feedback runtime lock, the refill lock, the PCM ring buffer lock and the submit lock. The critical sections are short and contain no system calls or disk access, but the playback thread shares the ring buffer lock with the callback when it writes. Resampling completes before the lock is taken and only the copy into the ring buffer runs under the lock, so the lock hold time is proportional to the number of bytes in one write. Ordinary mutexes on Android do not guarantee priority inheritance, so priority inversion is possible in principle; this implementation relies on the 128 ms in flight to absorb it, and lock hold times have not been measured. This document therefore does not claim strict real-time behaviour.

The callback also performs work unrelated to the output: it decodes every sample to compute peak statistics for the user interface and for recovery decisions. Its cost is proportional to the number of samples, 384,000 per second for 192 kHz stereo; fully silent blocks skip this step.

Values shared between threads, such as the target gain, the stop flag, the number in flight and the stream generation, are atomic variables; locks are used only for groups of state that must change together. On the Kotlin side, writes are coordinated with closing through a counting gate. Closing first forbids new writes and then waits for writes in progress to leave; a writer checks the gate again after registering, so that a close occurring between the check and the registration is not missed. When a completed write publishes progress to the user interface, it merges only if the current state is still the same open handle, and discards the update otherwise ([#949](https://github.com/cwuom/NeriPlayer/pull/949)). The previous implementation read first and wrote later; a stop between the two was overwritten by the stale "open" state, and subsequent operations then acted on a closed handle.

### 4.14 Permission, device identity and system port matching

A DAC has two identities in Android. `UsbManager` exposes a USB device with a vendor ID, a product ID and a product name; `AudioManager` exposes an audio output port with only a type, a name and an address that may be empty. The driver opens the device through the former, while the player first queries the latter whether a given format can be played. If the two refer to different devices, the capabilities of device A are queried while device B receives the output.

The selection rules are conservative. If the user has chosen a device, it must match exactly by vendor ID, product ID and normalised name; if it is absent the result is empty, and if several devices of the same model match, the selection is refused. In "automatic" mode a device is selected only when there is exactly one candidate, and the selection is refused when there are several. Permission is requested only for the selected device. After it is granted, the request number, the device and the live permission are verified, and the device identity is verified once more after the connection opens, to guard against the device being replaced between selection and opening ([#1020](https://github.com/cwuom/NeriPlayer/pull/1020) to [#1022](https://github.com/cwuom/NeriPlayer/pull/1022)).

A system port carries no vendor or product ID and can be matched only by name. The name originates in the kernel: a line of the sound card list has the form "driver name - short name", the driver name of a USB sound card is always `USB-Audio`, and the short name holds at most 31 bytes of UTF-8. The matching rule is given below.

```text
strip the prefix "USB-Audio - " from the system port name
the port belongs to the selected DAC if and only if:
  there is one USB audio device and one port, and the port name is empty, equals the truncated
    short name, or equals "USB Device 0xVID:0xPID", which the kernel gives to unnamed devices
  or the name maps uniquely to the selected device; with several devices, every other port
    must also map to a device of its own
otherwise there is no matching system output
```

The prefix rule originates from a regression; section 7.4 analyses the silent playback it caused.

When the developer option "Disable USB audio routing" is enabled, the system publishes no USB audio port at all and the matching above has nothing to operate on, yet users often enable this option precisely to avoid the system's resampling. In this case the driver trusts `UsbManager` directly when three conditions hold together: neither the system's input list nor its output list contains a USB audio device, the selected DAC has been granted permission, and the DAC has an isochronous OUT data endpoint. Channel counts are then read from the descriptors, counting only Type I PCM alternate settings, and a feedback endpoint is not counted as a playback endpoint ([#936](https://github.com/cwuom/NeriPlayer/pull/936), [#954](https://github.com/cwuom/NeriPlayer/pull/954)).

## 5. Data

No descriptors or feedback records from real devices were used as a public data set. As of 2026-12-21, [`tests/usb/corpus`](../../modules/native/src/main/cpp/tests/usb/corpus/README.md) contains only collection rules, which forbid invented records and require real records to be stored in a non-public location.

The feedback replay test uses synthetic data: 10,000 reports 1 ms apart, a rate that jitters uniformly by ±80 ppm around nominal, reports 2000 to 2004 missing, report 5000 deviating by 50,000 ppm, and a fixed random seed of 324508639. Feedback from a real DAC typically consists of slow crystal drift superimposed on a sawtooth produced by its buffer-level control, which is distributed differently from uniform jitter. The data therefore only checks that the state machine follows the expected path and cannot be used to infer the behaviour of a particular device.

## 6. Verification

Host tests isolate the protocol, scheduling, feedback, PCM and recovery models from Android and compile and run them on a computer. The source at master `24621b0b3` registers 34 C++ tests, plus 1 runner self-check and 4 "must fail" samples, 39 CTest entries in total, each with a timeout of 60 s. The "must fail" samples deliberately trigger assertions or sanitizer errors to demonstrate that the gate reports them. As of 2026-12-21, the [test contract](../../modules/native/src/main/cpp/tests/usb/config/host-gate-contract.md) states 37 entries and 32 model tests, which disagrees with the source; the source is authoritative.

The same tests run in three configurations, namely release optimisation with assertions and warnings as errors, address and undefined-behaviour checking (ASan/UBSan), and thread checking (TSan), all executed by [`android_native_ci.yml`](../../.github/workflows/android_native_ci.yml). The tests include no fuzzing, only edge cases and deterministic replay.

Code that depends on libusb device objects lies outside the host tests. This includes the open sequence, the actual selection of alternate settings, control transfers, the transfer callback and the stop sequence; this code has only been compiled for four ABIs and reviewed manually. The test directory also contains several models compiled only for tests (a feedback engine, a transfer lifecycle, candidate scoring and a descriptor snapshot); their passing does not imply that the corresponding application code was tested.

For on-device checks, only [#1031](https://github.com/cwuom/NeriPlayer/pull/1031) records a test with physical DACs. CPU use is given with one core as 100% and comes from system tool readings in user reports, not from a controlled experiment.

## 7. Results

### 7.1 Properties asserted by host tests

| Property | Asserted threshold | Recomputed from the formula |
|---|---|---|
| 44.1→48 kHz, largest error of a 1 kHz sine (amplitude 0.5) | < 1×10⁻³ | 4.8×10⁻⁶ |
| Same conversion, amplitude ratio of an 18 kHz sine | 0.944 to 1.06 | 0.99999 |
| 192→48 kHz, residual peak after a 30 kHz sine folds | < 0.5×10⁻³ (−60 dB relative to the input amplitude) | 4.1×10⁻⁶ (−101.7 dB) |
| Heap allocations in 1000 steady-state writes and reads | 0 | n/a |
| Synthetic feedback replay | Exactly 1 holdover, 1 relock and 1 rejected outlier | n/a |

The second column gives the pass condition of each test and does not represent a measured limit of the filter; the third column was recomputed independently in Python from the formulas in section 4.8, with the amplitude ratio taken from the peak after resampling. The two differ by two orders of magnitude, which shows that the thresholds are generous: the tests detect an incorrectly implemented filter or a phase discontinuity, but not a degradation of the stopband from −100 dB to −70 dB. The tests also skip the first 200 frames, so the start-up transient is not assessed.

The replay test uses parameters that differ from production (a smoothing step of 1/2, a local outlier limit of 5,000 ppm, 4 stable samples). It therefore verifies the code path and does not evaluate the production parameters.

### 7.2 Buffering and resampling cost (#502)

| Item | Before | After |
|---|---:|---:|
| Audio in flight with high-speed explicit feedback | about 16 ms | about 128 ms |
| Added delay of the first sound | none | up to about 110 ms |
| Attenuation at 20 kHz for 44.1→48 kHz | about −5.5 dB (recorded in the PR) | −0.22 dB (calculated) |

A user's diagnostics for an AB13X (full speed, adaptive, 48 kHz/16-bit only) playing a 192 kHz float source showed only about 29 ms left in the ring buffer and about 387 ms of zeros filled in. The cause lay in the pacing of the producer. Each renderer callback wrote a single chunk and returned, and since the chunk limit was counted in input bytes, a chunk of 192 kHz float data held only about 20 ms. The playback thread then slept according to the reported buffer size, about 31 ms in the foreground and about 190 ms in the background. Producing 20 ms and consuming 31 ms per cycle supplies only about 65% of real time, and about 11% in the background (calculated), so the buffer inevitably ran dry. In addition, the doubling of the target level triggered by underruns raised the reported value and made the thread sleep even longer.

The fix writes continuously within one callback until the target level is reached and, when resampling is required, passes float data directly to the native layer, which removes per-sample conversion from the playback thread. This mechanism explains dropouts with high-rate sources that worsen in the background. Because the PR was merged without a retest on that device, an additional contributing factor cannot be excluded.

Resampling runs on the playback thread and not on the USB event thread. On a desktop CPU with size-optimised compilation (`-Oz`) it costs about 6 ms per second of audio (44.1→48 kHz) and 23 ms (192→48 kHz). The PR estimates that a phone's small cores are 4 to 5 times slower than the desktop, from which the latter conversion would occupy about 10% of one core (calculated); this figure is an estimate and was not measured.

### 7.3 CPU use (#662, #670)

| Report | Condition | Process CPU |
|---|---|---:|
| Reporter of [#662](https://github.com/cwuom/NeriPlayer/issues/662), Dimensity 9400+ tablet, Android 17, synchronous UAC2 DAC | Exclusive on | 109% to 179%, main thread 13% to 64% |
| Same, later measurement | Exclusive on | 194%, main thread 93% |
| Same | Exclusive off | 49%, main thread 4% |
| Second reporter in the same issue, Snapdragon 8 Elite phone, Android 16, asynchronous DAC | Online 96 kHz | 264% on average (232% to 285%) |
| Same | Local 96 kHz | 59.2% |
| Same | Local 192 kHz | 225% |
| Same, another player | Local 192 kHz | 17.8% |

The first reporter computed differences of CPU time from `/proc` over windows of 10 seconds; the second used thread-level readings from `top`. Both used the same application version, and neither observed errors or underruns in the USB transport, so the problem does not lie in the transport layer. The thread-level data below is the main evidence for the cause.

| Thread | First reporter (window of 5 seconds) | Second reporter, online 96 kHz |
|---|---:|---:|
| Main thread | about 100% | 70.3% |
| Playback thread | 40% to 79% | 103% (labelled the writer thread by the reporter) |
| Garbage collection (HeapTaskDaemon) | 20% to 44% | not listed |
| Reference processing (ReferenceQueueDaemon) | 19% to 40% | not listed |

Several causes can be distinguished from this data, with evidence of differing strength.

The first cause is a loop in the diagnostics refresh, which the code confirms. The old settings page used the entire native state as the trigger for a diagnostics refresh; a refresh read the latest frame counters and published a new native state, and that change triggered the next refresh. During playback the frame counters change continuously, so the loop ran without pause on the main thread, which accounts for the main-thread load. [#670](https://github.com/cwuom/NeriPlayer/pull/670) restricts refreshes to page resumption and switch changes, followed by one refresh per second, moves the work to an IO thread, and stops collection while the page is not visible.

The second cause is repeated parsing of the runtime report; the behaviour is confirmed by the code, while its magnitude is inferred. The native layer reports its state as a long `key=value` text, which the Kotlin layer splits into a field table with a regular expression. Write planning had cached the parse result since [#502](https://github.com/cwuom/NeriPlayer/pull/502), but backpressure handling and stall recovery each parsed the text again. Every parse creates many short-lived strings, which is consistent with the high load of the two garbage collection threads. #670 lets all three consumers share one parse result, while free space is still read live. The diagnostics refresh also generates and parses this text, so the two causes amplify each other.

The third item is the gap between online and local playback, which remains unexplained. For the second reporter, process load rose from 59.2% to 264% when the same track was played online instead of locally. The reporter suspected decryption and buffering of the online stream; the USB path does not distinguish the origin of the data, and #670 did not change this part.

Two further observations do not fully agree with an explanation through the user interface. For the first reporter, CPU load did not decrease after switching to the home screen (146% against 147%); the second reporter found that changing pages reduced the main-thread load while the writer thread remained at about 100%. The cause of the former was not determined: the old code did not stop collecting state when the page was hidden, but a stopped user interface normally no longer recomposes, and whether the loop continued was not verified. The latter indicates additional cost on the writer thread, of which the second cause explains only a part.

#670 states explicitly that CPU load and temperature after the fix were not verified. As of 2026-12-21 this document has no post-fix figures and cannot claim that the problem is resolved. The gap between the two reporters' figures and the comparison player likewise cannot be attributed directly to the USB driver, because decoding, user interface and background work differ between the two applications.

### 7.4 Check with physical DACs (#1031)

#### Fault sequence

`NeriPlayer-993490f5d.12181634`, published on 2026-12-18, produced no sound at all with a DAC connected and exclusive mode enabled, while the progress bar advanced normally; the release has since been marked as a pre-release on GitHub. The diagnostics report showed four states at once: the system route waiting for a USB output, an idle exclusive session, no input format, and a player in the playing state. The complete causal chain is as follows.

1. [#1022](https://github.com/cwuom/NeriPlayer/pull/1022) began to require that the system port belong to the permitted USB device and compared the two names directly.
2. The system port name was `USB-Audio - CS43131 HIFI Audio` and the USB product name was `CS43131 HIFI Audio`. The two could never be equal, so even a single connected DAC did not match.
3. The capability query returned "no usable output", and exclusive output reported every PCM format as unsupported.
4. ExoPlayer found no renderer able to play the audio track and selected none, but its clock kept running, so progress advanced without sound and without an error.

[#1031](https://github.com/cwuom/NeriPlayer/pull/1031) strips the fixed prefix when system ports are read and accepts the name the kernel generates for unnamed devices. The ownership check is retained: ports of other DACs, ambiguous names and mismatched IDs are still rejected. All 5 new tests fail on the code without the fix.

The defect passed the tests of the time because all port names in the tests were written like USB product names, and none carried the prefix used by a real system. A similar risk remains: the kernel's quirk table assigns fixed names to a few devices, and as of 2026-12-21 those ports are still rejected. The check also revealed an older problem, predating #1022, that the PR leaves unchanged: when the DAC named in the settings is not connected while another DAC is, the progress bar likewise advances without sound or message.

#### Results of the check

The check was performed on an Android 17 phone with a signed build of the branch; the results are shown below.

| Device | Observation |
|---|---|
| CS43131 | The published release stayed on the system path with 0 completed frames; with the fix it opened on the native path and completed frames |
| KM-HIFI-384KHZ | With the fix it opened on the native path and completed frames |
| AB13X | The log of the opening phase had been overwritten; it was still playing when unplugged, with about 1.59 million frames with signal |

Unplugging a DAC paused playback. At 48 kHz, 1.59 million frames correspond to about 33 seconds (calculated). These records show that data was delivered to and accepted by the DACs; they do not demonstrate a bit-exact path, sound quality or long-term stability.

## 8. Negative results and abandoned approaches

The early resampler used linear interpolation, whose advantages are low cost and almost no delay. At 44.1→48 kHz it attenuated about 5.5 dB at 20 kHz, and at 192→48 kHz it folded content between 24 and 96 kHz into the audible band. It has been replaced by the polyphase filter, at the cost of less than 1 ms of look-ahead and a few to a few tens of milliseconds of computation per second.

The early implementation used one transfer per feedback period, so that every packet could use the latest feedback value. As a result a high-speed device had only about 16 ms in flight and dropped out at the slightest delay of the event thread. Crystal frequency changes on a time scale of seconds, and feedback that takes effect 128 ms later has no audible effect, so each transfer now holds 8 ms.

The early implementation enlarged the USB queue during playback, intending to trade more data in flight after warm-up for stability. Instead, some endpoints without feedback stopped completing requests. The cause was not determined; it is presumably related to how some phone USB controllers handle large numbers of pending isochronous requests. The PCM ring buffer is enlarged instead.

The early implementation reopened the device automatically on PCM starvation. Starvation indicates that the playback thread cannot keep up, and reopening the device does not make it faster but adds a longer interruption. Starvation is now only logged and handled by doubling the target level.

The early bus-speed inference concluded full speed from a single weak signal. Both 3-byte feedback and a refused device qualifier request have counterexamples when they occur alone; both are now required together, see section 4.9.

Further abandoned approaches are treating one successfully written volume channel as success (section 4.11), searching for a quarantine place only after the timeout (section 4.12), and matching a DAC by the unmodified name of the system port (section 7.4).

The early implementation routed the background anchor track to the speaker. In exclusive mode the application keeps a system audio track to retain its eligibility for background playback, and early versions routed this track explicitly to the speaker. From Android 12 the system treats the device of such an explicit route as the target of media volume, so the volume keys adjusted the speaker level in the background. Following the system's default route restored the volume keys; whether this approach remains effective on vendor systems with aggressive background process management has not been verified ([#502](https://github.com/cwuom/NeriPlayer/pull/502)).

## 9. Limitations and threats to validity

In terms of function, the driver supports neither implicit feedback on UAC1, Type II/III formats and DSD, nor asynchronous endpoints that depend on feedback on a SuperSpeed bus or at unknown speed; such devices fall back to system output. When a device is marked asynchronous but has no usable feedback endpoint, the host cannot measure its clock and the deviation cannot be corrected. Clock multiplier ratios are not taken into account. The automatic clock switch (section 4.2) needs a device with a readable clock validity control and has not been verified with a physical DAC; devices that expect the host to choose between two internal clocks by sample rate are not supported.

The rate-family check (section 4.7) depends on feedback. When an asynchronous DAC has no feedback endpoint and no reliable sample-rate readback and does not switch its clock as requested, audio still plays at the wrong speed without an error, and only the "unverified" status in the interface indicates the risk. Explicit feedback cannot separate rates that differ by a power of two. The check has not been verified with a physical DAC.

The endpoint scoring function depends on libusb device objects and has no direct test.

Apart from #1031, almost no USB change has been verified with a physical DAC. No data exists on behaviour that involves phone USB controllers, DAC firmware and vendor systems, for example whether the 1500 ms cooldown suffices or whether stall detection produces false alarms. The explanation #939 gives for #428 is consistent with the symptoms but has not been confirmed on the reporter's device. The check in #1031 found that when the DAC named in the settings is not connected while another DAC is, progress advances without sound or message; as of 2026-12-21 this problem is not fixed.

#502 records an attenuation of −5.5 dB at 20 kHz for linear interpolation, whereas the $\mathrm{sinc}^2$ formula gives −6.3 dB; the PR gives no measurement method, so the discrepancy cannot be checked.

The CPU data comes from two users, with measurement tools, tracks and system load not controlled, and cannot be used to compare players. The CPU gap between online and local playback in #662 is unexplained, and no CPU figure exists after #670 was merged, so the effect of the fix is unverified.

The synthetic feedback replay uses parameters that differ from production; it verifies the behaviour of the state machine and does not represent the jitter distribution of a real DAC. The pass thresholds of the filter tests are far wider than the calculated values, so a slight degradation would not be detected. The test contract `host-gate-contract.md` states 37/32 entries, while the source at master `24621b0b3` has 39/34; the two disagree.

Data already submitted to the USB controller cannot be recalled. An ordinary volume change takes effect only after the roughly 128 ms in flight have played, and silence after a failed write of the DAC hardware volume is delayed by the same amount; full-speed devices without feedback have 320 ms in flight, where the delay is more noticeable.

End-to-end latency, clock jitter, distortion, noise floor and power consumption were not measured; all latency figures in this document are derived from buffer sizes.

## 10. Reproducibility

All driver code, host tests and CI configuration are public; records from real devices are not. The host tests are run with the following command.

```bash
tools_pub/usb-async-lab host-test \
  --manifest modules/native/src/main/cpp/tests/usb/config/run-manifest.example.yaml \
  --profile release-werror-asserts
```

`--profile` also accepts `asan-ubsan` and `tsan`. The compiler flags of each configuration are given in the [test contract](../../modules/native/src/main/cpp/tests/usb/config/host-gate-contract.md).

All calculations in this document can be reproduced from the formulas given. Packet sequences and feedback conversion use integer arithmetic only and can be verified by hand; the filter response requires generating the 129 rows of coefficients from the formulas in section 4.8, normalising each row, converting to float32, and taking the Fourier transform of the impulse response after linear interpolation between phases.

Results with a physical DAC also depend on the phone's kernel, its USB controller and the DAC firmware. These should be recorded when reproducing, together with the following items from the diagnostics report: the source of the bus speed, the synchronisation type, the feedback endpoint, `bInterval`, the state of the rate readback and the number of transfers in flight.

## 11. Timeline

| Date | Event |
|---|---|
| 2026-04 | [#100](https://github.com/cwuom/NeriPlayer/issues/100): Rain-Clear requests USB exclusive playback; the maintainer replies on 04-06 that no device is available |
| 2026-07-10 | UAC1 exclusive output enters the repository |
| 2026-07-14 | UAC2 support |
| 2026-07-20 | Explicit feedback runtime and UAC2 topology |
| 2026-10-08 | [#502](https://github.com/cwuom/NeriPlayer/pull/502): resampling, bit-perfect mode, buffering and volume reworked |
| 2026-11-17 | [#670](https://github.com/cwuom/NeriPlayer/pull/670): diagnostics refresh loop removed |
| 2026-12-15 | [#936](https://github.com/cwuom/NeriPlayer/pull/936) to [#940](https://github.com/cwuom/NeriPlayer/pull/940), [#949](https://github.com/cwuom/NeriPlayer/pull/949): output with system routing disabled, channel balance, speed inference, teardown |
| 2026-12-16 | [#954](https://github.com/cwuom/NeriPlayer/pull/954), [#956](https://github.com/cwuom/NeriPlayer/pull/956): review fixes |
| 2026-12-18 | [#986](https://github.com/cwuom/NeriPlayer/pull/986), [#988](https://github.com/cwuom/NeriPlayer/pull/988), [#989](https://github.com/cwuom/NeriPlayer/pull/989), [#1020](https://github.com/cwuom/NeriPlayer/pull/1020) to [#1023](https://github.com/cwuom/NeriPlayer/pull/1023), [#1031](https://github.com/cwuom/NeriPlayer/pull/1031) |
| 2027-01-01 | [#1394](https://github.com/cwuom/NeriPlayer/pull/1394), [#1398](https://github.com/cwuom/NeriPlayer/pull/1398): asynchronous DACs without a feedback endpoint at the nominal rate, UAC2 implicit feedback |
| 2027-01-02 | [#1409](https://github.com/cwuom/NeriPlayer/pull/1409): detects a DAC that stays in the other rate family from its feedback |
| 2027-01-02 | [#1410](https://github.com/cwuom/NeriPlayer/pull/1410): switches to an internal clock when the external clock has no signal |

[#698](https://github.com/cwuom/NeriPlayer/pull/698) (2026-11-21) changed the buffer of the system AudioTrack and is not part of exclusive output.

## References

1. Android Open Source Project. [Preferred mixer attributes on USB devices](https://source.android.com/docs/core/audio/preferred-mixer-attr).
2. USB Implementers Forum. [Universal Serial Bus Device Class Definition for Audio Devices, Release 1.0](https://www.usb.org/document-library/audio-device-document-10), 1998.
3. USB Implementers Forum. Universal Serial Bus Device Class Definition for Audio Devices, Release 2.0, 2006. Current consolidated text: [Audio 2.0 with Errata and ECN](https://usb.org/sites/default/files/Audio2_with_Errata_and_ECN_through_Apr_2_2025.pdf).
4. USB Implementers Forum. Universal Serial Bus Specification, Revision 2.0, 2000, section 5.12.4.2.
5. Linux kernel. [`sound/usb/endpoint.c`](https://android.googlesource.com/kernel/common/+/refs/heads/android-mainline/sound/usb/endpoint.c).
6. [libusb](https://github.com/libusb/libusb) 1.0.30.
