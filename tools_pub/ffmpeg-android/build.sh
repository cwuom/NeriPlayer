#!/bin/bash
# 重新编译 app/libs 里的 FFmpeg 解码库，在原来的解码器之外加上 APE
# 用法: tools_pub/ffmpeg-android/build.sh <NDK r27 目录> [工作目录]
# 整个 AAR 都从源码生成：Java 部分取自 Media3，native 部分加上精简过的 FFmpeg
set -euo pipefail

FFMPEG_TAG=n6.0.1
FFMPEG_COMMIT=c41ff724ede7da657762d61097e26fac296c53bf
# 6.0 的 APE 解码器会解错一部分 24 位文件，7.1 起修好，只把这一个文件换成新的
APE_TAG=n7.1
APE_COMMIT=b08d7969c550a804a59511c7b83f2dd8cc0499b8
# 要和 gradle/libs.versions.toml 里的 Media3 一致，Java 部分直接继承它的类。换版本时一起更新 sources.sha256
MEDIA3_TAG=1.11.2
API=28
DECODERS=(vorbis opus flac alac pcm_mulaw pcm_alaw mp3 amrnb amrwb aac ac3 eac3 dca truehd ape)

HERE=$(cd "$(dirname "$0")" && pwd)
AAR="$(cd "$HERE/../../app/libs" && pwd)/lib-decoder-ffmpeg-media3-$MEDIA3_TAG-ffmpeg-6.0-api28-common-release.aar"
# 后面会换目录，相对路径先换成完整的
NDK=$(cd "${1:?需要 NDK 目录}" && pwd)
WORK=${2:-$(mktemp -d)}
mkdir -p "$WORK"
WORK=$(cd "$WORK" && pwd)
TOOLS=$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin)
JOBS=$(nproc 2>/dev/null || sysctl -n hw.ncpu)
MEDIA3_SOURCE="https://raw.githubusercontent.com/androidx/media/$MEDIA3_TAG/libraries/decoder_ffmpeg"
JAVAC=${JAVA_HOME:+$JAVA_HOME/bin/}javac
JAR=${JAVA_HOME:+$JAVA_HOME/bin/}jar

cd "$WORK"
if [ ! -d ffmpeg ]; then
  git clone -q --depth 1 -b "$FFMPEG_TAG" https://github.com/FFmpeg/FFmpeg.git ffmpeg
fi
git -C ffmpeg fetch -q --depth 1 origin tag "$APE_TAG"
# 标签可以被移到别的提交上，编进安装包的代码要认提交号
same_commit() { [ "$(git -C ffmpeg rev-parse "$1^{commit}")" = "$2" ] || { echo "FFmpeg 的 $1 不是 $2" >&2; exit 1; }; }
same_commit HEAD "$FFMPEG_COMMIT"
same_commit "$APE_TAG" "$APE_COMMIT"
git -C ffmpeg checkout -q "$APE_COMMIT" -- libavcodec/apedec.c

# 换了 Media3 版本后要重新下载，放在带版本号的目录里
SOURCE="$WORK/media3-$MEDIA3_TAG"
# fetch <地址> <放在 $SOURCE 里的路径>。以前下载好的也要核对，内容和 sources.sha256 不一样就停下
fetch() {
  local file="$SOURCE/$2" line
  [ -f "$file" ] || { mkdir -p "$(dirname "$file")"; curl -fsSLo "$file.part" "$1"; mv "$file.part" "$file"; }
  line="$(shasum -a 256 "$file" | cut -d' ' -f1)  $2"
  grep -qxF "$line" "$HERE/sources.sha256" || { echo "和 sources.sha256 对不上：$line" >&2; exit 1; }
}
fetch "$MEDIA3_SOURCE/src/main/jni/ffmpeg_jni.cc" ffmpeg_jni.cc
fetch "$MEDIA3_SOURCE/proguard-rules.txt" proguard.txt

