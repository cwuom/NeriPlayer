#include "lyricalign/neri_lyricalign_session.h"

#include <algorithm>

namespace neri::lyricalign {

SongSession::SongSession(int sourceRate) : recorder_(std::make_unique<MelRecorder>(sourceRate)) {}

void SongSession::push(const float* mono, int count) {
    if (windows_ == 0 && valid()) {
        recorder_->push(mono, count);
    }
}

int SongSession::finishAudio(int listeners) {
    if (windows_ == 0 && valid() && listeners > 0) {
        heard_.resize(listeners);
        recorder_->finish();
        frames_ = static_cast<int>(recorder_->samples() * kScoreFramesPerSecond / kSampleRate);
        // 末尾不到一帧的零头没有结果可留，不值得为它多跑一个窗口
        windows_ = std::min(recorder_->windowCount(), std::max((frames_ + kCoreScoreFrames - 1) / kCoreScoreFrames, 1));
    }
    return windows_;
}

bool SongSession::readWindow(int index, float* out) const {
    if (recorder_ == nullptr || index < finishedWindows() || index >= windows_) {
        return false;
    }
    recorder_->window(index, out);
    return true;
}

bool SongSession::storeScores(int listener, int index, const float* values, int symbols, bool voiced) {
    const bool expected = index >= 0 && index < windows_ && listener < listeners() && listener * windows_ + index == stored_;
    if (!expected || symbols < 2 || (symbols_ != 0 && symbols != symbols_)) {
        return false;
    }
    symbols_ = symbols;
    Heard& heard = heard_[listener];
    const int stride = symbols + (voiced ? 1 : 0);
    const int count = std::clamp(frames_ - index * kCoreScoreFrames, 0, kCoreScoreFrames);
    const float* core = values + static_cast<std::size_t>(kContextScoreFrames) * stride;
    if (index == 0) {
        heard.scores.reserve(static_cast<std::size_t>(frames_) * symbols);
    }
    const std::size_t start = heard.scores.size();
    heard.scores.resize(start + static_cast<std::size_t>(count) * symbols);
    packScores(core, count, symbols, stride, heard.scores.data() + start);
    for (int frame = 0; voiced && frame < count; ++frame) {
        heard.voicing.push_back(core[static_cast<std::size_t>(frame) * stride + symbols]);
    }
    ++stored_;
    if (ready()) {
        recorder_.reset();
    } else {
        recorder_->releaseBefore(finishedWindows());
    }
    return true;
}

FrameScores SongSession::scores(int listener) const {
    if (!ready() || listener < 0 || listener >= listeners()) {
        return {};
    }
    const Heard& heard = heard_[listener];
    const bool voiced = static_cast<int>(heard.voicing.size()) == frames_;
    return {heard.scores.data(), frames_, symbols_, voiced ? heard.voicing.data() : nullptr};
}

} // namespace neri::lyricalign
