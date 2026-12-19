#include "lyricalign/neri_lyricalign_song.h"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdlib>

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
constexpr float kMumbledShare = 0.6f;
constexpr float kMinMumbled = 0.02f;
constexpr float kMinPace = 0.65f;
constexpr float kMaxPace = 2.0f;
constexpr int kTouchingFrames = kScoreFramesPerSecond / 10;

/** 同意同一个偏移的行要挤在这么宽的范围里。随便两首歌凑不出四成的行，所以不用先挑可信的行 */
constexpr int kOffsetSpreadMs = 500;
constexpr int kMinOffsetVotes = 5;
constexpr double kMinOffsetShare = 0.4;

/** 音频剪掉过一段时，前后两部分的偏移不一样；要差这么多，并且能多解释这么些行，才当作剪过 */
constexpr int kMinJumpMs = 2000;
constexpr int kMinJumpVotes = 4;
constexpr double kMinJumpGain = 1.15;

/** 没看行时间也对到了歌词写的那一刻，两边互相印证，可信度只要不是零就行 */
constexpr int kCorroborationMs = 500;
constexpr float kCorroborated = 0.01f;

/** 真歌词至少比倒放的歌词像这么多倍，才算是这首歌的 */
constexpr double kSongEvidence = 1.35;

/** 一行的第一个字开始后隔这么久才有第二个字，多半是把前奏里的声音错当成了它 */
constexpr int kDetachedFrames = 2 * kScoreFramesPerSecond;
/** 第一个字挪到第二个字跟前时，在这么长的一段里找；挪过去不能差得太多 */
constexpr int kOpeningFrames = 7 * kScoreFramesPerSecond / 10;
constexpr float kOpeningPreference = 0.2f;
constexpr float kMinOpeningConfidence = 0.005f;

/** 逐行对齐时，窗口比歌词给的范围两边各多留一点 */
constexpr int kLineMarginMs = 300;
constexpr int kMaxLineMs = 30000;
/** 歌词给了行时间时，两种结果差不多可信就听歌词的 */
constexpr float kLineWindowPreference = 2.0f;

/** 尾音拖长时模型给的是空白，最后一个符号之后再亮这么久 */
constexpr int kReleaseMs = 300;

struct Draft {
    std::vector<Span> spans;
    std::vector<float> confidence;
};

/** 这一行唱出来的第一个字；整行都没有对齐时是 -1 */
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
    int first;
    int last;
    float pace;
};

std::vector<LineShape> lineShapes(const Lyrics& lyrics, const Draft& draft) {
    std::vector<LineShape> shapes;
    for (int line = 0; line < lyrics.lines(); ++line) {
        const int first = firstFrame(lyrics, draft, line);
        int last = first;
        for (int unit = lyrics.firstUnit(line); unit < lyrics.lineEnds[line]; ++unit) {
            last = std::max(last, draft.spans[unit].last);
        }
        shapes.push_back({first, last, static_cast<float>(last - first + 1) / static_cast<float>(lyrics.symbolCount(line))});
    }
    return shapes;
}

