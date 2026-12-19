#include "lyricalign/neri_lyricalign_ctc.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <limits>
#include <utility>

namespace neri::lyricalign {
namespace {

constexpr float kImpossible = -std::numeric_limits<float>::infinity();
/** 歌词里没有的人声，每帧比最像的那个符号低多少；太小会抢走歌词，太大时和声会把歌词拖过去 */
constexpr float kForeignVoiceCost = 1.0f;
/** 跳过一组垫词的代价；不要代价时，唱得轻的垫词也会被跳过 */
constexpr float kSkippedAsideCost = 16.0f;
/** 整行跳过的代价，加上每个符号一份。太小时，唱得含糊的行会被跳过；太大时，音频里没有的行会挤进别的行里 */
constexpr float kMissingLineCost = 30.0f;
constexpr float kMissingSymbolCost = 4.0f;
/** 一行唱到一半，前后这么多帧里都听不到人唱时，再停下去每帧扣一点：一句歌词很少跨过间奏。长音也听不出符号，所以扣得很轻 */
constexpr int kPauseFrames = 35;
constexpr float kPauseFrameCost = 0.1f;
/** 空白的概率比这低，就算听到了人唱 */
constexpr float kHeardBlank = 0.5f;
/** 行首离歌词写的时间在这么多帧以内不扣分，再远每帧扣一点，扣到上限为止 */
constexpr int kHintSlackFrames = 15;
constexpr float kHintFrameCost = 0.5f;
constexpr float kMaxHintCost = 10.0f;
/** 回溯表最多占这么多，装得下普通的一首歌；更长的从后往前一段一段重算 */
constexpr std::size_t kMaxBacktrackBytes = 12u * 1024 * 1024;
/** 状态数乘帧数的上限，再大就要算好几秒。正常的歌用不到十分之一 */
constexpr std::size_t kMaxCells = std::size_t{1} << 30;

/**
 * 把要对齐的几行展开成一条状态链：符号之间隔着空白，每行前后各有一个"歌词里没有的人声"
 * 每一帧可以停在原状态、走到下一个，或者跳过一个可以省略的状态
 */
struct StateChain {
    /** 取这一帧的哪个概率，等于 symbols 时是歌词里没有的人声，再加一是一行中间的停顿 */
    std::vector<int> column;
    std::vector<int> unit;
    /** 可以省略前一个状态时是 0，否则是负无穷 */
    std::vector<float> skipCost;
    /** 有行时间可以参考时，每一行的第一个符号 */
    struct Entrance {
        int state;
        LineHint hint;

        float cost(int frame) const {
            const int beyond = std::max(hint.distance(frame) - kHintSlackFrames, 0);
            return std::min(kHintFrameCost * static_cast<float>(beyond), kMaxHintCost);
        }
    };
    std::vector<Entrance> entrances;
    /** 越过一整组垫词或者一整行的近路。每个状态最多一条进来 */
    struct Detour {
        int from;
        int to;
        float cost;
        /** 一行从这里开始唱时，是 entrances 里的哪一个 */
        int entrance = -1;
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

StateChain buildChain(const Lyrics& lyrics, const LineRules& rules, int foreignVoice) {
    const int pause = foreignVoice + 1;
    StateChain chain;
    chain.add(foreignVoice, false, -1);
    // 落在刚加的空白和符号上
    const auto landAfterAsides = [&](int before) {
        const int blank = chain.size() - 2;
        chain.detours.push_back({before, blank, kSkippedAsideCost});
        if (chain.column[blank + 1] != chain.column[before]) {
            chain.detours.push_back({before, blank + 1, kSkippedAsideCost});
        }
    };
    for (int line = 0; line < lyrics.lines(); ++line) {
        int previous = -1;
        int beforeAsides = -1;
        const int beforeLine = chain.size() - 1;
        if (!rules.hints.empty()) {
            chain.entrances.push_back({beforeLine + 2, rules.hints[line]});
        }
        for (int unit = lyrics.firstUnit(line); unit < lyrics.lineEnds[line]; ++unit) {
            if (lyrics.aside(unit) && beforeAsides < 0) {
                beforeAsides = chain.size() - 1;
            }
            for (int i = lyrics.firstSymbol(unit); i < lyrics.unitEnds[unit]; ++i) {
                const int symbol = lyrics.symbols[i];
                // 一行还没开始时的空白不算停顿
                chain.add(previous < 0 ? 0 : pause, false, -1);
                // 相邻两个符号相同时，中间必须有空白才分得开
                chain.add(symbol, symbol != previous, unit);
                previous = symbol;
                if (beforeAsides >= 0 && !lyrics.aside(unit)) {
                    if (beforeAsides == beforeLine && !rules.hints.empty()) {
                        // 行首的垫词没唱，这一行就从这个符号开始。在垫词前的空白里等，进来时才知道离歌词写的时间多远
                        chain.detours.push_back({beforeLine + 1, chain.size() - 1, kSkippedAsideCost, line});
                    } else {
                        landAfterAsides(beforeAsides);
                    }
                    beforeAsides = -1;
                }
            }
        }
        chain.add(0, false, -1);
        if (beforeAsides >= 0) {
            chain.detours.push_back({beforeAsides, chain.size() - 1, kSkippedAsideCost});
        }
        chain.add(foreignVoice, true, -1);
        if (rules.mayBeMissing) {
            const float symbols = static_cast<float>(lyrics.symbolCount(line));
            chain.detours.push_back({beforeLine, chain.size() - 1, kMissingLineCost + kMissingSymbolCost * symbols});
        }
    }
    return chain;
}

/** 记在回溯表里：这一步走的是近路 */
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

