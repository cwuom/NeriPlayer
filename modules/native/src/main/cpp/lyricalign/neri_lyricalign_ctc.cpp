#include "lyricalign/neri_lyricalign_ctc.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <limits>

namespace neri::lyricalign {
namespace {

constexpr float kImpossible = -std::numeric_limits<float>::infinity();
/** 歌词里没有的人声，每帧比最像的那个符号低多少；太小会抢走歌词，太大时和声会把歌词拖过去 */
constexpr float kForeignVoiceCost = 1.0f;
/** 跳过一组垫词的代价；不要代价时，唱得轻的垫词也会被跳过 */
constexpr float kSkippedAsideCost = 16.0f;
/** 回溯表的上限，正常的歌用不到十分之一 */
constexpr std::size_t kMaxBacktrackBytes = 96u * 1024 * 1024;

/**
 * 把要对齐的几行展开成一条状态链：符号之间隔着空白，每行前后各有一个"歌词里没有的人声"
 * 每一帧可以停在原状态、走到下一个，或者跳过一个可以省略的状态
 */
struct StateChain {
    /** 取这一帧的哪个概率，等于 symbols 时是歌词里没有的人声 */
    std::vector<int> column;
    std::vector<int> unit;
    /** 可以省略前一个状态时是 0，否则是负无穷 */
    std::vector<float> skipCost;
    /** 越过一整组垫词的近路。每个状态最多一条进来 */
    struct Detour {
        int from;
        int to;
    };
    std::vector<Detour> detours;

    void add(int source, bool previousOptional, int owner) {
        column.push_back(source);
        skipCost.push_back(previousOptional ? 0.0f : kImpossible);
        unit.push_back(owner);
    }

    int size() const { return static_cast<int>(column.size()); }

    int detourInto(int state) const {
        return std::find_if(detours.begin(), detours.end(), [&](const Detour& way) { return way.to == state; })->from;
    }
};

StateChain buildChain(const Lyrics& lyrics, int firstLine, int endLine, int foreignVoice) {
    StateChain chain;
    chain.add(foreignVoice, false, -1);
    const auto landAfterAsides = [&](int before) {
        // 落在后面的空白，或者再省掉这个空白
        const int blank = chain.size() - 2;
        chain.detours.push_back({before, blank});
        if (chain.column[blank + 1] != chain.column[before]) {
            chain.detours.push_back({before, blank + 1});
        }
    };
    for (int line = firstLine; line < endLine; ++line) {
        int previous = -1;
        int beforeAsides = -1;
        for (int unit = lyrics.firstUnit(line); unit < lyrics.lineEnds[line]; ++unit) {
            if (lyrics.aside(unit) && beforeAsides < 0) {
                beforeAsides = chain.size() - 1;
            }
            for (int i = lyrics.firstSymbol(unit); i < lyrics.unitEnds[unit]; ++i) {
                const int symbol = lyrics.symbols[i];
                chain.add(0, false, -1);
                // 相邻两个符号相同时，中间必须有空白才分得开
                chain.add(symbol, symbol != previous, unit);
                previous = symbol;
                if (beforeAsides >= 0 && !lyrics.aside(unit)) {
                    landAfterAsides(beforeAsides);
                    beforeAsides = -1;
                }
            }
        }
        chain.add(0, false, -1);
        chain.add(foreignVoice, true, -1);
        if (beforeAsides >= 0) {
            landAfterAsides(beforeAsides);
        }
    }
    return chain;
}

/** 记在回溯表里：这一步是越过一组垫词来的 */
constexpr int kDetour = 3;

/** 每格 2 比特，记录这一帧的最优路径往回退几个状态 */
class Backtrack {
public:
    Backtrack(int frames, int states)
        : stride_((static_cast<std::size_t>(states) + 3) / 4), bits_(stride_ * frames, 0) {}

    void store(int frame, const std::vector<uint8_t>& steps) {
        uint8_t* row = bits_.data() + stride_ * frame;
        for (std::size_t i = 0; i < stride_; ++i) {
            const uint8_t* four = steps.data() + 4 * i;
            row[i] = static_cast<uint8_t>(four[0] | four[1] << 2 | four[2] << 4 | four[3] << 6);
        }
    }

    int step(int frame, int state) const {
        return bits_[stride_ * frame + (state >> 2)] >> ((state & 3) * 2) & 3;
    }

