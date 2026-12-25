#!/bin/bash
# 重新编译 app/libs 里的 FFmpeg 解码库，在原来的解码器之外加上 APE
# 用法: tools_pub/ffmpeg-android/build.sh <NDK r27 目录> [工作目录]
# 只替换 AAR 里的 libffmpegJNI.so，Java 部分保持 Media3 1.8.0 原样
set -euo pipefail

FFMPEG_TAG=n6.0.1
# 6.0 的 APE 解码器会解错一部分 24 位文件，7.1 起修好，只把这一个文件换成新的
APE_TAG=n7.1
MEDIA3_TAG=1.8.0
API=28
DECODERS=(vorbis opus flac alac pcm_mulaw pcm_alaw mp3 amrnb amrwb aac ac3 eac3 dca truehd ape)

HERE=$(cd "$(dirname "$0")" && pwd)
AAR="$HERE/../../app/libs/lib-decoder-ffmpeg-media3-1.8.0-ffmpeg-6.0-api28-common-release.aar"
# 后面会换目录，相对路径先换成完整的
NDK=$(cd "${1:?需要 NDK 目录}" && pwd)
WORK=${2:-$(mktemp -d)}
mkdir -p "$WORK"
WORK=$(cd "$WORK" && pwd)
TOOLS=$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin)
JOBS=$(nproc 2>/dev/null || sysctl -n hw.ncpu)

cd "$WORK"
if [ ! -d ffmpeg ]; then
  git clone -q --depth 1 -b "$FFMPEG_TAG" https://github.com/FFmpeg/FFmpeg.git ffmpeg
fi
git -C ffmpeg fetch -q --depth 1 origin tag "$APE_TAG"
git -C ffmpeg checkout -q "$APE_TAG" -- libavcodec/apedec.c
if [ ! -f ffmpeg_jni.cc ]; then
  curl -fsSLo ffmpeg_jni.cc \
    "https://raw.githubusercontent.com/androidx/media/$MEDIA3_TAG/libraries/decoder_ffmpeg/src/main/jni/ffmpeg_jni.cc"
fi

COMMON=(
  --target-os=android --enable-static --disable-shared --disable-doc --disable-programs --disable-everything
  --disable-avdevice --disable-avformat --disable-swscale --disable-postproc --disable-avfilter --disable-symver
  --enable-swresample --extra-ldexeflags=-pie --disable-v4l2-m2m --disable-vulkan
)
for decoder in "${DECODERS[@]}"; do COMMON+=("--enable-decoder=$decoder"); done

# build <ABI> <编译器前缀> <FFmpeg 的其他选项...>
build() {
  local abi=$1 target=$2 out="$WORK/out/$1"
  shift 2
  mkdir -p "$out/obj" "$WORK/aar/jni/$abi"
  # 只改了接口代码时不用重编 FFmpeg
  [ -f "$out/obj/libavcodec/libavcodec.a" ] || (
    cd "$out/obj"
    "$WORK/ffmpeg/configure" --libdir="$out" --cross-prefix="$TOOLS/$target$API-" --nm="$TOOLS/llvm-nm" \
      --ar="$TOOLS/llvm-ar" --ranlib="$TOOLS/llvm-ranlib" --strip="$TOOLS/llvm-strip" "${COMMON[@]}" "$@"
    make -s -j"$((JOBS / 4 + 1))"
  ) > "$out/build.log" 2>&1 || { tail -30 "$out/build.log" >&2; exit 1; }
  local link=()
  # 64 位 ARM 的汇编用了只能指向库内的地址，见 google/ExoPlayer#9933
  [ "$abi" = arm64-v8a ] && link+=(-Wl,-Bsymbolic)
  "$TOOLS/$target$API-clang++" -std=c++17 -O2 -fPIC -shared -nostdlib++ -fno-exceptions -fno-rtti -Wno-deprecated-declarations \
    -I "$WORK/ffmpeg" -I "$out/obj" "$WORK/ffmpeg_jni.cc" "$HERE/neri_ape_jni.cc" -o "$out/libffmpegJNI.so" \
    -Wl,-soname,libffmpegJNI.so -Wl,-z,max-page-size=16384 -Wl,-z,now -Wl,--build-id=sha1 -Wl,--no-undefined \
    ${link[@]+"${link[@]}"} \
    "$out/obj/libswresample/libswresample.a" "$out/obj/libavcodec/libavcodec.a" "$out/obj/libavutil/libavutil.a" \
    -landroid -llog -lm
  "$TOOLS/llvm-strip" --strip-unneeded "$out/libffmpegJNI.so" -o "$WORK/aar/jni/$abi/libffmpegJNI.so"
  echo "$abi $(wc -c < "$WORK/aar/jni/$abi/libffmpegJNI.so") bytes"
}

# 大半时间花在单线程的 configure 上，四种处理器一起编
jobs=()
build arm64-v8a aarch64-linux-android --arch=aarch64 --cpu=armv8-a & jobs+=($!)
build armeabi-v7a armv7a-linux-androideabi --arch=arm --cpu=armv7-a \
  --extra-cflags="-march=armv7-a -mfloat-abi=softfp" --extra-ldflags="-Wl,--fix-cortex-a8" & jobs+=($!)
build x86 i686-linux-android --arch=x86 --cpu=i686 --disable-asm & jobs+=($!)
build x86_64 x86_64-linux-android --arch=x86_64 --cpu=x86-64 --disable-asm & jobs+=($!)
for job in "${jobs[@]}"; do wait "$job"; done

cd "$WORK/aar"
zip -q -X "$AAR" jni/*/libffmpegJNI.so
echo "已更新 $AAR"
