#pragma once
/**
 * @file
 * The model's last answers, by the source it was given. The live conversion asks for the reading being typed, and
 * Space asks again for the same reading after the same text; the model decodes greedily, so the same source always
 * gets the same answer, and the second request takes it from here instead of running the model again.
 *
 * The key is the whole source of the model (the text before the cursor, the reading, and the hints when there are
 * any) and the length of the reading, so an answer is used again only for exactly what the model would be given.
 * May be called from several threads; two threads asking at once for a source not kept both run the model.
 */
#include <cstddef>
#include <functional>
#include <list>
#include <map>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

namespace llmime::conversion {

/**
 * A least-recently-used cache of the model's answers, safe to call from several threads.
 *
 * {@code Converter} holds one and asks it for every conversion of a reading; the cache calls the model only for a
 * source it does not hold. All members are guarded by one mutex, which is not held while the model runs.
 */
class RecentAnswers {
    /** The source ids of the model and the length of the reading. */
    using Key = std::pair<std::vector<int>, int>;

    /** How many answers are kept at most. */
    size_t capacity_;
    /** Guards every member below. */
    mutable std::mutex mutex_;
    /** The keys of the kept answers, the most recently used first. */
    std::list<Key> order_;
    /** Each kept answer, with the position of its key in {@code order_}. */
    std::map<Key, std::pair<std::u32string, std::list<Key>::iterator>> kept_;
    /** How many times {@code run} was called. */
    size_t runs_ = 0;
public:
    /**
     * Makes an empty cache.
     *
     * @param capacity how many answers are kept at most; with 0 nothing is kept, and every request runs the model
     */
    explicit RecentAnswers(size_t capacity) : capacity_(capacity) {}

    /**
     * Returns the answer kept for the source, or what {@code run} answers, which is then kept. A kept answer becomes
     * the most recently used; when the cache is over capacity, the least recently used answer is dropped.
     *
     * @param source the ids of the whole source of the model
     * @param readingLength the number of characters of the reading, part of the key
     * @param run computes the answer; called without the lock held, only when no answer is kept
     * @return the answer
     * @throws any exception that {@code run} throws; nothing is kept then, but the call is counted by
     *         {@code runs()}
     */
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

    /**
     * Returns how many times {@code run} was called, that is, how many requests found no kept answer (for the
     * tests).
     *
     * @return the count since the cache was made
     */
    size_t runs() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return runs_;
    }
};
} // namespace llmime::conversion
