#include "NeriChainEngine.h"

#include <cmath>
#include <ctime>
#include <new>

using neri::dsp::ChainEngine;
using neri::dsp::ChainProgram;

namespace {

constexpr int kChannels = 2;
// 一个核心的三成都给了效果链，连续这么多秒就停掉，和安卓一样
constexpr float kOverloadPercent = 30;
constexpr int kOverloadSeconds = 5;

uint64_t now() { return clock_gettime_nsec_np(CLOCK_UPTIME_RAW); }

} // namespace

NeriChain::~NeriChain() { clear(); }

// 装着的由引擎自己放掉。只在没有声音经过时调用，所以音频线程的那几样也可以动
void NeriChain::clear() {
    delete inbox_.exchange(nullptr, std::memory_order_acquire);
    delete held_;
    held_ = nullptr;
    sweep();
}

void NeriChain::prepare(double sampleRate) {
    clear();
    static_cast<void>(engine_.takeRetired());
    sampleRate_ = static_cast<int>(std::lround(sampleRate));
    // 先换成别的格式再换回来，装着的才会放掉
    engine_.configure(sampleRate_, 1, neri::dsp::kEncodingPcmFloat);
    engine_.configure(sampleRate_, kChannels, neri::dsp::kEncodingPcmFloat);
    static_cast<void>(engine_.takeStats());
    isFresh_ = isResting_ = true;
    measured_ = heavySeconds_ = 0;
    stops_ = false;
    installed_ = 0;
    overloaded_ = 0;
    isUnsupported_ = false;
    cpuPercent_ = reductionDb_ = 0;
}

bool NeriChain::replace(const float *layout, int nodes, int32_t ticket) {
    if (!engine_.configured()) return false;
    try {
        auto order = std::make_unique<Order>();
        order->kind = Kind::Replace;
        order->program = ChainProgram::build(layout, nodes, sampleRate_, kChannels);
        order->ticket = ticket;
        if (order->program == nullptr) return false;
        post(std::move(order));
        return true;
    } catch (const std::bad_alloc &) {
        return false;
    }
}

void NeriChain::tune(const float *layout, int nodes) {
    if (nodes < 1 || nodes > neri::dsp::kChainMaxNodes) return;
    auto order = std::make_unique<Order>();
    order->kind = Kind::Tune;
    std::copy(layout, layout + nodes * neri::dsp::kChainNodeStride, order->layout.begin());
    order->nodes = nodes;
    post(std::move(order));
}

void NeriChain::remove() { post(std::make_unique<Order>()); }

void NeriChain::post(std::unique_ptr<Order> order) {
    sweep();
    // 上一件还没被取走就由这一件代替；只换参数的不能把还没装上的那条挤掉
    std::unique_ptr<Order> waiting(inbox_.exchange(nullptr, std::memory_order_acquire));
    if (waiting != nullptr && order->kind == Kind::Tune && waiting->kind != Kind::Tune) {
        if (waiting->program != nullptr) waiting->program->setParams(order->layout.data(), order->nodes);
        order = std::move(waiting);
    }
    inbox_.store(order.release(), std::memory_order_release);
}

void NeriChain::sweep() {
    Order *order = used_.exchange(nullptr, std::memory_order_acquire);
    while (order != nullptr) {
        Order *next = order->next;
        delete order;
        order = next;
    }
    delete old_.exchange(nullptr, std::memory_order_acquire);
}

NeriChainState NeriChain::state() const {
    return {heardAt_.load(std::memory_order_relaxed), installed_, overloaded_, isUnsupported_, cpuPercent_, reductionDb_};
}

// ---------- 音频线程 ----------

void NeriChain::discard(Order *order) {
    order->next = used_.load(std::memory_order_relaxed);
    while (!used_.compare_exchange_weak(order->next, order, std::memory_order_release, std::memory_order_relaxed)) {}
}

