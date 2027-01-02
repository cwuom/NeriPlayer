# Hidden framework interfaces are supplied by Android at runtime. The hidden-api
# module provides compile-time declarations only, so these types are absent from
# the APK and the public SDK's android.jar used by R8.
-dontwarn android.net.IConnectivityManager
-dontwarn android.net.IConnectivityManager$Stub
-dontwarn android.os.INetworkManagementService
-dontwarn android.os.INetworkManagementService$Stub

# native 静态绑定要求 USB 桥接类名和方法名保持稳定
-keepclasseswithmembernames,includedescriptorclasses class moe.ouom.neriplayer.core.player.usb.transport.UsbExclusiveNativeBridge {
    native <methods>;
}

# 音效 DSP 同样使用静态 JNI 绑定
-keepclasseswithmembernames,includedescriptorclasses class moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsNativeBridge {
    native <methods>;
}

# 空间音频同样使用静态 JNI 绑定
-keepclasseswithmembernames,includedescriptorclasses class moe.ouom.neriplayer.core.player.spatial.SpatialNativeBridge {
    native <methods>;
}

# 人声分离的前后处理同样使用静态 JNI 绑定
-keepclasseswithmembernames,includedescriptorclasses class moe.ouom.neriplayer.core.player.karaoke.engine.VocalWindowNativeBridge {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class moe.ouom.neriplayer.core.player.karaoke.engine.NpuVocalNativeBridge {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class moe.ouom.neriplayer.core.player.karaoke.engine.NpuNetworkNativeBridge {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class moe.ouom.neriplayer.core.player.karaoke.engine.GpuVocalNativeBridge {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class moe.ouom.neriplayer.core.player.karaoke.engine.GpuNetworkNativeBridge {
    native <methods>;
}

# ExecuTorch 的运行库从 native 按类名和方法名访问 fbjni 的 Java 类，fbjni 自身不带混淆规则
-keep class com.facebook.jni.** { *; }
-keep class com.facebook.soloader.nativeloader.** { *; }

# FFmpeg 从 native 回调私有缓冲区扩容方法
-keep,allowoptimization,allowobfuscation class androidx.media3.decoder.ffmpeg.FfmpegAudioDecoder {
    private java.nio.ByteBuffer growOutputBuffer(
        androidx.media3.decoder.SimpleDecoderOutputBuffer, int
    );
}

# app_process and Shizuku construct these fixed entrypoints outside normal app calls
-keep class moe.ouom.neriplayer.core.player.privileged.coloros.ColorOsRootMain {
    public static void main(java.lang.String[]);
}
-keep class moe.ouom.neriplayer.core.player.privileged.coloros.ColorOsUserService {
    public <init>(android.content.Context);
}
