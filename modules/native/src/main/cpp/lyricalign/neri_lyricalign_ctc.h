#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace neri::lyricalign {

/** 对数概率按负数存成 16 位，一格这么大；最低能存到 -64 */
constexpr float kScoreStep = 1.0f / 1024;

/** 模型输出：每 20 毫秒一帧，每帧是各个读音符号的对数概率，编号 0 是空白。由 packScores 写成 */
struct FrameScores {
    const uint16_t* values = nullptr;
    int frames = 0;
    int symbols = 0;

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

/** 一个字的第一个和最后一个符号落在哪一帧；没有对齐或者跳过的垫词是 -1 */
struct Span {
    int first = -1;
    int last = -1;
    /** 每个符号在自己占的那几帧里的最高对数概率，加起来 */
    float evidence = 0.0f;
};

/**
 * 在 [firstFrame, endFrame) 里对齐 [firstLine, endLine) 这几行，结果写进 spans，按整首歌的编号
 * 行与行之间可以夹着歌词里没有的人声；装不下时返回 false，spans 不变
 */
bool alignLines(
    const FrameScores& scores,
    const Lyrics& lyrics,
    int firstLine,
    int endLine,
    int firstFrame,
    int endFrame,
    std::vector<Span>& spans
);

/** 这一行正词的每个符号在自己那几帧里的最高概率，取几何平均，0 到 1 */
float lineConfidence(const Lyrics& lyrics, int line, const std::vector<Span>& spans);

} // namespace neri::lyricalign