    /** 上限以内放得下几帧，至少一帧 */
    static int framesThatFit(int states) {
        return static_cast<int>(std::max<std::size_t>(kMaxBacktrackBytes / ((static_cast<std::size_t>(states) + 3) / 4), 1));
    }

private:
    std::size_t stride_;
    std::vector<uint8_t> bits_;
};

/** 到这一格最好的来路：停着不动、走一格，或者跳过一格；entering 是从别的状态进来的代价 */
struct Arrival {
    float score;
    uint8_t step;
};

inline Arrival bestArrival(const float* previous, int state, float skipCost, float entering) {
    const float stay = previous[state];
    const float next = previous[state - 1] - entering;
    const float skip = previous[state - 2] + skipCost - entering;
    const float better = next > stay ? next : stay;
    return {skip > better ? skip : better, static_cast<uint8_t>(skip > better ? 2 : (next > stay ? 1 : 0))};
}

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
        const Arrival arrival = bestArrival(previous, s, skipCost[s], 0.0f);
        current[s] = arrival.score + emission[s];
        steps[s] = arrival.step;
    }
}

/** 每一帧是不是前后都听不到人唱 */
std::vector<uint8_t> quietFrames(const FrameScores& scores, int firstFrame, int frames) {
    const float limit = -std::log(kHeardBlank) / kScoreStep;
    std::vector<uint8_t> quiet(frames, 1);
    int clearedTo = 0;
    for (int t = 0; t < frames; ++t) {
        if (static_cast<float>(scores.row(firstFrame + t)[0]) > limit) {
            const int end = std::min(t + kPauseFrames + 1, frames);
            std::fill(quiet.begin() + std::max(clearedTo, t - kPauseFrames), quiet.begin() + end, 0);
            clearedTo = end;
        }
    }
    return quiet;
}

/** 从前往后逐帧算每个状态的最高得分，随时可以从存下来的某一帧重新开始 */
class Search {
public:
    Search(const FrameScores& scores, const StateChain& chain, int firstFrame, std::vector<uint8_t> quiet)
        : scores_(scores), chain_(chain), firstFrame_(firstFrame), states_(chain.size()),
          // 前面垫两格负无穷，往回看一个或两个状态时不用判断边界
          bufferA_(states_ + 2, kImpossible), bufferB_(states_ + 2, kImpossible),
          emission_(states_), row_(scores.symbols + 2), quiet_(std::move(quiet)), steps_((static_cast<std::size_t>(states_) + 3) / 4 * 4, 0) {}

    void start() {
        std::fill(bufferA_.begin(), bufferA_.end(), kImpossible);
        loadEmission(0);
        std::copy(emission_.begin(), emission_.begin() + 3, totals());
    }

    std::vector<float> save() { return {totals(), totals() + states_}; }

    void restore(const std::vector<float>& saved) { std::copy(saved.begin(), saved.end(), totals()); }

    /** 算第 frame 帧，返回每个状态从哪里来的 */
    const std::vector<uint8_t>& advanceTo(int frame) {
        loadEmission(frame);
        float* current = bufferB_.data() + 2;
        advance(totals(), emission_.data(), chain_.skipCost.data(), current, steps_.data(), states_);
        for (const auto& entrance : chain_.entrances) {
            const int s = entrance.state;
            const Arrival arrival = bestArrival(totals(), s, chain_.skipCost[s], entrance.cost(firstFrame_ + frame));
            current[s] = arrival.score + emission_[s];
            steps_[s] = arrival.step;
        }
        for (const auto& way : chain_.detours) {
            const float late = way.entrance < 0 ? 0.0f : chain_.entrances[way.entrance].cost(firstFrame_ + frame);
            const float score = totals()[way.from] - way.cost - late + emission_[way.to];
            if (score > current[way.to]) {
                current[way.to] = score;
                steps_[way.to] = kDetour;
            }
        }
        std::swap(bufferA_, bufferB_);
        return steps_;
    }

