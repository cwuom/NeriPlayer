#include "lyricalign/neri_lyricalign_words.h"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <numeric>

namespace neri::lyricalign {
namespace {

/** 一行可能比原来放的早开始、晚结束这么多帧，但是不越过前后两行 */
constexpr int kLeadFrames = 10;
constexpr int kTailFrames = 25;
/** 在前后各这么多帧的范围里比谁的把握最集中 */
constexpr int kReachFrames = 10;
/** 帧数乘状态数的上限。正常的一行不到十分之一，超过的保持原样 */
constexpr std::size_t kMaxCells = std::size_t{1} << 19;

/** 一行在 [first, last] 里唱 */
struct LinePlace {
    int line;
    int first;
    int last;
};

std::vector<LinePlace> sungPlaces(const Lyrics& lyrics, const std::vector<Span>& spans) {
    std::vector<LinePlace> places;
    for (int line = 0; line < lyrics.lines(); ++line) {
        LinePlace place{line, -1, -1};
        for (int unit = lyrics.firstUnit(line); unit < lyrics.lineEnds[line]; ++unit) {
            if (spans[unit].first >= 0) {
                place.first = place.first < 0 ? spans[unit].first : place.first;
                place.last = spans[unit].last;
            }
        }
        if (place.first >= 0) {
            places.push_back(place);
        }
    }
    return places;
}

/** 一行的状态链：歌词里没有的人声、空白、符号、空白、符号……空白、歌词里没有的人声 */
struct LineChain {
    /** 取哪个符号的概率，-1 是歌词里没有的人声 */
    std::vector<int> column;
    /** 可以省略前一个状态时是 1，否则是 0 */
    std::vector<double> skip;
    /** 唱了的字，和它的第一个符号是第几个状态 */
    std::vector<int> unit;
    std::vector<int> onset;

    LineChain(const Lyrics& lyrics, int line, const std::vector<Span>& spans) {
        add(-1, false);
        int previous = -1;
        for (int i = lyrics.firstUnit(line); i < lyrics.lineEnds[line]; ++i) {
            if (spans[i].first < 0) {
                continue;
            }
            unit.push_back(i);
            onset.push_back(static_cast<int>(column.size()) + 1);
            for (int k = lyrics.firstSymbol(i); k < lyrics.unitEnds[i]; ++k) {
                add(0, false);
                // 相邻两个符号相同时，中间必须有空白才分得开
                add(lyrics.symbols[k], lyrics.symbols[k] != previous);
                previous = lyrics.symbols[k];
            }
        }
        add(0, false);
        add(-1, true);
    }

    int size() const { return static_cast<int>(column.size()); }

private:
    void add(int source, bool previousOptional) {
        column.push_back(source);
        skip.push_back(previousOptional ? 1.0 : 0.0);
    }
};

/** 所有唱法的概率之和。每一帧都除以这一帧的总和，不会越乘越小；除数留着，前后两遍才能合起来 */
class Likelihoods {
public:
    /** hint 是这一行大概从哪里开始，没有就传空 */
    Likelihoods(const FrameScores& scores, const LineChain& chain, const LineHint* hint, int firstFrame, int frames)
        : chain_(chain), frames_(frames), states_(chain.size()),
          emission_(cells()), forward_(cells()), total_(frames), punctuality_(frames, 1.0) {
        for (int frame = 0; frame < frames_; ++frame) {
            if (hint != nullptr) {
                punctuality_[frame] = std::exp(-static_cast<double>(hint->cost(firstFrame + frame)));
            }
            const uint16_t* row = scores.row(firstFrame + frame);
            const int best = *std::min_element(row, row + scores.symbols);
            for (int state = 0; state < states_; ++state) {
                const int column = chain_.column[state];
                const float cost = column < 0 ? kForeignVoiceCost : kScoreStep * static_cast<float>(row[column] - best);
                emission_[at(frame, state)] = std::exp(-static_cast<double>(cost));
            }
        }
    }

    /** 每个字从每一帧开始的概率，按字排；一种唱法都走不通时是空的 */
    std::vector<std::vector<double>> onsets() {
        if (!runForward()) {
            return {};
        }
        std::vector<std::vector<double>> result(chain_.onset.size(), std::vector<double>(frames_));
        std::vector<double> backward(states_ + 2, 0.0);
        std::vector<double> next(states_ + 2, 0.0);
        std::fill(backward.begin() + states_ - 3, backward.begin() + states_, 1.0);
        for (int frame = frames_ - 1; frame >= 0; --frame) {
            double all = 0.0;
            for (int state = 0; state < states_; ++state) {
                all += forward_[at(frame, state)] * backward[state];
            }
            all *= total_[frame];
            if (!(all > 0.0)) {
                return {};
            }
            for (std::size_t i = 0; i < result.size(); ++i) {
                const int state = chain_.onset[i];
                result[i][frame] = entering(frame, state) * emission_[at(frame, state)] * backward[state] / all;
            }
            stepBack(frame, backward, next);
            std::swap(backward, next);
        }
        return result;
    }

private:
    std::size_t cells() const { return static_cast<std::size_t>(frames_) * states_; }
    std::size_t at(int frame, int state) const { return static_cast<std::size_t>(frame) * states_ + state; }

    /** 走进 state 时打的折扣：一行开始得离歌词写的时间越远，越不像 */
    double discount(int frame, int state) const { return state == chain_.onset.front() ? punctuality_[frame] : 1.0; }