/** 没有行时间可以核对时，把分数不高但是放得合理的行也算可信 */
void trustMumbledLines(const Lyrics& lyrics, const Draft& draft, std::vector<uint8_t>& trusted) {
    const float usual = median(draft.confidence);
    const float enough = std::max(kMinMumbled, kMumbledShare * usual);
    const std::vector<LineShape> shapes = lineShapes(lyrics, draft);
    std::vector<float> paces;
    for (int line = 0; line < lyrics.lines(); ++line) {
        if (draft.confidence[line] >= usual) {
            paces.push_back(shapes[line].pace);
        }
    }
    const float pace = median(paces);
    const auto touches = [&](int line) {
        return line > 0 && line < lyrics.lines() && shapes[line].first - shapes[line - 1].last <= kTouchingFrames;
    };
    for (int line = 0; line < lyrics.lines(); ++line) {
        const bool steady = shapes[line].pace >= kMinPace * pace && shapes[line].pace <= kMaxPace * pace;
        const bool squeezed = touches(line) && touches(line + 1);
        trusted[line] = trusted[line] || (draft.confidence[line] >= enough && steady && !squeezed);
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
    if (!alignLines(scores, alone, 0, 1, std::max(end - kOpeningFrames, 0), end, moved)) {
        return;
    }
    const float there = lineConfidence(alone, 0, moved);
    if (there >= kMinOpeningConfidence && there >= kOpeningPreference * lineConfidence(alone, 0, {spans[unit]})) {
        spans[unit] = moved[0];
    }
}

/** 不看歌词自带的时间，把整首一次对齐 */
Draft alignSong(const FrameScores& scores, const Lyrics& lyrics) {
    Draft draft{std::vector<Span>(lyrics.units()), std::vector<float>(lyrics.lines(), 0.0f)};
    if (alignLines(scores, lyrics, 0, lyrics.lines(), 0, scores.frames, draft.spans)) {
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
bool belongsToSong(const FrameScores& scores, const Lyrics& lyrics, const Draft& draft) {
    const Lyrics backwards = reversed(lyrics);
    const double evidence = resemblance(scores, lyrics, draft.spans) -
        resemblance(scores, backwards, alignSong(scores, backwards).spans);
    return evidence >= std::log(kSongEvidence);
}

struct OffsetVote {
    int offsetMs = 0;
    int votes = 0;

    bool convincing(int lines) const { return votes >= std::max<double>(kMinOffsetVotes, kMinOffsetShare * lines); }
};

/** 最密集的一段取中位数 */
OffsetVote densest(std::vector<int> shifts) {
    std::sort(shifts.begin(), shifts.end());
    std::size_t bestStart = 0;
    std::size_t bestCount = 0;
    for (std::size_t start = 0, end = 0; start < shifts.size(); ++start) {
        while (end < shifts.size() && shifts[end] - shifts[start] <= kOffsetSpreadMs) {
            ++end;
        }
        if (end - start > bestCount) {
            bestCount = end - start;
            bestStart = start;
        }
    }
    return {shifts[bestStart + bestCount / 2], static_cast<int>(bestCount)};
}

struct LineOffsets {
    /** 每一行的歌词时间加多少才是唱的时间；看不出规律时是空的 */
    std::vector<int> lineMs;
    /** 大多数行用的那个 */
    int mainMs = 0;
};

/**
 * 每一行 (唱的时间 - 歌词时间) 投票选出整体偏移
 * 音频比歌词少一段时，一个偏移只对得上一半，再找一处断开的地方，前后各用一个
 */
LineOffsets voteOffsets(const Lyrics& lyrics, const Draft& draft, const std::vector<int>& lineStartMs) {
    const int lines = lyrics.lines();
    std::vector<int> shifts(lines);
    for (int line = 0; line < lines; ++line) {
        const int frame = firstFrame(lyrics, draft, line);
        if (frame < 0) {
            return {};
        }
        shifts[line] = frame * kFrameMs - lineStartMs[line];
    }
    const OffsetVote whole = densest(shifts);
    const int needed = std::max(whole.votes + kMinJumpVotes, static_cast<int>(std::ceil(kMinJumpGain * whole.votes)));
    int bestVotes = needed - 1;
    LineOffsets offsets;
    // 一个偏移已经对上几乎所有行时，分成两段也多不出这么多
    const int lastCut = needed <= lines ? lines - kMinOffsetVotes : 0;
    for (int cut = kMinOffsetVotes; cut <= lastCut; ++cut) {
        const OffsetVote before = densest({shifts.begin(), shifts.begin() + cut});
        const OffsetVote after = densest({shifts.begin() + cut, shifts.end()});
        const bool jumped = before.convincing(cut) && after.convincing(lines - cut) &&
            std::abs(before.offsetMs - after.offsetMs) >= kMinJumpMs;
        if (jumped && before.votes + after.votes > bestVotes) {
            bestVotes = before.votes + after.votes;
            offsets.lineMs.assign(lines, after.offsetMs);
            std::fill_n(offsets.lineMs.begin(), cut, before.offsetMs);
            offsets.mainMs = (before.votes >= after.votes ? before : after).offsetMs;
        }
    }
    if (offsets.lineMs.empty() && whole.convincing(lines)) {
        offsets = {std::vector<int>(lines, whole.offsetMs), whole.offsetMs};
    }
    return offsets;
}

/** 没看行时间也对到了歌词写的那一刻的行 */
std::vector<uint8_t> corroboratedLines(
    const Lyrics& lyrics,
    const Draft& draft,
    const std::vector<int>& lineStartMs,
    const std::vector<int>& offsetMs
) {
    std::vector<uint8_t> agreed(lyrics.lines());
    for (int line = 0; line < lyrics.lines(); ++line) {
        const int apart = firstFrame(lyrics, draft, line) * kFrameMs - lineStartMs[line] - offsetMs[line];
        agreed[line] = draft.confidence[line] >= kCorroborated && std::abs(apart) <= kCorroborationMs;
    }
    return agreed;
}

/** 下一行唱的时间。几行同时开始时（对唱、译文）要越过它们；音频剪掉过一段时，断开处前后两行用的偏移不一样 */
int nextLineStart(const std::vector<int>& lineStartMs, const std::vector<int>& offsetMs, int line, int songMs) {
    const int start = lineStartMs[line] + offsetMs[line];
    for (std::size_t next = line + 1; next < lineStartMs.size(); ++next) {
        if (lineStartMs[next] > lineStartMs[line] && lineStartMs[next] + offsetMs[next] > start) {
            return lineStartMs[next] + offsetMs[next];
        }
    }
    return songMs;
}

/** 行时间修正以后，在每一行自己的时间段里重新对齐；已经和行时间互相印证的行，整首对齐的结果更准，不用再动 */
void refineByLine(
    const FrameScores& scores,
    const Lyrics& lyrics,
    const std::vector<int>& lineStartMs,
    const std::vector<int>& offsetMs,
    const std::vector<uint8_t>& agreed,
    Draft& draft
) {
    const int songMs = scores.frames * kFrameMs;
    std::vector<Span> window(draft.spans.size());
    for (int line = 0; line < lyrics.lines(); ++line) {
        if (agreed[line]) {
            continue;
        }
        const int start = lineStartMs[line] + offsetMs[line];
        const int next = nextLineStart(lineStartMs, offsetMs, line, songMs);
        const int end = std::min(next, start + kMaxLineMs) + kLineMarginMs;
        const int first = std::clamp((start - kLineMarginMs) / kFrameMs, 0, scores.frames - 1);
        const int shortest = first + 2 * lyrics.symbolCount(line) + 3;
        const int last = std::min(std::max(end / kFrameMs, shortest), scores.frames);
        if (!alignLines(scores, lyrics, line, line + 1, first, last, window)) {
            continue;
        }
        attachOpening(scores, lyrics, line, window);
        const float confidence = lineConfidence(lyrics, line, window);
        if (confidence * kLineWindowPreference < draft.confidence[line]) {
            continue;
        }
        draft.confidence[line] = confidence;
        std::copy(
            window.begin() + lyrics.firstUnit(line),
            window.begin() + lyrics.lineEnds[line],
            draft.spans.begin() + lyrics.firstUnit(line)
        );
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

void writeTimes(const FrameScores& scores, const Lyrics& lyrics, const Draft& draft, SongTiming& timing) {
    int limit = scores.frames * kFrameMs;
    for (int line = lyrics.lines() - 1; line >= 0; --line) {
        if (firstFrame(lyrics, draft, line) < 0) {
            continue;
        }
        const int first = lyrics.firstUnit(line);
        int next = limit;
        for (int unit = lyrics.lineEnds[line] - 1; unit >= first; --unit) {
            const Span& span = draft.spans[unit];
            if (span.first < 0) {
                continue;
            }
            const int release = (span.last + 1) * kFrameMs + kReleaseMs;
            timing.startMs[unit] = span.first * kFrameMs;
            timing.endMs[unit] = std::max(std::min(release, next), timing.startMs[unit] + kFrameMs);
            next = timing.startMs[unit];
        }
        placeSkippedAsides(lyrics, draft, line, limit, timing);
        if (timing.trusted[line]) {
            limit = timing.startMs[first];
        }
    }
}

} // namespace

void packScores(const float* scores, int frames, int symbols, uint16_t* packed) {
    constexpr float kLargest = 65535.0f;
    for (int frame = 0; frame < frames; ++frame) {
        const float* row = scores + static_cast<std::size_t>(frame) * symbols;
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
    SongTiming timing;
    timing.startMs.assign(lyrics.units(), -1);
    timing.endMs.assign(lyrics.units(), -1);

    Draft draft = alignSong(scores, lyrics);
    const bool timed = static_cast<int>(lineStartMs.size()) == lyrics.lines();
    const LineOffsets offsets = timed ? voteOffsets(lyrics, draft, lineStartMs) : LineOffsets{};
    if (!offsets.lineMs.empty()) {
        timing.offsetMs = offsets.mainMs;
    }
    // 四成的行对到了歌词写的时间，就不用再怀疑歌词了
    const bool genuine = timing.offsetMs.has_value() || belongsToSong(scores, lyrics, draft);
    std::vector<uint8_t> agreed(lyrics.lines(), 0);
    if (timing.offsetMs.has_value()) {
        agreed = corroboratedLines(lyrics, draft, lineStartMs, offsets.lineMs);
        refineByLine(scores, lyrics, lineStartMs, offsets.lineMs, agreed, draft);
    }
    timing.trusted = trustedLines(draft.confidence);
    if (!timing.offsetMs.has_value()) {
        trustMumbledLines(lyrics, draft, timing.trusted);
    }
    for (int line = 0; line < lyrics.lines(); ++line) {
        timing.trusted[line] = genuine && (timing.trusted[line] || agreed[line]);
    }
    dropMisordered(lyrics, draft, timing.trusted);
    writeTimes(scores, lyrics, draft, timing);
    timing.confidence = std::move(draft.confidence);
    return timing;
}

} // namespace neri::lyricalign
