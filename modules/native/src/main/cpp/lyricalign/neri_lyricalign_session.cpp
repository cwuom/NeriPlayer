#include "lyricalign/neri_lyricalign_session.h"

#include <algorithm>

namespace neri::lyricalign {

SongSession::SongSession(int sourceRate) : recorder_(std::make_unique<MelRecorder>(sourceRate)) {}

void SongSession::push(const float* mono, int count) {
    if (windows_ == 0 && valid()) {
        recorder_->push(mono, count);
    }
}

int SongSession::finishAudio() {
    if (windows_ == 0 && valid()) {
        recorder_->finish();
        frames_ = static_cast<int>(recorder_->samples() * kScoreFramesPerSecond / kSampleRate);
        // 末尾不到一帧的零头没有结果可留，不值得为它多跑一个窗口
        windows_ = std::min(recorder_->windowCount(), std::max((frames_ + kCoreScoreFrames - 1) / kCoreScoreFrames, 1));
    }
    return windows_;
}

bool SongSession::readWindow(int index, float* out) const {
    if (recorder_ == nullptr || index < stored_ || index >= windows_) {
        return false;
    }
    recorder_->window(index, out);
    return true;
}

bool SongSession::storeScores(int index, const float* values, int symbols, bool voiced) {
    if (index != stored_ || index >= windows_ || symbols < 2 || (symbols_ != 0 && symbols != symbols_)) {
        return false;
    }
    symbols_ = symbols;
    const int stride = symbols + (voiced ? 1 : 0);
    const int count = std::clamp(frames_ - index * kCoreScoreFrames, 0, kCoreScoreFrames);
    const float* core = values + static_cast<std::size_t>(kContextScoreFrames) * stride;
    if (index == 0) {
        scores_.reserve(static_cast<std::size_t>(frames_) * symbols);
    }
    const std::size_t start = scores_.size();
    scores_.resize(start + static_cast<std::size_t>(count) * symbols);
    packScores(core, count, symbols, stride, scores_.data() + start);
    for (int frame = 0; voiced && frame < count; ++frame) {
        voicing_.push_back(core[static_cast<std::size_t>(frame) * stride + symbols]);
    }
    ++stored_;
    if (ready()) {
        recorder_.reset();
    } else {
        recorder_->releaseBefore(stored_);
    }
    return true;
}

FrameScores SongSession::scores() const {
    if (!ready()) {
        return {};
    }
    const bool voiced = static_cast<int>(voicing_.size()) == frames_;
    return {scores_.data(), frames_, symbols_, voiced ? voicing_.data() : nullptr};
}

} // namespace neri::lyricalign
