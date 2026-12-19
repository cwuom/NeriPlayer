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
        windows_ = recorder_->windowCount();
        frames_ = static_cast<int>(recorder_->samples() * kScoreFramesPerSecond / kSampleRate);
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

bool SongSession::storeScores(int index, const float* values, int symbols) {
    if (index != stored_ || index >= windows_ || symbols < 2 || (symbols_ != 0 && symbols != symbols_)) {
        return false;
    }
    symbols_ = symbols;
    const int count = std::clamp(frames_ - index * kCoreScoreFrames, 0, kCoreScoreFrames);
    const float* core = values + static_cast<std::size_t>(kContextScoreFrames) * symbols;
    if (index == 0) {
        scores_.reserve(static_cast<std::size_t>(frames_) * symbols);
    }
    const std::size_t start = scores_.size();
    scores_.resize(start + static_cast<std::size_t>(count) * symbols);
    packScores(core, count, symbols, scores_.data() + start);
    ++stored_;
    if (ready()) {
        recorder_.reset();
    } else {
        recorder_->releaseBefore(stored_);
    }
    return true;
}

FrameScores SongSession::scores() const {
    return ready() ? FrameScores{scores_.data(), frames_, symbols_} : FrameScores{};
}

} // namespace neri::lyricalign
