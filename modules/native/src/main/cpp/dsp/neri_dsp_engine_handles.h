#pragma once

#include "dsp/neri_dsp_engine.h"

#include <cstdint>
#include <limits>
#include <memory>
#include <mutex>
#include <unordered_map>
#include <utility>

namespace neri::dsp {

class EngineHandles {
public:
    int64_t create() {
        auto engine = std::make_shared<Engine>();
        std::lock_guard<std::mutex> guard(lock_);
        if (lastToken_ == std::numeric_limits<int64_t>::max()) {
            return 0;
        }
        const int64_t token = ++lastToken_;
        engines_.emplace(token, std::move(engine));
        return token;
    }

    std::shared_ptr<Engine> acquire(int64_t token) {
        if (token <= 0) {
            return {};
        }
        std::lock_guard<std::mutex> guard(lock_);
        const auto entry = engines_.find(token);
        return entry == engines_.end() ? nullptr : entry->second;
    }

    void destroy(int64_t token) {
        // 在途调用保留对象所有权，释放内存时不占用音频线程要拿的锁
        decltype(engines_)::node_type removed;
        {
            std::lock_guard<std::mutex> guard(lock_);
            removed = engines_.extract(token);
        }
    }

private:
    std::mutex lock_;
    std::unordered_map<int64_t, std::shared_ptr<Engine>> engines_;
    int64_t lastToken_ = 0;
};

}
