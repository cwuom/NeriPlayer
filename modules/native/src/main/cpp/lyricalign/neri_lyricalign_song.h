#pragma once

#include "lyricalign/neri_lyricalign_ctc.h"

#include <cstdint>
#include <optional>
#include <vector>

namespace neri::lyricalign {

constexpr int kScoreFramesPerSecond = 50;

struct SongTiming {
    /** 每个字开始和结束的时间，单位毫秒；音频里没有这一行时是 -1 */
    std::vector<int> startMs;
    std::vector<int> endMs;
    /** 每一行的可信度，0 到 1 */
    std::vector<float> confidence;
    /** 哪些行准到可以逐字显示；歌词不是这首歌的时，全部是 0 */
    std::vector<uint8_t> trusted;
    /** 歌词自带的行时间加上多少毫秒才是唱的时间，前后不一样时取行数多的；没有行时间或看不出规律时为空 */
    std::optional<int> offsetMs;
};

/** 把模型的原始输出变成 FrameScores 用的格式；scores 每隔 stride 个数是一帧，前 symbols 个是读音符号 */
void packScores(const float* scores, int frames, int symbols, int stride, uint16_t* packed);

/**
 * 给整首歌的每个字定时间
 *
 * lineStartMs 是歌词自带的行时间，没有就传空。自带的时间经常整体偏一截，也会有几行是错的，所以先不看它对齐整首，
 * 算出整体偏移；音频剪掉过一段时，前后各算一个。再把修正后的行时间当提示重新对齐整首，离得远的扣分，扣到上限为止，
 * 所以写错的时间压不过听得清楚的声音。音频里没有的行整行跳过。
 * 没有行时间作证时，拿倒过来的歌词当对照，确认歌词真是这首歌的
 */
SongTiming timeSong(const FrameScores& scores, const Lyrics& lyrics, const std::vector<int>& lineStartMs);

/**
 * 两个模型各听了一遍同一首歌，其余和 timeSong 一样
 *
 * 按两份判断的平均来放。一个模型放错的时候自己往往也很有把握，另一个模型却很少错在同一个地方，
 * 所以没有行时间作证的行，还要和它们各自放的位置都对得上才可信。
 * 有行时间时，和它对得上的行唱得再含糊一点也可信；对不上的要两边都这么说，才算是歌词写错了
 */
SongTiming timeSongTwice(
    const FrameScores& first,
    const FrameScores& second,
    const Lyrics& lyrics,
    const std::vector<int>& lineStartMs
);

} // namespace neri::lyricalign
