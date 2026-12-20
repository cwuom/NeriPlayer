#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <vector>

namespace neri::lyricalign {

/** 对数概率按负数存成 16 位，一格这么大；最低能存到 -64 */
constexpr float kScoreStep = 1.0f / 1024;

/** 模型输出：每 20 毫秒一帧，每帧是各个读音符号的对数概率，编号 0 是空白。由 packScores 写成 */
struct FrameScores {
    const uint16_t* values = nullptr;
    int frames = 0;
    int symbols = 0;
    /** 每帧有人唱对没人唱的对数几率，大于 0 是有人唱；旧模型没有这一列 */
    const float* voicing = nullptr;

    const uint16_t* row(int frame) const { return values + static_cast<std::size_t>(frame) * symbols; }
    float at(int frame, int symbol) const { return -kScoreStep * static_cast<float>(row(frame)[symbol]); }
};

/** 读音符号按顺序平铺；unitEnds[i] 是第 i 个字的符号终点，lineEnds[i] 是第 i 行的字终点 */
struct Lyrics {
    std::vector<int> symbols;
    std::vector<int> unitEnds;
    std::vector<int> lineEnds;
    /** 括号里的垫词，可能没唱，也可能和主唱叠在一起；空的表示都是正词 */
    std::vector<uint8_t> asides;

    bool aside(int unit) const { return !asides.empty() && asides[unit] != 0; }
    int units() const { return static_cast<int>(unitEnds.size()); }
    int lines() const { return static_cast<int>(lineEnds.size()); }
    int firstSymbol(int unit) const { return unit == 0 ? 0 : unitEnds[unit - 1]; }
    int firstUnit(int line) const { return line == 0 ? 0 : lineEnds[line - 1]; }
    int symbolCount(int line) const;

    /** 终点都不回退、不越界，每个字至少一个符号，每行至少一个正词，编号都在模型的范围内 */
    bool valid(int symbolKinds) const;
};

/** 一个符号再怎么不像，对数概率也只算到这么低，免得一个音毁掉整行 */
constexpr float kLowestLogProbability = -7.0f;

/** 歌词里没有的人声，每帧比最像的那个符号低多少；太小会抢走歌词，太大时和声会把歌词拖过去 */
constexpr float kForeignVoiceCost = 1.0f;

/** 一个字的第一个和最后一个符号落在哪一帧；没有对齐或者跳过的垫词是 -1 */
struct Span {
    int first = -1;
    int last = -1;
    /** 每个符号在自己占的那几帧里的最高对数概率，加起来 */
    float evidence = 0.0f;
};

/** 行首离歌词写的时间在这么多帧以内不扣分，再远每帧扣一点，扣到上限为止 */
constexpr int kHintSlackFrames = 15;
constexpr float kHintFrameCost = 0.5f;
constexpr float kMaxHintCost = 10.0f;

/** 一行大概从哪一帧开始唱。音频剪掉过一段、说不准这一行在断开处的哪一边时，两个可能的时间不一样 */
struct LineHint {
    int frame = 0;
    int otherFrame = 0;

    int distance(int from) const { return std::min(std::abs(from - frame), std::abs(from - otherFrame)); }

    float cost(int from) const {
        return std::min(kHintFrameCost * static_cast<float>(std::max(distance(from) - kHintSlackFrames, 0)), kMaxHintCost);
    }
};

/** 默认每一行都必须唱到，也没有时间可以参考 */
struct LineRules {
    /** 音频里没有的行可以整行跳过，这一行的每个字都是 -1 */
    bool mayBeMissing = false;
    /** 空的，或者每行一个。离得越远越吃亏，但是有上限，所以写错的时间压不过听得清楚的声音 */
    std::vector<LineHint> hints;
};

/**
 * 在 [firstFrame, endFrame) 里对齐整份歌词，结果写进 spans，每个字一个
 * 行与行之间可以夹着歌词里没有的人声；装不下时返回 false，spans 不变
 */
bool alignLines(
    const FrameScores& scores,
    const Lyrics& lyrics,
    int firstFrame,
    int endFrame,
    const LineRules& rules,
    std::vector<Span>& spans
);

/** 这一行正词的每个符号在自己那几帧里的最高概率，取几何平均，0 到 1 */
float lineConfidence(const Lyrics& lyrics, int line, const std::vector<Span>& spans);

} // namespace neri::lyricalign