void NeriChain::follow() {
    Order *latest = inbox_.load(std::memory_order_relaxed) == nullptr ? nullptr : inbox_.exchange(nullptr, std::memory_order_acquire);
    if (latest != nullptr && latest->kind == Kind::Tune) {
        if (held_ != nullptr && held_->program != nullptr) held_->program->setParams(latest->layout.data(), latest->nodes);
        else engine_.setParams(latest->layout.data(), latest->nodes);
        discard(latest);
    } else if (latest != nullptr) {
        if (held_ != nullptr) discard(held_);
        held_ = latest;
        stops_ = false;
    }
    if (stops_) {
        std::unique_ptr<ChainProgram> none;
        if (engine_.install(none, true)) {
            stops_ = false;
            installed_ = 0;
        }
    }
    // 上一次还没过渡完时引擎不收，下一块再试
    if (held_ == nullptr || !engine_.install(held_->program, !isFresh_)) return;
    installed_ = held_->ticket;
    overloaded_ = 0;
    heavySeconds_ = 0;
    isResting_ = false;
    discard(held_);
    held_ = nullptr;
}

void NeriChain::process(float *samples, int frames) {
    follow();
    isFresh_ = false;
    isUnsupported_.store(false, std::memory_order_relaxed);
    heardAt_.store(now(), std::memory_order_relaxed);
    if (isResting_) return;
    auto *bytes = reinterpret_cast<uint8_t *>(samples);
    const int status = engine_.process(bytes, bytes, static_cast<size_t>(frames) * kChannels * sizeof(float));
    if (status < 0) return;
    isResting_ = (status & ChainEngine::kStatusIdle) != 0;
    // 上一条还没人来收就先留在引擎里，它不会再参与计算
    if ((status & ChainEngine::kStatusRetired) != 0 && old_.load(std::memory_order_acquire) == nullptr) {
        old_.store(engine_.takeRetired().release(), std::memory_order_release);
    }
    measure(frames);
}

void NeriChain::measure(int frames) {
    measured_ += frames;
    if (measured_ < sampleRate_) return;
    measured_ = 0;
    const auto stats = engine_.takeStats();
    if (stats.processedFrames <= 0) return;
    const auto percent = static_cast<float>(static_cast<double>(stats.cpuNanos) * sampleRate_ / static_cast<double>(stats.processedFrames) / 1.0e7);
    cpuPercent_.store(percent, std::memory_order_relaxed);
    reductionDb_.store(stats.limiterReductionDb, std::memory_order_relaxed);
    heavySeconds_ = percent > kOverloadPercent ? heavySeconds_ + 1 : 0;
    if (heavySeconds_ < kOverloadSeconds || installed_ == 0) return;
    heavySeconds_ = 0;
    stops_ = true;
    overloaded_ = installed_.load();
}

void NeriChain::reset() {
    isFresh_ = true;
    engine_.reset();
}

void NeriChain::refuse() {
    isUnsupported_.store(true, std::memory_order_relaxed);
    heardAt_.store(now(), std::memory_order_relaxed);
}

// ---------- 给 Swift 用的 ----------

int32_t neri_chain_layout(void) {
    return static_cast<int32_t>(neri::dsp::ChainNodeKind::Count) | (neri::dsp::kChainNodeStride << 8) | (neri::dsp::kChainMaxNodes << 16);
}

void neri_chain_prepare(NeriChain *chain, double sampleRate) { chain->prepare(sampleRate); }
bool neri_chain_replace(NeriChain *chain, const float *layout, int nodes, int32_t ticket) { return chain->replace(layout, nodes, ticket); }
void neri_chain_tune(NeriChain *chain, const float *layout, int nodes) { chain->tune(layout, nodes); }
void neri_chain_remove(NeriChain *chain) { chain->remove(); }
void neri_chain_sweep(NeriChain *chain) { chain->sweep(); }
NeriChainState neri_chain_state(const NeriChain *chain) { return chain->state(); }