    /** 最后一个符号、它后面的空白、歌词以外的人声，都可以是结尾；走不到结尾时是 -1 */
    int finalState() {
        const float* end = totals() + states_;
        const float* best = std::max_element(end - 3, end);
        return std::isfinite(*best) ? static_cast<int>(best - totals()) : -1;
    }

private:
    float* totals() { return bufferA_.data() + 2; }

    void loadEmission(int frame) {
        const uint16_t* values = scores_.row(firstFrame_ + frame);
        // 每帧减去同一个数不影响路径，累加值保持很小，单精度就够
        const int best = *std::min_element(values, values + scores_.symbols);
        for (int symbol = 0; symbol < scores_.symbols; ++symbol) {
            row_[symbol] = kScoreStep * static_cast<float>(best - values[symbol]);
        }
        row_[scores_.symbols] = -kForeignVoiceCost;
        row_[scores_.symbols + 1] = row_[0] - (quiet_[frame] ? kPauseFrameCost : 0.0f);
        for (int state = 0; state < states_; ++state) {
            emission_[state] = row_[chain_.column[state]];
        }
    }

    const FrameScores& scores_;
    const StateChain& chain_;
    int firstFrame_;
    int states_;
    std::vector<float> bufferA_;
    std::vector<float> bufferB_;
    std::vector<float> emission_;
    std::vector<float> row_;
    std::vector<uint8_t> quiet_;
    std::vector<uint8_t> steps_;
};

/**
 * 整段里得分最高的路径，从最后一帧往前一步一步给出
 *
 * 回溯表只留一段。算到每一段开头时存下得分，往回走到更早的一段时从那里重算一遍
 */
class BestPath {
public:
    BestPath(const FrameScores& scores, const StateChain& chain, int firstFrame, int frames)
        : chain_(chain), search_(scores, chain, firstFrame, quietFrames(scores, firstFrame, frames)),
          blockFrames_(std::min(Backtrack::framesThatFit(chain.size()), frames)), backtrack_(blockFrames_, chain.size()) {
        search_.start();
        for (int frame = 1; frame < frames; ++frame) {
            if (frame % blockFrames_ == 0) {
                saved_.push_back(search_.save());
            }
            backtrack_.store(frame % blockFrames_, search_.advanceTo(frame));
        }
        state = search_.finalState();
        blockStart_ = (frames - 1) / blockFrames_ * blockFrames_;
    }

    /** 现在这一帧的状态；一条路都走不通时是 -1 */
    int state = -1;

    /** 从第 frame 帧退到前一帧，返回退了几个状态 */
    int stepBack(int frame) {
        if (frame < blockStart_) {
            replay(blockStart_ - blockFrames_);
        }
        int back = backtrack_.step(frame - blockStart_, state);
        if (back == kDetour) {
            back = state - chain_.detourInto(state);
        }
        state -= back;
        return back;
    }

private:
    void replay(int start) {
        if (start == 0) {
            search_.start();
        } else {
            search_.restore(saved_[static_cast<std::size_t>(start / blockFrames_ - 1)]);
        }
        for (int frame = std::max(start, 1); frame < start + blockFrames_; ++frame) {
            backtrack_.store(frame - start, search_.advanceTo(frame));
        }
        blockStart_ = start;
    }

    const StateChain& chain_;
    Search search_;
    int blockFrames_;
    Backtrack backtrack_;
    /** 第二段起，每一段开头之前那一帧的得分 */
    std::vector<std::vector<float>> saved_;
    int blockStart_ = 0;
};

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
    int firstFrame,
    int endFrame,
    const LineRules& rules,
    std::vector<Span>& spans
) {
    const StateChain chain = buildChain(lyrics, rules, scores.symbols);
    const int frames = endFrame - firstFrame;
    if (frames <= 0 || chain.size() < 3 || static_cast<std::size_t>(frames) * chain.size() > kMaxCells) {
        return false;
    }
    BestPath path(scores, chain, firstFrame, frames);
    if (path.state < 0) {
        return false;
    }
    spans.assign(lyrics.units(), Span{});
    float heard = kLowestLogProbability;
    for (int t = frames - 1; t >= 0; --t) {
        const int state = path.state;
        const int back = t > 0 ? path.stepBack(t) : 0;
        if (const int unit = chain.unit[state]; unit >= 0) {
            Span& span = spans[unit];
            span.first = firstFrame + t;
            span.last = std::max(span.last, firstFrame + t);
            heard = std::max(heard, scores.at(firstFrame + t, chain.column[state]));
            if (back > 0 || t == 0) {
                span.evidence += heard;
                heard = kLowestLogProbability;
            }
        }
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