    static std::size_t bytesFor(int frames, int states) {
        return (static_cast<std::size_t>(states) + 3) / 4 * frames;
    }

private:
    std::size_t stride_;
    std::vector<uint8_t> bits_;
};

/** 动态规划的一帧。数组不重叠，循环里没有分支，编译器能向量化 */
void advance(
    const float* __restrict previous,
    const float* __restrict emission,
    const float* __restrict skipCost,
    float* __restrict current,
    uint8_t* __restrict steps,
    int states
) {
    for (int s = 0; s < states; ++s) {
        const float stay = previous[s];
        const float next = previous[s - 1];
        const float skip = previous[s - 2] + skipCost[s];
        const float better = next > stay ? next : stay;
        current[s] = (skip > better ? skip : better) + emission[s];
        steps[s] = skip > better ? 2 : (next > stay ? 1 : 0);
    }
}

} // namespace

int Lyrics::symbolCount(int line) const {
    const int first = firstUnit(line);
    return unitEnds[lineEnds[line] - 1] - firstSymbol(first);
}

bool Lyrics::valid(int symbolKinds) const {
    const auto increasesTo = [](const std::vector<int>& ends, std::size_t total) {
        int previous = 0;
        for (const int end : ends) {
            if (end <= previous) {
                return false;
            }
            previous = end;
        }
        return !ends.empty() && static_cast<std::size_t>(previous) == total;
    };
    const bool wellFormed = increasesTo(unitEnds, symbols.size()) && increasesTo(lineEnds, unitEnds.size()) &&
        (asides.empty() || asides.size() == unitEnds.size()) &&
        std::all_of(symbols.begin(), symbols.end(), [&](int symbol) { return symbol > 0 && symbol < symbolKinds; });
    for (int line = 0; wellFormed && !asides.empty() && line < lines(); ++line) {
        if (std::find(asides.begin() + firstUnit(line), asides.begin() + lineEnds[line], 0) == asides.begin() + lineEnds[line]) {
            return false;
        }
    }
    return wellFormed;
}

bool alignLines(
    const FrameScores& scores,
    const Lyrics& lyrics,
    int firstLine,
    int endLine,
    int firstFrame,
    int endFrame,
    std::vector<Span>& spans
) {
    const StateChain chain = buildChain(lyrics, firstLine, endLine, scores.symbols);
    const int states = chain.size();
    const int frames = endFrame - firstFrame;
    if (frames <= 0 || states < 3 || Backtrack::bytesFor(frames, states) > kMaxBacktrackBytes) {
        return false;
    }

    // 前面垫两格负无穷，往回看一个或两个状态时不用判断边界
    std::vector<float> bufferA(states + 2, kImpossible);
    std::vector<float> bufferB(states + 2, kImpossible);
    float* previous = bufferA.data() + 2;
    float* current = bufferB.data() + 2;
    std::vector<float> emission(states);
    std::vector<float> row(scores.symbols + 1);
    std::vector<uint8_t> steps((static_cast<std::size_t>(states) + 3) / 4 * 4, 0);
    Backtrack backtrack(frames, states);

    for (int t = 0; t < frames; ++t) {
        const float* frame = scores.at(firstFrame + t);
        // 每帧减去同一个数不影响路径，累加值保持很小，单精度就够
        const float best = *std::max_element(frame, frame + scores.symbols);
        for (int symbol = 0; symbol < scores.symbols; ++symbol) {
            row[symbol] = frame[symbol] - best;
        }
        row[scores.symbols] = -kForeignVoiceCost;
        for (int s = 0; s < states; ++s) {
            emission[s] = row[chain.column[s]];
        }
        if (t == 0) {
            std::copy(emission.begin(), emission.begin() + 3, previous);
            continue;
        }
        advance(previous, emission.data(), chain.skipCost.data(), current, steps.data(), states);
        for (const auto& way : chain.detours) {
            const float score = previous[way.from] - kSkippedAsideCost + emission[way.to];
            if (score > current[way.to]) {
                current[way.to] = score;
                steps[way.to] = kDetour;
            }
        }
        backtrack.store(t, steps);
        std::swap(previous, current);
    }

    // 最后一个符号、它后面的空白、歌词以外的人声，都可以是结尾
    int state = static_cast<int>(std::max_element(previous + states - 3, previous + states) - previous);
    if (!std::isfinite(previous[state])) {
        return false;
    }
    for (int unit = lyrics.firstUnit(firstLine); unit < lyrics.lineEnds[endLine - 1]; ++unit) {
        spans[unit] = Span{};
    }
    float heard = kLowestLogProbability;
    for (int t = frames - 1; t >= 0; --t) {
        int back = t > 0 ? backtrack.step(t, state) : 0;
        if (back == kDetour) {
            back = state - chain.detourInto(state);
        }
        if (const int unit = chain.unit[state]; unit >= 0) {
            Span& span = spans[unit];
            span.first = firstFrame + t;
            span.last = std::max(span.last, firstFrame + t);
            heard = std::max(heard, scores.at(firstFrame + t)[chain.column[state]]);
            if (back > 0 || t == 0) {
                span.evidence += heard;
                heard = kLowestLogProbability;
            }
        }
        state -= back;
    }
    return true;
}

float lineConfidence(const Lyrics& lyrics, int line, const std::vector<Span>& spans) {
    float sum = 0.0f;
    int count = 0;
    for (int unit = lyrics.firstUnit(line); unit < lyrics.lineEnds[line]; ++unit) {
        if (lyrics.aside(unit)) {
            continue;
        }
        if (spans[unit].first < 0) {
            return 0.0f;
        }
        sum += spans[unit].evidence;
        count += lyrics.unitEnds[unit] - lyrics.firstSymbol(unit);
    }
    return count == 0 ? 0.0f : std::exp(sum / static_cast<float>(count));
}

} // namespace neri::lyricalign