# 编译 Java 部分，只在编译时用到的库从 Maven 取
compile_java() {
  local package=androidx/media3/decoder/ffmpeg google=https://dl.google.com/dl/android/maven2 central=https://repo1.maven.org/maven2
  local libs="$SOURCE/libs" name classpath="" sources=()
  for name in ExperimentalFfmpegVideoRenderer FfmpegAudioDecoder FfmpegAudioRenderer FfmpegDecoderException FfmpegLibrary package-info; do
    fetch "$MEDIA3_SOURCE/src/main/java/$package/$name.java" "java/$package/$name.java"
    sources+=("$SOURCE/java/$package/$name.java")
  done
  for name in media3-common media3-decoder media3-exoplayer; do
    fetch "$google/androidx/media3/$name/$MEDIA3_TAG/$name-$MEDIA3_TAG.aar" "libs/$name.aar"
    unzip -qo "$libs/$name.aar" classes.jar -d "$libs/$name"
    classpath+=":$libs/$name/classes.jar"
  done
  fetch "$google/androidx/annotation/annotation-jvm/1.9.1/annotation-jvm-1.9.1.jar" "libs/annotation.jar"
  fetch "$google/androidx/annotation/annotation-experimental/1.4.1/annotation-experimental-1.4.1.aar" "libs/annotation-experimental.aar"
  unzip -qo "$libs/annotation-experimental.aar" classes.jar -d "$libs/annotation-experimental"
  fetch "$central/com/google/guava/guava/33.4.8-android/guava-33.4.8-android.jar" "libs/guava.jar"
  fetch "$central/org/checkerframework/checker-qual/3.43.0/checker-qual-3.43.0.jar" "libs/checker-qual.jar"
  fetch "$central/org/jetbrains/kotlin/kotlin-annotations-jvm/1.9.0/kotlin-annotations-jvm-1.9.0.jar" "libs/kotlin-annotations.jar"
  classpath+=":$libs/annotation.jar:$libs/annotation-experimental/classes.jar:$libs/guava.jar:$libs/checker-qual.jar:$libs/kotlin-annotations.jar"
  local android
  android=$(ls -d "$NDK"/../../platforms/android-*/android.jar | sort -V | tail -1)
  rm -rf "$SOURCE/classes"
  mkdir -p "$SOURCE/classes"
  "$JAVAC" -nowarn --release 8 -g:source,lines -proc:none -cp "$android$classpath" -d "$SOURCE/classes" "${sources[@]}"
  "$JAR" --create --no-manifest --date 1980-02-01T00:00:00Z --file "$PACK/classes.jar" -C "$SOURCE/classes" androidx
}

# 工作目录可能是现成的，里面的东西不是这里建的就不碰，要打包的文件另放一个新目录
PACK=$(mktemp -d "$WORK/aar.XXXXXX")
trap 'rm -rf "$PACK"' EXIT
compile_java
cp "$SOURCE/proguard.txt" "$PACK/proguard.txt"
: > "$PACK/R.txt"
cat > "$PACK/AndroidManifest.xml" <<XML
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="androidx.media3.decoder.ffmpeg" >
    <uses-sdk android:minSdkVersion="$API" />
</manifest>
XML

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
  mkdir -p "$out/obj" "$PACK/jni/$abi"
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
    -I "$WORK/ffmpeg" -I "$out/obj" "$SOURCE/ffmpeg_jni.cc" "$HERE/neri_ape_jni.cc" -o "$out/libffmpegJNI.so" \
    -Wl,-soname,libffmpegJNI.so -Wl,-z,max-page-size=16384 -Wl,-z,now -Wl,--build-id=sha1 -Wl,--no-undefined \
    ${link[@]+"${link[@]}"} \
    "$out/obj/libswresample/libswresample.a" "$out/obj/libavcodec/libavcodec.a" "$out/obj/libavutil/libavutil.a" \
    -landroid -llog -lm
  "$TOOLS/llvm-strip" --strip-unneeded "$out/libffmpegJNI.so" -o "$PACK/jni/$abi/libffmpegJNI.so"
  echo "$abi $(wc -c < "$PACK/jni/$abi/libffmpegJNI.so") bytes"
}

# 大半时间花在单线程的 configure 上，四种处理器一起编
jobs=()
build arm64-v8a aarch64-linux-android --arch=aarch64 --cpu=armv8-a & jobs+=($!)
build armeabi-v7a armv7a-linux-androideabi --arch=arm --cpu=armv7-a \
  --extra-cflags="-march=armv7-a -mfloat-abi=softfp" --extra-ldflags="-Wl,--fix-cortex-a8" & jobs+=($!)
build x86 i686-linux-android --arch=x86 --cpu=i686 --disable-asm & jobs+=($!)
build x86_64 x86_64-linux-android --arch=x86_64 --cpu=x86-64 --disable-asm & jobs+=($!)
for job in "${jobs[@]}"; do wait "$job"; done

cd "$PACK"
# 写完整了再替换，中途失败时原来的库还在
rm -f "$AAR.part"
zip -q -X "$AAR.part" AndroidManifest.xml R.txt classes.jar proguard.txt jni/*/libffmpegJNI.so
mv "$AAR.part" "$AAR"
echo "已生成 $AAR"
