#include "dsp/neri_dsp_chain_parts.h"
#include "dsp/neri_dsp_stages.h"

namespace neri::dsp {
namespace {

class WidthNode final : public ChainNode {
public:
    explicit WidthNode(const ChainFormat& format) : sampleRate_(format.sampleRate) {}

    void setParams(const ChainParams& params, bool snap) override {
        width_.set(params[0], snap);
        // 低于 20 Hz 当作没有要求低音居中，频率挪到听不见的地方就等于关掉
        octave_.set(std::log2(std::max(5.0f, params[1] < 20.0f ? 5.0f : params[1])), snap);
        if (snap) coefficients_ = design();
    }

    void reset() override {
        state_ = SvfState{};
    }

    void process(const ChainBlock& block) override {
        const bool moving = !octave_.settled();
        const auto width = width_.ramp(block);
        octave_.ramp(block);
        const SvfCoefficients from = coefficients_;
        if (moving) coefficients_ = design();
        const bool centred = moving || octave_.value() > std::log2(6.0f);
        const double step = 1.0 / block.frames;
        for (int i = 0; i < block.frames; ++i) {
            const float l = block.data[0][i];
            const float r = block.data[1][i];
            const float mid = 0.5f * (l + r);
            float side = 0.5f * (l - r);
            if (centred) {
                side = static_cast<float>(state_.tick(moving ? between(from, coefficients_, (i + 1) * step) : coefficients_, side));
            }
            side *= width.at(i);
            block.data[0][i] = mid + side;
            block.data[1][i] = mid - side;
        }
    }

private:
    SvfCoefficients design() const {
        return designSvf(ChainNodeKind::HighPass, sampleRate_, std::exp2(static_cast<double>(octave_.value())), kDefaultQ, 0.0);
    }

    const double sampleRate_;
    Glide width_;
    Glide octave_;
    SvfCoefficients coefficients_;
    SvfState state_;
};

// 左右两路按四个系数重新搭配，平衡、声像和声道对调都是它的特例
class MatrixNode final : public ChainNode {
public:
    explicit MatrixNode(ChainNodeKind kind) : kind_(kind) {}

    void setParams(const ChainParams& params, bool snap) override {
        const auto cells = matrixFor(params);
        for (size_t i = 0; i < cells.size(); ++i) {
            cells_[i].set(cells[i], snap);
        }
    }

    void reset() override {}

    void process(const ChainBlock& block) override {
        const auto ll = cells_[0].ramp(block);
        const auto lr = cells_[1].ramp(block);
        const auto rl = cells_[2].ramp(block);
        const auto rr = cells_[3].ramp(block);
        for (int i = 0; i < block.frames; ++i) {
            const float l = block.data[0][i];
            const float r = block.data[1][i];
            block.data[0][i] = ll.at(i) * l + lr.at(i) * r;
            block.data[1][i] = rl.at(i) * l + rr.at(i) * r;
        }
    }

private:
    std::array<float, 4> matrixFor(const ChainParams& params) const {
        const float position = params[0];
        switch (kind_) {
            case ChainNodeKind::Balance:
                return {1.0f - std::max(0.0f, position), 0.0f, 0.0f, 1.0f + std::min(0.0f, position)};
            case ChainNodeKind::Pan: {
                // 往一侧移时把另一侧的声音折过来，不会丢掉只在那一侧的乐器
                const float angle = std::fabs(position) * 0.5f * static_cast<float>(kPi);
                const float stays = std::cos(angle);
                const float moves = std::sin(angle);
                if (position > 0.0f) return {stays, 0.0f, moves, 1.0f};
                return {1.0f, moves, 0.0f, stays};
            }
            case ChainNodeKind::Channels:
            default:
                return {params[0], params[1], params[2], params[3]};
        }
    }

    const ChainNodeKind kind_;
    std::array<Glide, 4> cells_;
};

class CrossfeedNode final : public ChainNode {
public:
    explicit CrossfeedNode(const ChainFormat& format) {
        StageContext context;
        context.sampleRate = format.sampleRate;
        context.smoothing = timeCoefficient(format.sampleRate / kChainBlockFrames, 25.0);
        stage_.configure(context);
    }

    void setParams(const ChainParams& params, bool snap) override {
        stage_.setTargets(params[0]);
        if (snap) stage_.snapToTargets();
    }

    void reset() override {
        stage_.reset();
    }

    void process(const ChainBlock& block) override {
        stage_.process(block.data[0], block.data[1], ProcessingSpan{block.frames, 0, block.frames});
    }

private:
    CrossfeedStage stage_;
};

} // namespace

std::unique_ptr<ChainNode> makeStereoNode(ChainNodeKind kind, const ChainFormat& format) {
    if (kind == ChainNodeKind::Width) return std::make_unique<WidthNode>(format);
    if (kind == ChainNodeKind::Crossfeed) return std::make_unique<CrossfeedNode>(format);
    return std::make_unique<MatrixNode>(kind);
}

} // namespace neri::dsp
