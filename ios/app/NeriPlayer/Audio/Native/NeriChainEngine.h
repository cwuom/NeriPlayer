#pragma once

#include "NeriChain.h"

#include "dsp/neri_dsp_chain.h"

#include <array>
#include <atomic>
#include <memory>

struct NeriChain {
    NeriChain() = default;
    ~NeriChain();
    NeriChain(const NeriChain &) = delete;
    NeriChain &operator=(const NeriChain &) = delete;

    // 安排的一方
    void prepare(double sampleRate);
    bool replace(const float *layout, int nodes, int32_t ticket);
    void tune(const float *layout, int nodes);
    void remove();
    void sweep();
    NeriChainState state() const;

    // 音频线程
    /// 原地处理交错的双声道
    void process(float *samples, int frames);
    void reset();
    void refuse();

private:
    enum class Kind { Replace, Tune, Remove };

    /// 要音频线程做的一件事。用完的由它串成一串，等安排的一方来释放
    struct Order {
        Kind kind = Kind::Remove;
        std::unique_ptr<neri::dsp::ChainProgram> program;
        std::array<float, static_cast<size_t>(neri::dsp::kChainMaxNodes * neri::dsp::kChainNodeStride)> layout{};
        int nodes = 0;
        int32_t ticket = 0;
        Order *next = nullptr;
    };

    void post(std::unique_ptr<Order> order);
    void clear();
    void follow();
    void discard(Order *order);
    void measure(int frames);

    std::atomic<Order *> inbox_{nullptr};
    std::atomic<Order *> used_{nullptr};
    std::atomic<neri::dsp::ChainProgram *> old_{nullptr};
    std::atomic<uint64_t> heardAt_{0};
    std::atomic<int32_t> installed_{0};
    std::atomic<int32_t> overloaded_{0};
    std::atomic<bool> isUnsupported_{false};
    std::atomic<float> cpuPercent_{0}, reductionDb_{0};
    int sampleRate_ = 0;

    // 下面这些只归音频线程
    neri::dsp::ChainEngine engine_;
    Order *held_ = nullptr;
    /// 前面还没有出过声，效果可以直接就位；否则要从原来的声音过渡过去
    bool isFresh_ = true;
    bool isResting_ = true;
    int64_t measured_ = 0;
    int heavySeconds_ = 0;
    bool stops_ = false;
};
