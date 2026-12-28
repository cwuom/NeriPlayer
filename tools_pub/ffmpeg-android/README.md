# 重新编译 FFmpeg 解码库

应用用的是 `app/libs/lib-decoder-ffmpeg-media3-1.11.2-ffmpeg-6.0-api28-common-release.aar`：Media3 1.11.2 的 FFmpeg 扩展，加上精简过的 FFmpeg。Google 不发布这个扩展，所以整个 AAR 都由这里的脚本从源码编出来。升级 Media3 时改脚本里的 `MEDIA3_TAG`，更新 `sources.sha256`，再运行一次，然后把用到文件名的地方一起改掉。

需要 JDK 17 以上、装有平台文件的 Android SDK、NDK r27（27.0.12077973）和网络，四种处理器一起编，几分钟完成：

```bash
tools_pub/ffmpeg-android/build.sh ~/Library/Android/sdk/ndk/27.0.12077973
```

第二个参数可以指定工作目录，再次编译时会沿用下载好的源码和编好的 FFmpeg。改了 `DECODERS` 等编译选项后要换一个空目录，准备提交的库也用空目录编。

编进安装包的代码都固定了内容：FFmpeg 认提交号，其余文件认 `sources.sha256` 里的校验值，对不上脚本就停下并印出实际的值。换版本时先把下载到的文件和 [androidx/media](https://github.com/androidx/media) 对应标签里的比过，再写进 `sources.sha256`。

## 内容

- FFmpeg 6.0.1，解码器见 `build.sh` 里的 `DECODERS`。编译选项与 Media3 自带的脚本相同，没有启用 GPL 部分，按 LGPL 2.1 或更新版本授权。
- `libavcodec/apedec.c` 取自 FFmpeg 7.1，6.0 的版本会解错一部分 24 位 APE。
- Java 类和 `ffmpeg_jni.cc` 取自 Media3 1.11.2，没有改动。
- `neri_ape_jni.cc` 是 `FfmpegApeDecoder` 的 native 部分。

## 检查

用 JDK 21 编出来的 Java 类和仓库里的 AAR 逐字节相同，可以拿来核对；别的 JDK 版本会让个别类的字节码略有不同。

`ApeExtractorInstrumentedTest` 在设备上用编好的库解几个 APE 文件，与电脑上 FFmpeg 的结果逐字节比较；`FfmpegFlacDecoderAvailabilityTest` 检查原有的解码器还在。

库要按 16 KB 对齐，`llvm-readelf -lW` 里每一行 `LOAD` 的最后一列都应该是 `0x4000`。
