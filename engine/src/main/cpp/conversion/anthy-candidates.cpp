#include "conversion/candidate-source.h"

#include "conversion/text.h"

#include <anthy/anthy.h>

#include <algorithm>
#include <stdexcept>

namespace llmime::conversion {

namespace {

constexpr int kBufferBytes = 4096;

// The longest run of digits given to Anthy. libanthy 0.4 tries every way to cut a run of digits, and the time grows
// about tenfold with each digit: up to 0.5 s for 8 digits, 1 to 19 s for 11, over 40 s for most runs of 13. Eight
// digits are kept because a date is written with them (20261225).
constexpr size_t kMaxDigitRun = 8;

anthy_context_t ctx(void *p) { return static_cast<anthy_context_t>(p); }

// The length of the longest run of digits, full-width or not, in `text`.
size_t longestDigitRun(const std::u32string &text) {
    size_t longest = 0;
    size_t run = 0;
    for (char32_t c : text) {
        const char32_t folded = foldWidth(c);
        run = folded >= U'0' && folded <= U'9' ? run + 1 : 0;
        longest = std::max(longest, run);
    }
    return longest;
}

int segmentCount(anthy_context_t context) {
    struct anthy_conv_stat stat {};
    anthy_get_stat(context, &stat);
    return stat.nr_segment;
}

std::u32string segmentText(anthy_context_t context, int segment, int candidate) {
    char buffer[kBufferBytes];
    int written = anthy_get_segment(context, segment, candidate, buffer, kBufferBytes);
    return written > 0 ? toU32(std::string(buffer, static_cast<size_t>(written))) : std::u32string();
}
} // namespace

AnthyCandidates::AnthyCandidates() {
    if (anthy_init() != 0) {
        throw std::runtime_error("anthy_init failed");
    }
    anthy_context_t context = anthy_create_context();
    if (context == nullptr) {
        throw std::runtime_error("anthy_create_context failed");
    }
    anthy_context_set_encoding(context, ANTHY_UTF8_ENCODING);
    context_ = context;
}

AnthyCandidates::~AnthyCandidates() {
    if (context_ != nullptr) {
        anthy_release_context(ctx(context_));
    }
}

std::vector<std::u32string> AnthyCandidates::candidates(const std::u32string &reading, size_t limit) {
    if (reading.empty() || limit == 0 || longestDigitRun(reading) > kMaxDigitRun) {
        return {};
    }
    std::lock_guard<std::mutex> lock(mutex_);
    anthy_context_t context = ctx(context_);
    std::vector<std::u32string> found;
    auto add = [&found](std::u32string text) {
        if (!text.empty() && !hasStraySmallKana(text) && std::find(found.begin(), found.end(), text) == found.end()) {
            found.push_back(std::move(text));
        }
    };
    if (anthy_set_string(context, toU8(reading).c_str()) != 0) {
        return {};
    }
    std::u32string joined;
    int own = segmentCount(context);
    for (int i = 0; i < own; i++) {
        joined += segmentText(context, i, 0);
    }
    add(joined);
    for (size_t guard = reading.size() + 1; segmentCount(context) > 1 && guard > 0; guard--) {
        anthy_resize_segment(context, 0, 1);
    }
    if (segmentCount(context) < 1) {
        return {};
    }
    struct anthy_segment_stat segment {};
    anthy_get_segment_stat(context, 0, &segment);
    for (int k = 0; k < segment.nr_candidate && found.size() < limit; k++) {
        add(segmentText(context, 0, k));
    }
    return found;
}
} // namespace llmime::conversion
