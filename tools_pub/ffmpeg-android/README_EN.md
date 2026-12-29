# Rebuilding the FFmpeg decoder library

The app uses `app/libs/lib-decoder-ffmpeg-media3-1.11.2-ffmpeg-6.0-api28-common-release.aar`: the FFmpeg extension of Media3 1.11.2 with a trimmed FFmpeg. Google does not publish this extension, so the script here builds the whole AAR from source. To move to a newer Media3, change `MEDIA3_TAG` in the script, update `sources.sha256`, run it again and update the places that name the file.

It needs JDK 17 or later, an Android SDK with a platform installed, NDK r27 (27.0.12077973) and a network connection. All four processor types are built at the same time, which takes a few minutes:

```bash
tools_pub/ffmpeg-android/build.sh ~/Library/Android/sdk/ndk/27.0.12077973
```

A second argument sets the working directory. Running the script again there reuses the downloaded sources and the finished FFmpeg. After changing `DECODERS` or other build options, use an empty directory. Also use one for a library you are going to commit.

The code that ends up in the app is pinned: FFmpeg by commit, every other file by its checksum in `sources.sha256`. If something differs, the script stops and prints the actual value. For a new version, first compare the downloaded files with the same tag of [androidx/media](https://github.com/androidx/media), then write them into `sources.sha256`.

## Contents

- FFmpeg 6.0.1 with the decoders listed as `DECODERS` in `build.sh`. The options are those of the script that comes with Media3. No GPL parts are enabled, so the license is LGPL 2.1 or later.
- `libavcodec/apedec.c` comes from FFmpeg 7.1, because the one in 6.0 decodes some 24-bit APE files wrongly.
- The Java classes and `ffmpeg_jni.cc` come unchanged from Media3 1.11.2.
- `neri_ape_jni.cc` is the native part of `FfmpegApeDecoder`.

## Checks

With JDK 21 the Java classes come out byte for byte the same as in the committed AAR, so they can be compared. Other JDK versions change the bytecode of some classes slightly.

`ApeExtractorInstrumentedTest` decodes several APE files on a device with the built library and compares every byte with the result of FFmpeg on a computer. `FfmpegFlacDecoderAvailabilityTest` checks that the earlier decoders are still there.

The library must be aligned to 16 KB: in the output of `llvm-readelf -lW`, the last column of every `LOAD` line should be `0x4000`.
