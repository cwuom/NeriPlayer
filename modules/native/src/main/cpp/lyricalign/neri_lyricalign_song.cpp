#include "lyricalign/neri_lyricalign_song.h"
#include "lyricalign/neri_lyricalign_words.h"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdlib>
#include <functional>

namespace neri::lyricalign {
namespace {

constexpr int kFrameMs = 1000 / kScoreFramesPerSecond;

/** 达到这个可信度的行直接采用；开发集上这样的行没有一行放错位置 */
constexpr float kTrusted = 0.08f;
/** 连续几行分数偏低但不太差，前后又都可信时，位置也不会错 */
constexpr float kPlausible = 0.03f;
constexpr int kMaxPlausibleRun = 3;

/**
 * 口齿不清的歌，放对的行分数也普遍低，所以再和这首歌自己的水平比一次。
 * 放错的行多半被前后两行夹紧，或者快慢和别的行差很多
 */
struct MumbledLimits {
    /** 可信度至少是这首歌中位数的几倍 */
    float share;
    /** 快慢和这首歌平常的快慢比，要在这两个倍数之间 */
    float minPace;
    float maxPace;
};

/** 歌词没有行时间时，没通过的行也显示在对齐到的位置上，只是不逐字亮；放宽一点，不会让放错的行错得更多 */
constexpr MumbledLimits kWithoutLineTimes{0.4f, 0.55f, 2.4f};
/** 歌词有行时间却看不出偏移时，没通过的行退回歌词写的时间，所以要更有把握才换掉它 */
constexpr MumbledLimits kAgainstLineTimes{0.6f, 0.65f, 2.0f};
constexpr float kMinMumbled = 0.02f;
constexpr int kTouchingFrames = kScoreFramesPerSecond / 10;

/** 同意同一个偏移的行要挤在这么宽的范围里。随便两首歌凑不出四成的行，所以不用先挑可信的行 */
constexpr int kOffsetSpreadMs = 500;
constexpr int kMinOffsetVotes = 5;
constexpr double kMinOffsetShare = 0.4;

/** 音频剪掉过一段时，前后两部分的偏移不一样；要差这么多，并且能多解释这么些行，才当作剪过 */
constexpr int kMinJumpMs = 2000;
constexpr int kMinJumpVotes = 4;
constexpr double kMinJumpGain = 1.15;

/** 唱的时间和歌词写的只差这么几帧，两边互相印证，可信度不用太高 */
constexpr int kCorroboratedFrames = 2 * kScoreFramesPerSecond / 5;
constexpr float kCorroborated = 0.015f;
/** 两个模型也都放在那里时，等于多了两份旁证 */
constexpr float kCorroboratedByAll = 0.005f;

/** 真歌词至少比倒放的歌词像这么多倍，才算是这首歌的 */
constexpr double kSongEvidence = 1.35;

/** 两个模型把一行的开头放在相差这么多以内，才算说的是同一个地方 */
constexpr int kAgreedFrames = kScoreFramesPerSecond;

/** 一行的第一个字开始后隔这么久才有第二个字，多半是把前奏里的声音错当成了它 */
constexpr int kDetachedFrames = 2 * kScoreFramesPerSecond;
/** 第一个字挪到第二个字跟前时，在这么长的一段里找；挪过去不能差得太多 */
constexpr int kOpeningFrames = 7 * kScoreFramesPerSecond / 10;
constexpr float kOpeningPreference = 0.2f;
constexpr float kMinOpeningConfidence = 0.005f;

/** 模型不给有没有人唱时，尾音拖长的那一段只能猜，最后一个符号之后再亮这么久 */
constexpr int kReleaseMs = 300;

/** 没人唱比有人唱的把握一共多出这么多，这个字就唱完了，后面的声音是别的 */
constexpr float kQuiet = 20.0f;
/** 离下一个字这么近的空隙看不出来，直接连上 */
constexpr int kSeamlessFrames = kScoreFramesPerSecond / 10;

struct Draft {
    std::vector<Span> spans;
    std::vector<float> confidence;
};

/** 这一行唱出来的第一个字；音频里没有这一行时是 -1 */
int firstFrame(const Lyrics& lyrics, const Draft& draft, int line) {
    const auto spans = draft.spans.begin();
    const auto end = spans + lyrics.lineEnds[line];
    const auto sung = std::find_if(spans + lyrics.firstUnit(line), end, [](const Span& span) { return span.first >= 0; });
    return sung == end ? -1 : sung->first;
}

std::vector<uint8_t> trustedLines(const std::vector<float>& confidence) {
    const int count = static_cast<int>(confidence.size());
    std::vector<uint8_t> trusted(count);
    for (int i = 0; i < count; ++i) {
        trusted[i] = confidence[i] >= kTrusted;
    }
    for (int i = 0; i < count;) {
        int end = i;
        bool plausible = true;
        while (end < count && confidence[end] < kTrusted) {
            plausible = plausible && confidence[end] >= kPlausible;
            ++end;
        }
        if (plausible && i > 0 && end < count && end - i <= kMaxPlausibleRun) {
            std::fill(trusted.begin() + i, trusted.begin() + end, 1);
        }
        i = std::max(end, i + 1);
    }
    return trusted;
}

float median(std::vector<float> values) {
    const auto middle = values.begin() + static_cast<std::ptrdiff_t>(values.size() / 2);
    std::nth_element(values.begin(), middle, values.end());
    return *middle;
}

/** 一行唱的第一帧、最后一帧，和平均每个符号几帧 */
struct LineShape {
    int line;
    int first;
    int last;
    float pace;
};

/** 音频里有的那些行 */
std::vector<LineShape> sungLines(const Lyrics& lyrics, const Draft& draft) {
    std::vector<LineShape> sung;
    for (int line = 0; line < lyrics.lines(); ++line) {
        const int first = firstFrame(lyrics, draft, line);
        if (first < 0) {
            continue;
        }
        int last = first;
        for (int unit = lyrics.firstUnit(line); unit < lyrics.lineEnds[line]; ++unit) {
            last = std::max(last, draft.spans[unit].last);
        }
        sung.push_back({line, first, last, static_cast<float>(last - first + 1) / static_cast<float>(lyrics.symbolCount(line))});
    }
    return sung;
}

/** 没有行时间可以核对时，把分数不高但是放得合理的行也算可信 */
void trustMumbledLines(const Lyrics& lyrics, const Draft& draft, const MumbledLimits& limits, std::vector<uint8_t>& trusted) {
    const std::vector<LineShape> sung = sungLines(lyrics, draft);
    const float usual = median(draft.confidence);
    const float enough = std::max(kMinMumbled, limits.share * usual);
    std::vector<float> paces;
    for (const LineShape& shape : sung) {
        if (draft.confidence[shape.line] >= usual) {
            paces.push_back(shape.pace);
        }
    }
    if (paces.empty()) {
        return;
    }
    const float pace = median(paces);
    const auto touches = [&](std::size_t i) {
        return i > 0 && i < sung.size() && sung[i].first - sung[i - 1].last <= kTouchingFrames;
    };
    for (std::size_t i = 0; i < sung.size(); ++i) {
        const bool steady = sung[i].pace >= limits.minPace * pace && sung[i].pace <= limits.maxPace * pace;
        const bool squeezed = touches(i) && touches(i + 1);
        if (draft.confidence[sung[i].line] >= enough && steady && !squeezed) {
            trusted[sung[i].line] = 1;
        }
    }
}

/** 行首的字离后面太远时，试着把它挪回第二个字跟前 */
void attachOpening(const FrameScores& scores, const Lyrics& lyrics, int line, std::vector<Span>& spans) {
    const int unit = lyrics.firstUnit(line);
    if (unit + 1 >= lyrics.lineEnds[line] || spans[unit].first < 0 ||
        spans[unit + 1].first - spans[unit].first < kDetachedFrames) {
        return;
    }
    const auto symbols = lyrics.symbols.begin();
    const std::vector<int> opening(symbols + lyrics.firstSymbol(unit), symbols + lyrics.unitEnds[unit]);
    const int count = static_cast<int>(opening.size());
    const Lyrics alone{opening, {count}, {1}, {}};
    const int end = spans[unit + 1].first;
    std::vector<Span> moved(1);
    if (!alignLines(scores, alone, std::max(end - kOpeningFrames, 0), end, {}, moved)) {
        return;
    }
    const float there = lineConfidence(alone, 0, moved);
    if (there >= kMinOpeningConfidence && there >= kOpeningPreference * lineConfidence(alone, 0, {spans[unit]})) {
        spans[unit] = moved[0];
    }
}

/** 把整首一次对齐 */
Draft alignSong(const FrameScores& scores, const Lyrics& lyrics, const LineRules& rules) {
    Draft draft{std::vector<Span>(lyrics.units()), std::vector<float>(lyrics.lines(), 0.0f)};
    if (alignLines(scores, lyrics, 0, scores.frames, rules, draft.spans)) {
        for (int line = 0; line < lyrics.lines(); ++line) {
            attachOpening(scores, lyrics, line, draft.spans);
            draft.confidence[line] = lineConfidence(lyrics, line, draft.spans);
        }
    }
    return draft;
}

/** 歌词里的每个符号，在它那个字的范围里最响的一下有多像；取平均，不管先后次序 */
double resemblance(const FrameScores& scores, const Lyrics& lyrics, const std::vector<Span>& spans) {
    double sum = 0.0;
    int count = 0;
    for (int unit = 0; unit < lyrics.units(); ++unit) {
        for (int i = lyrics.firstSymbol(unit); i < lyrics.unitEnds[unit] && !lyrics.aside(unit); ++i, ++count) {
            float best = kLowestLogProbability;
            for (int frame = std::max(spans[unit].first, 0); frame <= spans[unit].last; ++frame) {
                best = std::max(best, scores.at(frame, lyrics.symbols[i]));
            }
            sum += best;
        }
    }
    return sum / count;
}

Lyrics reversed(const Lyrics& lyrics) {
    const auto flip = [](const std::vector<int>& ends) {
        std::vector<int> flipped;
        for (std::size_t i = ends.size() - 1; i > 0; --i) {
            flipped.push_back(ends.back() - ends[i - 1]);
        }
        flipped.push_back(ends.back());
        return flipped;
    };
    return {
        {lyrics.symbols.rbegin(), lyrics.symbols.rend()},
        flip(lyrics.unitEnds),
        flip(lyrics.lineEnds),
        {lyrics.asides.rbegin(), lyrics.asides.rend()}
    };
}

/**
 * 这份歌词是不是这首歌的
 *
 * 可信度的高低因歌手和录音差很多，单看它分不清"歌词不对"和"这首歌难认"。把同一份歌词倒过来再对齐一次，
 * 音一样多、一样长，却肯定不是唱的内容；真歌词要明显比它更像
 */
bool belongsToSong(const FrameScores& scores, const Lyrics& lyrics) {
    // 两边都不许跳过整行：倒放的歌词要是能挑着留下几行，也会显得很像
    const Lyrics backwards = reversed(lyrics);
    const double evidence = resemblance(scores, lyrics, alignSong(scores, lyrics, {}).spans) -
        resemblance(scores, backwards, alignSong(scores, backwards, {}).spans);
    return evidence >= std::log(kSongEvidence);
}

struct OffsetVote {
    int offsetMs = 0;
    int votes = 0;

