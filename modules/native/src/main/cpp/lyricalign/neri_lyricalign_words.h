#pragma once

#include "lyricalign/neri_lyricalign_ctc.h"

#include <vector>

namespace neri::lyricalign {

/**
 * 行的位置定好以后，重新定行里每个字从哪一帧开始
 *
 * 整首对齐只认最像的一条路，伴奏响、听不太清时，稍微差一点的另一条路就能让一串字一起偏。
 * 这里在每一行自己的时间段里把所有唱法按概率加起来，每个字取把握最集中的地方。没有对齐的字不动；
 * hints 和对齐时用的一样，没有行时间就是空的
 */
void settleWords(const FrameScores& scores, const Lyrics& lyrics, const std::vector<LineHint>& hints, std::vector<Span>& spans);

} // namespace neri::lyricalign
