#include "conversion-script.h"

#include <condition_variable>
#include <map>
#include <mutex>
#include <stdexcept>
#include <vector>

namespace slmtest {
namespace {

// What the script holds for the requests of one name
struct Entry {
    nlohmann::json response;
    bool answered = false;  // false: the request fails
    bool held = false;
    int arrived = 0;
    int released = 0;
    int delivered = 0;
};

std::condition_variable changed;
std::map<std::string, Entry> entries;
std::mutex mutex;
bool open = false;  // releaseAll was called

// Counts, when its thread ends, the answers the thread was given
struct Delivery {
    std::vector<std::string> names;

    ~Delivery() {
        std::lock_guard<std::mutex> lock(mutex);
        for (const auto &name : names) {
            entries[name].delivered++;
        }
    }
};

// The name of a request (see conversion-script.h)
std::string nameOf(const std::string &path, const nlohmann::json &body) {
    std::string kind = path == "/api/segment-candidates" ? "cand"
                       : path == "/api/convert"          ? "model"
                       : body.value("n", 0) == 1         ? "live"
                                                         : "convert";
    return kind + ":" + body.value("input", "");
}
} // namespace

void answer(const std::string &name, const nlohmann::json &response) {
    std::lock_guard<std::mutex> lock(mutex);
    entries[name].response = response;
    entries[name].answered = true;
}

int arrived(const std::string &name) {
    std::lock_guard<std::mutex> lock(mutex);
    return entries[name].arrived;
}

int delivered(const std::string &name) {
    std::lock_guard<std::mutex> lock(mutex);
    return entries[name].delivered;
}

void fail(const std::string &name) {
    std::lock_guard<std::mutex> lock(mutex);
    entries[name].answered = false;
}

void hold(const std::string &name) {
    std::lock_guard<std::mutex> lock(mutex);
    entries[name].held = true;
    entries[name].released = entries[name].arrived;
}

nlohmann::json post(const std::string &path, const nlohmann::json &body) {
    thread_local Delivery delivery;
    const std::string name = nameOf(path, body);
    std::unique_lock<std::mutex> lock(mutex);
    Entry &entry = entries[name];
    const int ticket = ++entry.arrived;
    const bool held = entry.held;
    changed.wait(lock, [&] { return open || !held || ticket <= entry.released; });
    delivery.names.push_back(name);
    if (!entry.answered) {
        throw std::runtime_error("scripted failure: " + name);
    }
    return entry.response;
}

void release(const std::string &name, int count) {
    std::lock_guard<std::mutex> lock(mutex);
    entries[name].released += count;
    changed.notify_all();
}

void releaseAll() {
    std::lock_guard<std::mutex> lock(mutex);
    open = true;
    changed.notify_all();
}

} // namespace slmtest