    bool convincing(int lines) const { return votes >= std::max<double>(kMinOffsetVotes, kMinOffsetShare * lines); }
};

/** 一行唱的时间减去歌词写的时间 */
struct LineShift {
    int line;
    int ms;
};

/** 在 [firstLine, endLine) 里找最密集的一段，取中位数 */
OffsetVote densest(const std::vector<LineShift>& shifts, int firstLine, int endLine) {
    std::vector<int> sorted;
    for (const LineShift& shift : shifts) {
        if (shift.line >= firstLine && shift.line < endLine) {
            sorted.push_back(shift.ms);
        }
    }
    std::sort(sorted.begin(), sorted.end());
    std::size_t bestStart = 0;
    std::size_t bestCount = 0;
    for (std::size_t start = 0, end = 0; start < sorted.size(); ++start) {
        while (end < sorted.size() && sorted[end] - sorted[start] <= kOffsetSpreadMs) {
            ++end;
        }
        if (end - start > bestCount) {
            bestCount = end - start;
            bestStart = start;
        }
    }
    return {bestCount == 0 ? 0 : sorted[bestStart + bestCount / 2], static_cast<int>(bestCount)};
}

/** 歌词时间加多少才是唱的时间。音频剪掉过一段时，断开处前后不一样 */
struct SongOffset {
    int beforeMs;
    int afterMs;
    /** 大多数行用的那个 */
    int mainMs;
};

/**
 * 每一行 (唱的时间 - 歌词时间) 投票选出整体偏移，看不出规律时是空的
 * 音频比歌词少一段时，一个偏移只对得上一半，再找一处断开的地方，前后各用一个
 */
std::optional<SongOffset> voteOffset(const Lyrics& lyrics, const Draft& draft, const std::vector<int>& lineStartMs) {
    const int lines = lyrics.lines();
    std::vector<LineShift> shifts;
    for (const LineShape& shape : sungLines(lyrics, draft)) {
        shifts.push_back({shape.line, shape.first * kFrameMs - lineStartMs[shape.line]});
    }
    const OffsetVote whole = densest(shifts, 0, lines);
    const int needed = std::max(whole.votes + kMinJumpVotes, static_cast<int>(std::ceil(kMinJumpGain * whole.votes)));
    int bestVotes = needed - 1;
    std::optional<SongOffset> offset;
    if (whole.convincing(lines)) {
        offset = {whole.offsetMs, whole.offsetMs, whole.offsetMs};
    }
    // 一个偏移已经对上几乎所有行时，分成两段也多不出这么多
    const int lastCut = needed <= lines ? lines - kMinOffsetVotes : 0;
    for (int cut = kMinOffsetVotes; cut <= lastCut; ++cut) {
        const OffsetVote before = densest(shifts, 0, cut);
        const OffsetVote after = densest(shifts, cut, lines);
        const bool jumped = before.convincing(cut) && after.convincing(lines - cut) &&
            std::abs(before.offsetMs - after.offsetMs) >= kMinJumpMs;
        if (jumped && before.votes + after.votes > bestVotes) {
            bestVotes = before.votes + after.votes;
            offset = {before.offsetMs, after.offsetMs, (before.votes >= after.votes ? before : after).offsetMs};
        }
    }
    return offset;
}

/**
 * 修正过的行时间当作提示。断开处附近的行说不准在哪一边，歌词写的时间本来就可能错，
 * 所以每一行都给前后两个时间，由声音决定
 */
std::vector<LineHint> hintsFrom(const std::vector<int>& lineStartMs, const SongOffset& offset) {
    std::vector<LineHint> hints;
    for (const int start : lineStartMs) {
        hints.push_back({(start + offset.beforeMs) / kFrameMs, (start + offset.afterMs) / kFrameMs});
    }
    return hints;
}

/**
 * 拿歌词写的时间来核对：对得上的行，唱得含糊一点也可信；对不上等于说歌词写错了，要每个模型都这么说
 * agreed 是每一行各个模型是不是都放在了 draft 那里，只有一个模型时是空的
 */
void checkAgainstLineTimes(
    const Lyrics& lyrics,
    const Draft& draft,
    const std::vector<LineHint>& hints,
    const std::vector<uint8_t>& agreed,
    std::vector<uint8_t>& trusted
) {
    for (const LineShape& shape : sungLines(lyrics, draft)) {
        const bool corroborated = hints[shape.line].distance(shape.first) <= kCorroboratedFrames;
        const bool disputed = !agreed.empty() && !agreed[shape.line];
        const float enough = agreed.empty() || disputed ? kCorroborated : kCorroboratedByAll;
        if (corroborated && draft.confidence[shape.line] >= enough) {
            trusted[shape.line] = 1;
        } else if (!corroborated && disputed) {
            trusted[shape.line] = 0;
        }
    }
}

/** 可信的行必须一行接一行往后走；次序反了说明有行放错了，这一行比和它冲突的每一行都可信才留下，否则去掉它 */
void dropMisordered(const Lyrics& lyrics, const Draft& draft, std::vector<uint8_t>& trusted) {
    std::vector<int> kept;
    for (int line = 0; line < lyrics.lines(); ++line) {
        if (!trusted[line]) {
            continue;
        }
        const int start = firstFrame(lyrics, draft, line);
        const auto conflicts = std::find_if(kept.begin(), kept.end(), [&](int other) {
            return firstFrame(lyrics, draft, other) > start;
        });
        const bool convincing = std::all_of(conflicts, kept.end(), [&](int other) {
            return draft.confidence[other] <= draft.confidence[line];
        });
        if (!convincing) {
            trusted[line] = 0;
            continue;
        }
        std::for_each(conflicts, kept.end(), [&](int other) { trusted[other] = 0; });
        kept.erase(conflicts, kept.end());
        kept.push_back(line);
    }
}

/** 这一行第一个正词开始的地方；垫词不一定唱了，两个模型会有分歧 */
int openingFrame(const Lyrics& lyrics, const Draft& draft, int line) {
    int unit = lyrics.firstUnit(line);
    while (lyrics.aside(unit)) {
        ++unit;
    }
    return draft.spans[unit].first;
}

/** 每个模型自己放一遍，都把这一行放在 draft 那里的才是 1；哪一个放到了别处，或者说音频里没有，就是 0。没有模型可问时是空的 */
std::vector<uint8_t> agreedLines(
    const std::vector<const FrameScores*>& listeners,
    const Lyrics& lyrics,
    const LineRules& rules,
    const Draft& draft
) {
    std::vector<uint8_t> agreed(listeners.empty() ? 0 : lyrics.lines(), 1);
    for (const FrameScores* alone : listeners) {
        const Draft other = alignSong(*alone, lyrics, rules);
        for (int line = 0; line < lyrics.lines(); ++line) {
            const int there = openingFrame(lyrics, other, line);
            if (there < 0 || std::abs(openingFrame(lyrics, draft, line) - there) > kAgreedFrames) {
                agreed[line] = 0;
            }
        }
    }
    return agreed;
}

/** 歌词没有行时间，或者看不出它和声音差多少时，哪些行可信 */
std::vector<uint8_t> trustedByVoice(const FrameScores& scores, const Lyrics& lyrics, const Draft& draft, const MumbledLimits& limits) {
    if (!belongsToSong(scores, lyrics)) {
        return std::vector<uint8_t>(lyrics.lines(), 0);
    }
    std::vector<uint8_t> trusted = trustedLines(draft.confidence);
    trustMumbledLines(lyrics, draft, limits, trusted);
    return trusted;
}

/** 两份概率的平均，存的还是对数 */
std::vector<uint16_t> averagedScores(const FrameScores& first, const FrameScores& second) {
    // 平均值比大的那个低多少，只和两边差多少有关；差得再多也只低到一半
    constexpr int kFarApart = static_cast<int>(10.0f / kScoreStep);
    std::vector<uint16_t> lower(kFarApart + 1);
    for (int apart = 0; apart <= kFarApart; ++apart) {
        const float share = 0.5f * (1.0f + std::exp(-kScoreStep * static_cast<float>(apart)));
        lower[apart] = static_cast<uint16_t>(std::lround(-std::log(share) / kScoreStep));
    }
    std::vector<uint16_t> mean(static_cast<std::size_t>(first.frames) * first.symbols);
    for (std::size_t i = 0; i < mean.size(); ++i) {
        const auto [likely, unlikely] = std::minmax(first.values[i], second.values[i]);
        mean[i] = static_cast<uint16_t>(std::min(likely + lower[std::min(unlikely - likely, kFarApart)], 65535));
    }
    return mean;
}

std::vector<float> averagedVoicing(const FrameScores& first, const FrameScores& second) {
    if (first.voicing == nullptr || second.voicing == nullptr) {
        return {};
    }
    std::vector<float> mean(first.frames);
    std::transform(first.voicing, first.voicing + first.frames, second.voicing, mean.begin(), [](float a, float b) { return (a + b) / 2; });
    return mean;
}

/** 跳过的垫词接在前一个字后面，行首的和第一个唱出来的字一起亮；行尾的不能拖到 lineLimit 以后 */
void placeSkippedAsides(const Lyrics& lyrics, const Draft& draft, int line, int lineLimit, SongTiming& timing) {
    const int first = lyrics.firstUnit(line);
    const int end = lyrics.lineEnds[line];
    for (int unit = first; unit < end; ++unit) {
        if (draft.spans[unit].first >= 0) {
            continue;
        }
        int sung = unit;
        while (sung < end && draft.spans[sung].first < 0) {
            ++sung;
        }
        const int limit = sung < end ? timing.startMs[sung] : std::min(timing.endMs[unit - 1] + kReleaseMs, lineLimit);
        const int start = unit > first ? std::min(timing.endMs[unit - 1], limit) : limit;
        timing.startMs[unit] = start;
        timing.endMs[unit] = std::max(std::min(start + kReleaseMs, limit), start + kFrameMs);
    }
}

/**
 * 从字头往后听，返回唱完的那一帧，不超过 nextFrame
 *
 * 取停唱之前都有人唱、之后都没人唱最说得通的时刻，所以短暂的起伏不会截断长音。
 * 最后一个符号有时会对到几秒以后别的声音上：走到它跟前已经安静过，就不算数；还没有安静过，就至少唱到它
 */
int lastVoicedFrame(const float* voicing, const Span& span, int nextFrame) {
    float total = 0.0f;
    float best = 0.0f;
    int end = span.first;
    for (int frame = span.first; frame < nextFrame && best - total <= kQuiet; ++frame) {
        total += voicing[frame];
        if (total > best || frame == span.last) {
            best = total;
            end = frame + 1;
        }
    }
    return nextFrame - end < kSeamlessFrames ? nextFrame : end;
}

int endFrame(const FrameScores& scores, const Span& span, int nextFrame) {
    const int end = scores.voicing != nullptr ?
        lastVoicedFrame(scores.voicing, span, nextFrame) :
        std::min(span.last + 1 + kReleaseMs / kFrameMs, nextFrame);
    return std::max(end, span.first + 1);
}

/** 下一行只要真的在后面，准不准都不能再往后唱；前后颠倒的行不作数 */
int lineLimit(const Lyrics& lyrics, const Draft& draft, int line, int trustedStartMs, int followingStartMs) {
    const auto units = draft.spans.begin();
    const auto last = std::max_element(units + lyrics.firstUnit(line), units + lyrics.lineEnds[line], [](const Span& a, const Span& b) {
        return a.first < b.first;
    });
    return followingStartMs > last->first * kFrameMs ? std::min(trustedStartMs, followingStartMs) : trustedStartMs;
}

void writeTimes(const FrameScores& scores, const Lyrics& lyrics, const Draft& draft, SongTiming& timing) {
    timing.startMs.assign(lyrics.units(), -1);
    timing.endMs.assign(lyrics.units(), -1);
    int trustedStart = scores.frames * kFrameMs;
    int followingStart = trustedStart;
    for (int line = lyrics.lines() - 1; line >= 0; --line) {
        if (firstFrame(lyrics, draft, line) < 0) {
            continue;
        }
        const int first = lyrics.firstUnit(line);
        const int limit = lineLimit(lyrics, draft, line, trustedStart, followingStart);
        int next = limit;
        for (int unit = lyrics.lineEnds[line] - 1; unit >= first; --unit) {
            const Span& span = draft.spans[unit];
            if (span.first < 0) {
                continue;
            }
            timing.startMs[unit] = span.first * kFrameMs;
            timing.endMs[unit] = endFrame(scores, span, next / kFrameMs) * kFrameMs;
            next = timing.startMs[unit];
        }
        placeSkippedAsides(lyrics, draft, line, limit, timing);
        followingStart = timing.startMs[first];
        if (timing.trusted[line]) {
            trustedStart = followingStart;
        }
    }
}

/** listeners 是听过这首歌的每个模型，scores 是它们的平均；只有一个模型时 listeners 是空的 */
SongTiming timeHeard(
    const FrameScores& scores,
    const std::vector<const FrameScores*>& listeners,
    const Lyrics& lyrics,
    const std::vector<int>& lineStartMs
) {
    SongTiming timing;
    LineRules rules{true, {}};
    Draft draft = alignSong(scores, lyrics, rules);
    const bool timed = static_cast<int>(lineStartMs.size()) == lyrics.lines();
    const std::optional<SongOffset> offset = timed ? voteOffset(lyrics, draft, lineStartMs) : std::nullopt;
    if (offset.has_value()) {
        timing.offsetMs = offset->mainMs;
        rules.hints = hintsFrom(lineStartMs, *offset);
        draft = alignSong(scores, lyrics, rules);
    }
    const std::vector<uint8_t> agreed = agreedLines(listeners, lyrics, rules, draft);
    if (offset.has_value()) {
        // 四成的行对到了歌词写的时间，就不用再怀疑歌词了
        timing.trusted = trustedLines(draft.confidence);
        checkAgainstLineTimes(lyrics, draft, rules.hints, agreed, timing.trusted);
    } else {
        timing.trusted = trustedByVoice(scores, lyrics, draft, timed ? kAgainstLineTimes : kWithoutLineTimes);
        std::transform(agreed.begin(), agreed.end(), timing.trusted.begin(), timing.trusted.begin(), std::bit_and<>());
    }
    dropMisordered(lyrics, draft, timing.trusted);
    settleWords(scores, lyrics, rules.hints, draft.spans);
    writeTimes(scores, lyrics, draft, timing);
    timing.confidence = std::move(draft.confidence);
    return timing;
}

} // namespace

void packScores(const float* scores, int frames, int symbols, int stride, uint16_t* packed) {
    constexpr float kLargest = 65535.0f;
    for (int frame = 0; frame < frames; ++frame) {
        const float* row = scores + static_cast<std::size_t>(frame) * stride;
        uint16_t* out = packed + static_cast<std::size_t>(frame) * symbols;
        const float top = *std::max_element(row, row + symbols);
        float sum = 0.0f;
        for (int symbol = 0; symbol < symbols; ++symbol) {
            sum += std::exp(row[symbol] - top);
        }
        const float total = top + std::log(sum);
        for (int symbol = 0; symbol < symbols; ++symbol) {
            // 不是数的也当成最不可能的
            const float steps = (total - row[symbol]) / kScoreStep + 0.5f;
            out[symbol] = static_cast<uint16_t>(steps < kLargest ? std::max(steps, 0.0f) : kLargest);
        }
    }
}

SongTiming timeSong(const FrameScores& scores, const Lyrics& lyrics, const std::vector<int>& lineStartMs) {
    return timeHeard(scores, {}, lyrics, lineStartMs);
}

SongTiming timeSongTwice(
    const FrameScores& first,
    const FrameScores& second,
    const Lyrics& lyrics,
    const std::vector<int>& lineStartMs
) {
    const std::vector<uint16_t> values = averagedScores(first, second);
    const std::vector<float> voicing = averagedVoicing(first, second);
    const FrameScores both{values.data(), first.frames, first.symbols, voicing.empty() ? nullptr : voicing.data()};
    return timeHeard(both, {&first, &second}, lyrics, lineStartMs);
}

} // namespace neri::lyricalign