    /** 这一帧刚走到 state 的概率；开头三个状态可以是起点 */
    double entering(int frame, int state) const {
        if (frame == 0) {
            return state < 3 ? discount(frame, state) : 0.0;
        }
        const double* previous = forward_.data() + at(frame - 1, 0);
        const double arriving = (state > 0 ? previous[state - 1] : 0.0) + (state > 1 ? chain_.skip[state] * previous[state - 2] : 0.0);
        return arriving * discount(frame, state);
    }

    bool runForward() {
        for (int frame = 0; frame < frames_; ++frame) {
            double* current = forward_.data() + at(frame, 0);
            double sum = 0.0;
            for (int state = 0; state < states_; ++state) {
                const double staying = frame > 0 ? forward_[at(frame - 1, state)] : 0.0;
                current[state] = (staying + entering(frame, state)) * emission_[at(frame, state)];
                sum += current[state];
            }
            if (!(sum > 0.0)) {
                return false;
            }
            std::transform(current, current + states_, current, [sum](double value) { return value / sum; });
            total_[frame] = sum;
        }
        return true;
    }

    /** 从 frame 退到前一帧；backward 末尾垫了两格零 */
    void stepBack(int frame, const std::vector<double>& backward, std::vector<double>& previous) const {
        const double* emission = emission_.data() + at(frame, 0);
        double largest = 0.0;
        for (int state = 0; state < states_; ++state) {
            double sum = emission[state] * backward[state];
            if (state + 1 < states_) {
                sum += discount(frame, state + 1) * emission[state + 1] * backward[state + 1];
            }
            if (state + 2 < states_) {
                sum += discount(frame, state + 2) * chain_.skip[state + 2] * emission[state + 2] * backward[state + 2];
            }
            previous[state] = sum;
            largest = std::max(largest, sum);
        }
        if (largest > 0.0) {
            std::transform(previous.begin(), previous.end(), previous.begin(), [largest](double value) { return value / largest; });
        }
    }

    const LineChain& chain_;
    int frames_;
    int states_;
    std::vector<double> emission_;
    std::vector<double> forward_;
    std::vector<double> total_;
    std::vector<double> punctuality_;
};

/** 先找把握最集中的一小段，再取这一段的中位，不会贴着边 */
int likeliestFrame(const std::vector<double>& chance) {
    const int frames = static_cast<int>(chance.size());
    std::vector<double> before(frames + 1, 0.0);
    std::partial_sum(chance.begin(), chance.end(), before.begin() + 1);
    const auto from = [](int center) { return std::max(center - kReachFrames, 0); };
    const auto to = [frames](int center) { return std::min(center + kReachFrames + 1, frames); };
    int best = 0;
    for (int center = 1; center < frames; ++center) {
        if (before[to(center)] - before[from(center)] > before[to(best)] - before[from(best)]) {
            best = center;
        }
    }
    const double middle = (before[from(best)] + before[to(best)]) / 2;
    const auto found = std::lower_bound(before.begin() + from(best) + 1, before.begin() + to(best), middle);
    return static_cast<int>(found - before.begin()) - 1;
}

/** 一行里的字一个接一个，至少差一帧，都在 [0, frames) 里 */
void spreadOut(std::vector<int>& starts, int frames) {
    for (std::size_t i = 1; i < starts.size(); ++i) {
        starts[i] = std::max(starts[i], starts[i - 1] + 1);
    }
    int limit = frames - 1;
    for (auto start = starts.rbegin(); start != starts.rend(); ++start) {
        *start = std::min(*start, limit);
        limit = *start - 1;
    }
}

} // namespace

void settleWords(const FrameScores& scores, const Lyrics& lyrics, const std::vector<LineHint>& hints, std::vector<Span>& spans) {
    const std::vector<LinePlace> places = sungPlaces(lyrics, spans);
    int taken = 0;
    for (std::size_t i = 0; i < places.size(); ++i) {
        const LinePlace& place = places[i];
        // 前一行放到了后面时，拿它挡不住这一行
        const int previousEnd = i > 0 ? std::max(places[i - 1].last + 1, taken) : 0;
        const int begin = std::max(place.first - kLeadFrames, std::min(previousEnd, place.first));
        int end = std::min(place.last + 1 + kTailFrames, scores.frames);
        if (i + 1 < places.size() && places[i + 1].first > place.last) {
            end = std::min(end, places[i + 1].first);
        }
        const LineChain chain(lyrics, place.line, spans);
        taken = 0;
        if (static_cast<std::size_t>(end - begin) * chain.size() > kMaxCells) {
            continue;
        }
        const LineHint* hint = hints.empty() ? nullptr : &hints[place.line];
        const auto chances = Likelihoods(scores, chain, hint, begin, end - begin).onsets();
        if (chances.empty()) {
            continue;
        }
        std::vector<int> starts(chances.size());
        std::transform(chances.begin(), chances.end(), starts.begin(), likeliestFrame);
        spreadOut(starts, end - begin);
        for (std::size_t k = 0; k < starts.size(); ++k) {
            Span& span = spans[chain.unit[k]];
            span.first = begin + starts[k];
            span.last = std::max(span.last, span.first);
        }
        taken = begin + starts.back() + 1;
    }
}

} // namespace neri::lyricalign
