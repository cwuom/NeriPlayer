// 播放器读 .ape 文件时用的解码接口，编进 libffmpegJNI.so，对应 Kotlin 里的 FfmpegApeDecoder
// 一帧 APE 有好几秒，Media3 自带的接口要一次解完整帧，内存和等待都太长，这里改成一小段一小段地取
#include <jni.h>

#include <algorithm>
#include <cstdint>
#include <cstring>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/channel_layout.h>
#include <libavutil/intreadwrite.h>
#include <libavutil/mem.h>
}

#define APE_FUNC(TYPE, NAME, ...)                                                        \
    extern "C" JNIEXPORT TYPE JNICALL                                                    \
        Java_moe_ouom_neriplayer_core_player_engine_ape_FfmpegApeDecoder_##NAME(         \
            JNIEnv* env, jobject, ##__VA_ARGS__)

namespace {

constexpr int kExtraDataSize = 6;
constexpr int kPacketHeaderSize = 8;

// 内存都用 FFmpeg 的函数分配：用标准库的容器会带进整个 C++ 运行库，每种处理器多出 300 KB
struct Decoder {
    AVCodecContext* context;
    AVPacket* packet;
    AVFrame* frame;
    uint8_t* pcm;
    unsigned int pcmCapacity;
    int pcmSize;
    int pcmRead;
    int bytesPerSample;
};

Decoder* decoderFrom(jlong handle) { return reinterpret_cast<Decoder*>(handle); }

void release(Decoder* decoder) {
    if (decoder == nullptr) {
        return;
    }
    av_frame_free(&decoder->frame);
    av_packet_free(&decoder->packet);
    avcodec_free_context(&decoder->context);
    av_freep(&decoder->pcm);
    av_free(decoder);
}

bool open(Decoder& decoder, int version, int level, int flags, int bits, int channels, int sampleRate) {
    const AVCodec* codec = avcodec_find_decoder(AV_CODEC_ID_APE);
    if (codec == nullptr) {
        return false;
    }
    decoder.context = avcodec_alloc_context3(codec);
    decoder.packet = av_packet_alloc();
    decoder.frame = av_frame_alloc();
    if (decoder.context == nullptr || decoder.packet == nullptr || decoder.frame == nullptr) {
        return false;
    }
    AVCodecContext* context = decoder.context;
    context->extradata = static_cast<uint8_t*>(av_mallocz(kExtraDataSize + AV_INPUT_BUFFER_PADDING_SIZE));
    if (context->extradata == nullptr) {
        return false;
    }
    context->extradata_size = kExtraDataSize;
    AV_WL16(context->extradata, version);
    AV_WL16(context->extradata + 2, level);
    AV_WL16(context->extradata + 4, flags);
    context->bits_per_coded_sample = bits;
    context->sample_rate = sampleRate;
    av_channel_layout_default(&context->ch_layout, channels);
    decoder.bytesPerSample = bits / 8;
    return avcodec_open2(context, codec, nullptr) == 0;
}

/** FFmpeg 按声道分开存放，24 位的放在 32 位的高位；这里交错成小端 PCM，返回字节数 */
int interleave(Decoder& decoder) {
    const AVFrame& frame = *decoder.frame;
    const int channels = frame.ch_layout.nb_channels;
    const int stored = av_get_bytes_per_sample(static_cast<AVSampleFormat>(frame.format));
    const int bytes = decoder.bytesPerSample;
    const int size = frame.nb_samples * channels * bytes;
    av_fast_malloc(&decoder.pcm, &decoder.pcmCapacity, size);
    if (decoder.pcm == nullptr) {
        return -1;
    }
    for (int channel = 0; channel < channels; ++channel) {
        const uint8_t* source = frame.extended_data[channel] + (stored - bytes);
        uint8_t* target = decoder.pcm + channel * bytes;
        for (int i = 0; i < frame.nb_samples; ++i) {
            std::memcpy(target, source, bytes);
            source += stored;
            target += channels * bytes;
        }
    }
    return size;
}

} // namespace

APE_FUNC(jlong, nativeCreate, jint version, jint level, jint flags, jint bits, jint channels, jint sampleRate) {
    auto* decoder = static_cast<Decoder*>(av_mallocz(sizeof(Decoder)));
    if (decoder == nullptr || !open(*decoder, version, level, flags, bits, channels, sampleRate)) {
        release(decoder);
        return 0;
    }
    return reinterpret_cast<jlong>(decoder);
}

APE_FUNC(void, nativeRelease, jlong handle) { release(decoderFrom(handle)); }

/** 开始解一帧；上一帧没取完的部分直接丢掉 */
APE_FUNC(jboolean, nativeBegin, jlong handle, jbyteArray data, jint size, jint skip, jint blocks) {
    Decoder* decoder = decoderFrom(handle);
    if (decoder == nullptr || data == nullptr || size <= 0 || size > env->GetArrayLength(data)) {
        return JNI_FALSE;
    }
    avcodec_flush_buffers(decoder->context);
    decoder->pcmSize = decoder->pcmRead = 0;
    AVPacket* packet = decoder->packet;
    av_packet_unref(packet);
    if (av_new_packet(packet, size + kPacketHeaderSize) != 0) {
        return JNI_FALSE;
    }
    AV_WL32(packet->data, blocks);
    AV_WL32(packet->data + 4, skip);
    env->GetByteArrayRegion(data, 0, size, reinterpret_cast<jbyte*>(packet->data + kPacketHeaderSize));
    const int result = avcodec_send_packet(decoder->context, packet);
    av_packet_unref(packet);
    return result == 0 ? JNI_TRUE : JNI_FALSE;
}

/** 让 FFmpeg 再解一段，返回值和 nativeDecode 一样 */
int decodeMore(Decoder& decoder) {
    decoder.pcmSize = decoder.pcmRead = 0;
    const int result = avcodec_receive_frame(decoder.context, decoder.frame);
    if (result == AVERROR(EAGAIN) || result == AVERROR_EOF) {
        return 0;
    }
    if (result != 0) {
        return -1;
    }
    const int size = interleave(decoder);
    av_frame_unref(decoder.frame);
    decoder.pcmSize = size > 0 ? size : 0;
    return size;
}

/**
 * 返回写进 [output] 的字节数，这一帧取完时是 0，数据损坏时是 -1
 * 3.93 以前的文件 FFmpeg 只能一次解完整帧，[output] 放不下的留到下次再取
 */
APE_FUNC(jint, nativeDecode, jlong handle, jbyteArray output) {
    Decoder* decoder = decoderFrom(handle);
    if (decoder == nullptr || output == nullptr) {
        return -1;
    }
    if (decoder->pcmRead == decoder->pcmSize) {
        const int decoded = decodeMore(*decoder);
        if (decoded <= 0) {
            return decoded;
        }
    }
    const jsize size = std::min<jsize>(decoder->pcmSize - decoder->pcmRead, env->GetArrayLength(output));
    env->SetByteArrayRegion(output, 0, size, reinterpret_cast<const jbyte*>(decoder->pcm + decoder->pcmRead));
    decoder->pcmRead += size;
    return size;
}
