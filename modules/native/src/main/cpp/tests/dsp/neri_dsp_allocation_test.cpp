#include "dsp/neri_dsp_engine.h"

#include <array>
#include <cassert>
#include <cstdio>
#include <cstdlib>
#include <limits>
#include <new>

namespace {

using namespace neri::dsp;

// 每次只拒绝一次分配，清理和恢复阶段仍按正常路径运行
int failAfter = -1;
bool injected = false;

void* allocate(size_t bytes) {
    if (failAfter >= 0 && failAfter-- == 0) {
        injected = true;
        throw std::bad_alloc();
    }
    if (void* result = std::malloc(bytes == 0 ? 1 : bytes)) return result;
    throw std::bad_alloc();
}

void checkFailedSetup(bool reconfigure) {
    for (int index = 0; ; ++index) {
        Engine engine;
        std::array<float, kParamCount> params{};
        params[kMasterEnabled] = 1.0f;
        params[kReverbAmount] = 0.3f;
        assert(engine.setParams(params.data(), kParamCount));
        if (reconfigure) assert(engine.configure(48000, 2, kEncodingPcm16));
        injected = false;
        failAfter = index;
        const bool ok = engine.configure(192000, 2, kEncodingPcm16);
        failAfter = -1;
        if (!injected) {
            assert(ok && index > 0);
            std::printf("%s: %d failure points\n", reconfigure ? "reconfigure" : "configure", index);
            return;
        }
        assert(!ok && !engine.configured());
        engine.reset();
        std::array<uint8_t, 16> pcm{};
        assert(engine.process(pcm.data(), pcm.data(), pcm.size()) < 0);
        assert(engine.configure(48000, 2, kEncodingPcm16));
        assert(engine.process(pcm.data(), pcm.data(), pcm.size()) == Engine::kStatusProcessed);
    }
}

void checkInvalidFrameCounts() {
    Engine engine;
    assert(engine.configure(48000, 2, kEncodingPcm16));
    std::array<uint8_t, 8> pcm{};
    assert(engine.process(pcm.data(), pcm.data(), 3) < 0);
    if constexpr (sizeof(size_t) > sizeof(int)) {
        const size_t frames = static_cast<size_t>(std::numeric_limits<int>::max()) + 1;
        assert(engine.process(pcm.data(), pcm.data(), frames * 4) < 0);
    }
}

} // namespace

void* operator new(size_t bytes) { return allocate(bytes); }
void* operator new[](size_t bytes) { return allocate(bytes); }
void operator delete(void* p) noexcept { std::free(p); }
void operator delete[](void* p) noexcept { std::free(p); }
void operator delete(void* p, size_t) noexcept { std::free(p); }
void operator delete[](void* p, size_t) noexcept { std::free(p); }

int main() {
    try {
        checkFailedSetup(false);
        checkFailedSetup(true);
    } catch (const std::bad_alloc&) {
        std::fprintf(stderr, "allocation failure escaped DSP setup\n");
        return 1;
    }
    checkInvalidFrameCounts();
    return 0;
}
