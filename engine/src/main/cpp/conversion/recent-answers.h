#pragma once
// The model's last answers, by the source it was given. The live conversion asks for the reading being typed, and
// Space asks again for the same reading after the same text; the model decodes greedily, so the same source always
// gets the same answer, and the second request takes it from here instead of running the model again.
//
// The key is the whole source of the model (the text before the cursor, the reading, and the hints when there are
// any) and the length of the reading, so an answer is used again only for exactly what the model would be given.
// May be called from several threads; two threads asking at once for a source not kept both run the model.
#include <cstddef>
#include <functional>
#include <list>
#include <map>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

namespace llmime::conversion {

// A least-recently-used cache of the model's answers, safe to call from several threads.
class RecentAnswers {
public:
    // Keeps at most `capacity` answers; with 0 nothing is kept, and every request runs the model.
    explicit RecentAnswers(size_t capacity) : capacity_(capacity) {}

    // The answer kept for the source, or what `run` answers, which is then kept (an exception is not kept).
    std::u32string answer(const std::vector<int> &source, int readingLength,
                          const std::function<std::u32string()> &run) {
        Key key{source, readingLength};
        {
            std::lock_guard<std::mutex> lock(mutex_);
            auto it = kept_.find(key);
            if (it != kept_.end()) {
                order_.splice(order_.begin(), order_, it->second.second);
                return it->second.first;
            }
            runs_++;
        }
        std::u32string answer = run();
        std::lock_guard<std::mutex> lock(mutex_);
        if (kept_.find(key) == kept_.end() && capacity_ > 0) {
            order_.push_front(key);
            kept_.emplace(key, std::make_pair(answer, order_.begin()));
            if (kept_.size() > capacity_) {
                kept_.erase(order_.back());
                order_.pop_back();
            }
        }
        return answer;
    }

    // How many times the model was run (for the tests).
    size_t runs() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return runs_;
    }

private:
    using Key = std::pair<std::vector<int>, int>;

    size_t capacity_;
    mutable std::mutex mutex_;
    std::list<Key> order_;  // the most recently used first
    std::map<Key, std::pair<std::u32string, std::list<Key>::iterator>> kept_;
    size_t runs_ = 0;
};

} // namespace llmime::conversion
