#include "http-client.h"
#include "char-kinds.h"
#include "committed-text.h"
#include "corrections.h"
#include "live-conversion.h"
#include "prediction-tail.h"
#include "romaji.h"
#include "slm-ime-config.h"
#include <fcitx-config/iniparser.h>
#include <fcitx-utils/log.h>
#include <fcitx/addonfactory.h>
#include <fstream>
#include <fcitx/addonmanager.h>
#include <fcitx/inputcontext.h>
#include <fcitx/inputmethodengine.h>
#include <fcitx/inputpanel.h>
#include <fcitx/instance.h>
#include <fcitx/candidatelist.h>
#include <fcitx-utils/event.h>
#include <fcitx-utils/eventdispatcher.h>
#include <fcitx-utils/inputbuffer.h>
#include <fcitx-utils/key.h>
#include <algorithm>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <map>
#include <functional>
#include <memory>
#include <mutex>
#include <optional>
#include <set>
#include <string>
#include <thread>
#include <vector>

namespace {

using namespace fcitx;
using namespace llmime;
using json = nlohmann::json;

// Segment from the daemon's /api/segment-convert response
struct Segment {
    std::string reading;
    std::vector<std::string> candidates;
    int selectedIndex = 0;
    bool llmFetched = false;
    // While the candidates of one kanji are shown (SingleKanji): the candidates and the selection to go back to
    bool singleKanji = false;
    std::vector<std::string> allCandidates;
    int allSelectedIndex = 0;
};

// The address of the conversion daemon
constexpr const char *kDaemonUrl = "http://localhost:8190";

// The requests the engine makes on its own, not for a key (the live conversion, the conversion of the head of a
// prediction, the candidates fetched ahead), carry "background" with the name of their kind: the server takes the
// requests of the keys before them, and of a kind keeps only the newest waiting, answering an older one
// {"superseded":true} at once. A server older than this ignores the mark.
static bool isSuperseded(const nlohmann::json &resp) {
    return resp.is_object() && resp.contains("superseded") && resp["superseded"].is_boolean() &&
           resp["superseded"].get<bool>();
}

// The number of candidates on one page of the candidate list
constexpr int kPageSize = 9;

// Takes the candidates of a bunsetsu from the daemon's /api/segment-candidates answer. The text shown for the bunsetsu
// comes first, so that it stays what it is; then the candidates in the order the model gives them after the text
// before the bunsetsu, so that the next candidate is the model's best other one; then the candidates it does not have.
// The candidate list is shown only after this (updateConversionDisplay): the list the user sees is the list the keys
// act on.
static void takeCandidates(Segment &seg, const nlohmann::json &resp) {
    if (!resp.contains("candidates")) {
        return;
    }
    std::string selected = seg.candidates.empty() ? "" : seg.candidates[seg.selectedIndex];
    std::vector<std::string> ordered;
    std::set<std::string> seen;
    if (!selected.empty()) {
        ordered.push_back(selected);
        seen.insert(selected);
    }
    for (auto &c : resp["candidates"]) {
        std::string val = c.get<std::string>();
        if (seen.insert(val).second) {
            ordered.push_back(val);
        }
    }
    for (auto &val : seg.candidates) {
        if (seen.insert(val).second) {
            ordered.push_back(val);
        }
    }
    seg.candidates = ordered;
    seg.selectedIndex = 0;
}

// A candidate for the candidate list UI
class LlmImeEngine;

// A prediction in the list under the reading, or a continuation of the text committed: clicking it commits it, as
// Tab does for the one chosen
class PredictionWord : public CandidateWord {
public:
    PredictionWord(LlmImeEngine *engine, Text text, int index, bool continuation = false)
        : CandidateWord(std::move(text)), engine_(engine), index_(index), continuation_(continuation) {}

    void select(InputContext *ic) const override;

private:
    LlmImeEngine *engine_;
    int index_;
    bool continuation_;
};

class LlmCandidate : public CandidateWord {
public:
    LlmCandidate(Text text, int segIndex, int candIndex)
        : CandidateWord(std::move(text)), segIndex_(segIndex),
          candIndex_(candIndex) {}

    void select(InputContext * /*ic*/) const override {}

    int segIndex() const { return segIndex_; }
    int candIndex() const { return candIndex_; }

private:
    int segIndex_;
    int candIndex_;
};

class LlmImeState : public InputContextProperty {
public:
    // Romaji input buffer (user types ASCII, we convert to hiragana)
    fcitx::InputBuffer buffer_{
        fcitx::InputBufferOption::AsciiOnly};
    // Segments after conversion
    std::vector<Segment> segments_;
    // Currently active segment index
    int activeSegment_ = 0;
    // Whether we are in conversion mode (showing segments)
    bool converting_ = false;
    // Counts the conversions, so that an answer fetched in the background for an earlier one is dropped
    unsigned conversionId_ = 0;
    // Whether current conversion was initiated by LLM (Ctrl+Enter)
    bool llmMode_ = false;
    // Full hiragana string (for re-segmentation)
    std::string fullHiragana_;
    // Text before the cursor when the conversion started (sent with every request of this conversion)
    std::string textBefore_;
    // What the server offered when the conversion started: each bunsetsu with its first candidate
    std::vector<Choice> offered_;
    // The text committed in this input context (the last characters). It stands for the text before the cursor
    // when the application does not tell it, and Ctrl+Shift+Insert takes the last commit back from its end.
    std::string committed_;
    // The last commit of a conversion, with the conversion as it was just before the commit, so that
    // Ctrl+Shift+Insert can show it again. It is forgotten at the next key, at a reset and at the next commit.
    struct LastCommit {
        bool valid = false;
        std::string text;
        std::vector<Segment> segments;
        int activeSegment = 0;
        bool llmMode = false;
        std::string fullHiragana;
        std::string textBefore;
        std::vector<Choice> offered;
        std::chrono::steady_clock::time_point at;  // when it was committed
    };
    LastCommit lastCommit_;
    // The bunsetsu of the last commit, sent to be learned only when the user goes on: a commit that is taken back,
    // or erased with BackSpace right after it, was a mistake and is not learned.
    struct PendingRecord {
        bool valid = false;
        std::string input;
        std::string output;
        std::vector<Choice> offered;
        std::vector<Choice> committed;
        size_t erased = 0;  // characters erased from its end since
    };
    PendingRecord pendingRecord_;

    // Live conversion: the conversion of the start of the reading, shown in its place; how long the reading was when
    // it was last asked for, and what it was; whether an answer is still to come
    LiveConversion live_;
    size_t liveAskedAt_ = 0;
    std::string liveAskedFor_;
    bool liveAsking_ = false;
    // The timer of the pause after the last key (LiveConversionPauseMs), for the reading it was set for; whether it
    // ran out while another conversion was being asked for, the reading then being asked for when that answer comes
    std::unique_ptr<fcitx::EventSourceTime> livePause_;
    std::string livePauseFor_;
    bool livePausePending_ = false;

    // The keys wait here while the model computes an answer one of them needs, and are handled in order when it
    // comes. The answers of the key being handled, by request.
    bool waiting_ = false;
    unsigned waitId_ = 0;  // counts the waits, so that an answer for a wait given up (reset) is dropped
    std::deque<Key> queued_;
    std::map<std::string, std::optional<nlohmann::json>> answers_;
};

class LlmImeEngine : public InputMethodEngineV2 {
public:
    LlmImeEngine(Instance *instance)
        : instance_(instance),
          httpClient_(kDaemonUrl),
          predictClient_(kDaemonUrl),
          factory_([this](InputContext &ic) {
              return new LlmImeState();
          }) {
        instance->inputContextManager().registerProperty("llmImeState",
                                                          &factory_);
        dispatcher_.attach(&instance->eventLoop());
        watchCursor(instance);
        reloadConfig();
    }

    // Waits for the work still running on other threads: it uses the engine.
    ~LlmImeEngine() override {
        std::unique_lock<std::mutex> lock(backgroundMutex_);
        backgroundDone_.wait(lock, [this] { return backgroundRunning_ == 0; });
    }

    // The configuration: the key binding profile and the keys of the Custom profile
    // The list of keys always holds the keys in effect. Read from the file, a profile other than Custom gives its
    // keys to the list.
    void reloadConfig() override {
        readAsIni(config_, kConfigFile);
        if (*config_.profile != KeyProfile::Custom) {
            takeKeysOf(*config_.profile);
        }
        applyKeys();
    }
    const Configuration *getConfig() const override { return &config_; }
    // Saved from the configuration tool: a profile just chosen puts its keys into the list; keys changed by hand
    // under a profile make it Custom.
    void setConfig(const RawConfig &raw) override {
        KeyProfile before = *config_.profile;
        config_.load(raw, true);
        KeyProfile now = *config_.profile;
        if (now != KeyProfile::Custom) {
            if (now != before) {
                takeKeysOf(now);
            } else if (!configHasKeysOf(config_, now)) {
                config_.profile.setValue(KeyProfile::Custom);
            }
        }
        safeSaveAsIni(config_, kConfigFile);
        applyKeys();
    }
    void takeKeysOf(KeyProfile profile) { configTakeKeysOf(config_, profile); }

    // The model never runs on this thread, which handles the keys of every application: a key that needs an answer
    // of the model waits for it, and the keys typed meanwhile wait behind it (see handleOrWait).
    void keyEvent(const InputMethodEntry & /*entry*/, KeyEvent &event) override {
        auto *ic = event.inputContext();
        auto *state = ic->propertyFor(&factory_);
        if (state->waiting_ || !state->queued_.empty()) {
            if (!event.isRelease()) {
                state->queued_.push_back(event.key());
            }
            event.filterAndAccept();
            return;
        }
        if (!handleOrWait(ic, state, event)) {
            state->queued_.push_back(event.key());
            event.filterAndAccept();
        }
    }

    void handleKey(InputContext *ic, LlmImeState *state, KeyEvent &event) {
        // The take-back key (Ctrl+Shift+Insert) right after a commit takes the commit back; any other key forgets the
        // commit.
        // The key never goes to the application, even when there is nothing to take back, because the applications
        // bind keys like it to deletions (Emacs: Ctrl+BackSpace and Ctrl+Shift+BackSpace delete a word and a line).
        if (!event.isRelease()) {
            auto key = event.key();
            if (is(key, Action::TakeBack)) {
                if (state->lastCommit_.valid && !state->converting_ && state->buffer_.size() == 0 &&
                    continuationCandidates_.empty() && takeBackLastCommit(ic, state)) {
                    state->pendingRecord_.valid = false;
                }
                state->lastCommit_.valid = false;
                event.filterAndAccept();
                return;
            }
            if ((key.check(Key(FcitxKey_Return)) || key.check(Key(FcitxKey_KP_Enter))) && !state->converting_ &&
                state->buffer_.size() == 0 && continuationCandidates_.empty()) {
                // Enter goes to the application (it sends the message): what was committed is forgotten
                state->committed_ = committedAfterBareEnter(state->committed_);
            }
            if (!key.isModifier()) {
                state->lastCommit_.valid = false;
                if (key.check(Key(FcitxKey_BackSpace)) && state->pendingRecord_.valid && !state->converting_ &&
                    state->buffer_.size() == 0 && continuationCandidates_.empty()) {
                    state->pendingRecord_.erased++;
                } else {
                    sendRecord(ic, state);
                }
            }
        }

        // Handle continuation candidates FIRST (before anything else)
        if (!continuationCandidates_.empty() && !event.isRelease()) {
            auto key = event.key();
            if (key.check(Key(FcitxKey_Down))) {
                continuationIndex_ = (continuationIndex_ + 1) % (int)continuationCandidates_.size();
                showContinuationWithSelection(ic);
                event.filterAndAccept();
                return;
            }
            if (key.check(Key(FcitxKey_Up))) {
                continuationIndex_ = (continuationIndex_ <= 0)
                    ? (int)continuationCandidates_.size() - 1 : continuationIndex_ - 1;
                showContinuationWithSelection(ic);
                event.filterAndAccept();
                return;
            }
            if (key.check(Key(FcitxKey_Return)) || key.check(Key(FcitxKey_Tab))) {
                commitContinuation(ic, continuationIndex_);
                event.filterAndAccept();
                return;
            }
            if (key.check(Key(FcitxKey_Escape))) {
                continuationCandidates_.clear();
                continuationIndex_ = 0;
                auto &panel = ic->inputPanel();
                panel.reset();
                ic->updateUserInterface(UserInterfaceComponent::InputPanel);
                event.filterAndAccept();
                return;
            }
            // Any other key -> dismiss continuation and process normally
            continuationCandidates_.clear();
            continuationIndex_ = 0;
            auto &panel = ic->inputPanel();
            panel.reset();
            ic->updateUserInterface(UserInterfaceComponent::InputPanel);
        }

        if (state->converting_) {
            handleConvertingKey(ic, state, event);
        } else {
            handleInputKey(ic, state, event);
        }
    }

    // Switching to another input method (the trigger key turning the IME off, among others) commits what is shown,
    // as Enter does, instead of throwing it away; reset then clears the rest
    void deactivate(const InputMethodEntry &entry, InputContextEvent &event) override {
        if (event.type() == EventType::InputContextSwitchInputMethod) {
            auto *ic = event.inputContext();
            auto *state = ic->propertyFor(&factory_);
            if (state->converting_) {
                commitConversion(ic, state);
            } else if (state->buffer_.size() != 0) {
                commitReading(ic, state);
            }
        }
        reset(entry, event);
    }

    void reset(const InputMethodEntry & /*entry*/,
               InputContextEvent &event) override {
        auto *ic = event.inputContext();
        auto *state = ic->propertyFor(&factory_);
        // The keys waiting for the model are given up with the reading they were typed into
        state->waiting_ = false;
        state->waitId_++;
        state->queued_.clear();
        state->answers_.clear();
        resetState(ic, state);
        state->lastCommit_.valid = false;
        sendRecord(ic, state);
    }

    // A request of the model whose answer is not there yet. Not a std::exception, so that the handlers of failed
    // requests let it through up to handleOrWait.
    struct Waiting {
        std::string path;
        json request;
    };

    // The answer of the model to a request made while handling a key: the answer already fetched for this key,
    // or Waiting thrown to fetch it on another thread. A failed request throws std::runtime_error, as post() does.
    // Outside the handling of a key the request is made here.
    json ask(LlmImeState *state, const std::string &path, const json &request) {
        if (!handlingKey_) {
            return httpClient_.post(path, request);
        }
        auto it = state->answers_.find(path + request.dump());
        if (it == state->answers_.end()) {
            throw Waiting{path, request};
        }
        if (!it->second) {
            throw std::runtime_error("the conversion failed");
        }
        return *it->second;
    }

    // What a key may change before it finds that it needs the model, put back when it waits. The committed text and
    // the last commit are not in it: they change only after the model has answered.
    struct Conversion {
        std::string input;
        size_t cursor;
        std::vector<Segment> segments;
        int activeSegment;
        bool converting;
        unsigned conversionId;
        bool llmMode;
        std::string fullHiragana;
        std::string textBefore;
        std::vector<Choice> offered;
    };

    static Conversion conversionOf(LlmImeState *state) {
        return {state->buffer_.userInput(), state->buffer_.cursor(), state->segments_, state->activeSegment_,
                state->converting_, state->conversionId_, state->llmMode_, state->fullHiragana_,
                state->textBefore_, state->offered_};
    }

    static void restore(LlmImeState *state, Conversion c) {
        state->buffer_.clear();
        state->buffer_.type(c.input);
        state->buffer_.setCursor(c.cursor);
        state->segments_ = std::move(c.segments);
        state->activeSegment_ = c.activeSegment;
        state->converting_ = c.converting;
        state->conversionId_ = c.conversionId;
        state->llmMode_ = c.llmMode;
        state->fullHiragana_ = std::move(c.fullHiragana);
        state->textBefore_ = std::move(c.textBefore);
        state->offered_ = std::move(c.offered);
    }

    // Handles the key; false when it needs an answer of the model that is not there yet. The conversion is then as it
    // was before the key, the request runs on another thread, and the key is handled again from the start when the
    // answer comes (resume), with every answer fetched for it so far. A key that needs two answers waits twice.
    bool handleOrWait(InputContext *ic, LlmImeState *state, KeyEvent &event) {
        Conversion before = conversionOf(state);
        handlingKey_ = true;
        try {
            handleKey(ic, state, event);
            handlingKey_ = false;
            state->answers_.clear();
            return true;
        } catch (Waiting &w) {
            handlingKey_ = false;
            restore(state, std::move(before));
            state->waiting_ = true;
            unsigned id = ++state->waitId_;
            std::string name = w.path + w.request.dump();
            auto ref = ic->watch();
            runInBackground([this, ref, id, name, w = std::move(w)]() {
                std::optional<json> answer;
                try {
                    answer = httpClient_.post(w.path, w.request);
                } catch (const std::exception &) {
                    // answered as failed: the key then does what it does when the conversion fails
                }
                dispatcher_.schedule([this, ref, id, name, answer = std::move(answer)]() {
                    auto *ic = ref.get();
                    if (ic == nullptr) {
                        return;
                    }
                    auto *state = ic->propertyFor(&factory_);
                    if (!state->waiting_ || state->waitId_ != id) {
                        return;
                    }
                    state->waiting_ = false;
                    state->answers_[name] = std::move(answer);
                    resume(ic, state);
                });
            });
            return false;
        }
    }

    // Handles the keys that waited, in order, until one of them waits again. A key the engine does not take goes to
    // the application, as it would have gone when it was typed.
    void resume(InputContext *ic, LlmImeState *state) {
        while (!state->queued_.empty()) {
            Key key = state->queued_.front();
            KeyEvent event(ic, key, false);
            if (!handleOrWait(ic, state, event)) {
                return;
            }
            state->queued_.pop_front();
            if (!event.filtered()) {
                ic->forwardKey(key, false);
                ic->forwardKey(key, true);
            }
        }
    }


private:
    void handleInputKey(InputContext *ic, LlmImeState *state,
                        KeyEvent &event) {
        if (event.isRelease()) return;
        auto key = event.key();


        // Ctrl+Tab with empty buffer -> request LLM continuation (async)
        if (key.check(Key(FcitxKey_Tab, KeyState::Ctrl)) && state->buffer_.size() == 0) {
            fetchContinuationAsync(ic);
            event.filterAndAccept();
            return;
        }

        // Tab with empty buffer -> accept first/current continuation candidate
        if (key.check(Key(FcitxKey_Tab)) && state->buffer_.size() == 0) {
            if (!continuationCandidates_.empty()) {
                commitContinuation(ic, continuationIndex_);
                event.filterAndAccept();
                return;
            }
        }

        if (state->buffer_.size() == 0) {
            // Without a reading the operations below do nothing and their keys go to the application; a letter
            // starts the reading
            typeLetter(ic, state, key, event);
            return;
        }

        // While the predictions of the reading typed so far are shown, Down and Up choose one and Tab commits it;
        // after Down or Up, Return commits the one chosen too (before, Return commits the reading as it is).
        // A romaji consonant still pending is not part of the reading they are for. A prediction found from the tail
        // of the reading is committed after the conversion of the head: until it has come, Tab does nothing, and
        // Return commits the reading as it is.
        if (!predictions_.empty() && predictionsFor_ == completeKana(romajiToHiragana(state->buffer_.userInput()))) {
            int n = static_cast<int>(predictions_.size());
            if (key.check(Key(FcitxKey_Down)) || key.check(Key(FcitxKey_Up))) {
                predictionIndex_ = (predictionIndex_ + (key.check(Key(FcitxKey_Down)) ? 1 : n - 1)) % n;
                predictionChosen_ = true;
                updatePreedit(ic, state);
                event.filterAndAccept();
                return;
            }
            if (key.check(Key(FcitxKey_Tab)) ||
                (predictionChosen_ && predictionIsReady(predictionIndex_) && key.check(Key(FcitxKey_Return)))) {
                commitPrediction(ic, predictionIndex_);
                event.filterAndAccept();
                return;
            }
        }

        // The model's conversion of the whole reading
        if (is(key, Action::ModelConvert)) {
            startLlmConversion(ic, state);
            event.filterAndAccept();
            return;
        }

        // Start the conversion
        if (is(key, Action::Convert)) {
            startConversion(ic, state);
            event.filterAndAccept();
            return;
        }

        // The whole reading in another kind of characters (F6 to F10)
        if (auto kind = kindAction(key)) {
            startKindConversion(ic, state, *kind);
            event.filterAndAccept();
            return;
        }

        // Commit the reading as hiragana
        if (is(key, Action::Commit)) {
            commitReading(ic, state);
            event.filterAndAccept();
            return;
        }

        // Forget the reading
        if (is(key, Action::Cancel)) {
            resetState(ic, state);
            event.filterAndAccept();
            return;
        }

        // Cursor keys edit the reading before the conversion: one kana left or right, the ends, and the kana after the cursor
        {
            const std::string input = state->buffer_.userInput();
            const size_t cursor = state->buffer_.cursor();
            bool handled = true;
            if (is(key, Action::CaretLeft)) {
                state->buffer_.setCursor(movedByOneKana(input, cursor, -1));
            } else if (is(key, Action::CaretRight)) {
                state->buffer_.setCursor(movedByOneKana(input, cursor, +1));
            } else if (is(key, Action::CaretFirst)) {
                state->buffer_.setCursor(0);
            } else if (is(key, Action::CaretLast)) {
                state->buffer_.setCursor(input.size());
            } else if (is(key, Action::Delete)) {
                if (cursor < input.size()) {
                    state->buffer_.erase(cursor, movedByOneKana(input, cursor, +1));
                }
            } else {
                handled = false;
            }
            if (handled) {
                updatePreedit(ic, state);
                event.filterAndAccept();
                return;
            }
        }

        // Delete the kana before the cursor
        if (is(key, Action::Backspace)) {
            state->buffer_.backspace();
            updatePreedit(ic, state);
            event.filterAndAccept();
            return;
        }

        typeLetter(ic, state, key, event);
    }

    // A printable ASCII key without modifiers: it goes into the reading
    static bool isLetter(const Key &key) {
        if (!key.isSimple() || key.hasModifier()) return false;
        auto ch = Key::keySymToUnicode(key.sym());
        return ch > 0 && ch < 128;
    }

    void typeLetter(InputContext *ic, LlmImeState *state, const Key &key, KeyEvent &event) {
        if (isLetter(key)) {
            state->buffer_.type(Key::keySymToUnicode(key.sym()));
            updatePreedit(ic, state);
            event.filterAndAccept();
        }
    }

    void handleConvertingKey(InputContext *ic, LlmImeState *state,
                             KeyEvent &event) {
        if (event.isRelease()) return;
        auto key = event.key();

        // The model's conversion of the whole reading
        if (is(key, Action::ModelConvert)) {
            startLlmConversion(ic, state);
            event.filterAndAccept();
            return;
        }

        // Commit the conversion
        if (is(key, Action::Commit)) {
            commitConversion(ic, state);
            event.filterAndAccept();
            return;
        }

        // The active bunsetsu in another kind of characters (F6 to F10)
        if (auto kind = kindAction(key)) {
            applyKind(state, state->activeSegment_, *kind);
            updateConversionDisplay(ic, state);
            event.filterAndAccept();
            return;
        }

        // Next candidate, or after the last one of the model's conversion the conversion in bunsetsu
        if (is(key, Action::NextCandidate)) {
            auto &seg = state->segments_[state->activeSegment_];
            if (state->llmMode_) {
                // In LLM mode: cycle through LLM candidates, then switch to Mozc
                if (seg.selectedIndex < (int)seg.candidates.size() - 1) {
                    seg.selectedIndex++;
                    updateConversionDisplay(ic, state);
                } else {
                    // LLM candidates exhausted -> switch to Mozc conversion
                    startConversion(ic, state);
                }
            } else {
                // In Mozc mode: normal candidate cycling
                if (!seg.llmFetched) {
                    fetchLlmCandidates(state);
                }
                if (seg.selectedIndex < (int)seg.candidates.size() - 1) {
                    seg.selectedIndex++;
                } else {
                    seg.selectedIndex = 0;
                }
                updateConversionDisplay(ic, state);
            }
            event.filterAndAccept();
            return;
        }

        // Back to the reading; from the candidates of one kanji, back to all the candidates first
        if (is(key, Action::BackToReading) && state->segments_[state->activeSegment_].singleKanji) {
            leaveSingleKanji(state->segments_[state->activeSegment_]);
            updateConversionDisplay(ic, state);
            event.filterAndAccept();
            return;
        }
        if (is(key, Action::BackToReading)) {
            state->converting_ = false;
            updatePreedit(ic, state);
            event.filterAndAccept();
            return;
        }

        // Make the active bunsetsu longer (the next one shorter)
        if (is(key, Action::ExpandSegment)) {
            resizeSegment(ic, state, +1);
            event.filterAndAccept();
            return;
        }

        // Make the active bunsetsu shorter (the next one longer)
        if (is(key, Action::ShrinkSegment)) {
            resizeSegment(ic, state, -1);
            event.filterAndAccept();
            return;
        }

        // Move to another bunsetsu
        int last = (int)state->segments_.size() - 1;
        int target = is(key, Action::NextSegment)    ? std::min(state->activeSegment_ + 1, last)
                     : is(key, Action::PrevSegment)  ? std::max(state->activeSegment_ - 1, 0)
                     : is(key, Action::FirstSegment) ? 0
                     : is(key, Action::LastSegment)  ? last
                                                     : -1;
        if (target >= 0) {
            if (target != state->activeSegment_) {
                state->activeSegment_ = target;
                updateConversionDisplay(ic, state);
                prefetchCandidates(ic, state);
            }
            event.filterAndAccept();
            return;
        }

        // The next or the previous page of the candidate list: its first candidate is selected
        if (is(key, Action::NextPage) || is(key, Action::PrevPage)) {
            auto &seg = state->segments_[state->activeSegment_];
            if (!listShown(state)) {
                fetchLlmCandidates(state);
            } else {
                int page = seg.selectedIndex / kPageSize + (is(key, Action::NextPage) ? 1 : -1);
                int pages = ((int)seg.candidates.size() + kPageSize - 1) / kPageSize;
                if (page >= 0 && page < pages) {
                    seg.selectedIndex = page * kPageSize;
                }
            }
            updateConversionDisplay(ic, state);
            event.filterAndAccept();
            return;
        }

        // The candidates of one kanji, and back to all of them
        if (is(key, Action::SingleKanji)) {
            auto &seg = state->segments_[state->activeSegment_];
            if (seg.singleKanji) {
                leaveSingleKanji(seg);
            } else {
                if (!listShown(state)) {
                    fetchLlmCandidates(state);
                }
                std::vector<std::string> kanji;
                for (auto &c : singleKanjiOf(state, state->activeSegment_)) {
                    if (isOneKanji(c) && std::find(kanji.begin(), kanji.end(), c) == kanji.end()) {
                        kanji.push_back(c);
                    }
                }
                if (!kanji.empty()) {
                    seg.allCandidates = seg.candidates;
                    seg.allSelectedIndex = seg.selectedIndex;
                    seg.candidates = std::move(kanji);
                    seg.selectedIndex = 0;
                    seg.singleKanji = true;
                }
            }
            updateConversionDisplay(ic, state);
            event.filterAndAccept();
            return;
        }

        // Previous candidate
        if (is(key, Action::PrevCandidate)) {
            auto &seg = state->segments_[state->activeSegment_];
            if (!listShown(state)) {
                fetchLlmCandidates(state);
                updateConversionDisplay(ic, state);
            } else if (seg.selectedIndex > 0) {
                seg.selectedIndex--;
                updateConversionDisplay(ic, state);
            }
            event.filterAndAccept();
            return;
        }

        // Number keys 1-9 -> select candidate directly
        for (int n = 1; n <= 9; n++) {
            if (key.check(Key(static_cast<KeySym>(FcitxKey_1 + n - 1)))) {
                auto &seg = state->segments_[state->activeSegment_];
                if (!listShown(state)) {
                    // No list on the screen yet: show it, and let the user choose from what is shown
                    fetchLlmCandidates(state);
                    updateConversionDisplay(ic, state);
                } else {
                    // The number on the page shown: the page is the one of the selected candidate
                    int index = seg.selectedIndex / kPageSize * kPageSize + n - 1;
                    if (index < (int)seg.candidates.size()) {
                        seg.selectedIndex = index;
                        updateConversionDisplay(ic, state);
                    }
                }
                event.filterAndAccept();
                return;
            }
        }

        // A letter commits the conversion and starts the next reading. Given back to the application instead, the
        // letter would be put before the conversion, which is still not committed.
        if (isLetter(key)) {
            commitConversion(ic, state);
            typeLetter(ic, state, key, event);
        }
    }

    // Resize the active segment by moving the boundary by 'delta' characters.
    // delta > 0: extend active segment (take chars from next segment)
    // delta < 0: shrink active segment (give chars to next segment)
    void resizeSegment(InputContext *ic, LlmImeState *state, int delta) {
        int idx = state->activeSegment_;
        if (idx >= (int)state->segments_.size()) return;

        auto &cur = state->segments_[idx];
        size_t curLen = utf8CharCount(cur.reading);

        if (delta > 0) {
            // Extend: take one char from next segment
            if (idx + 1 >= (int)state->segments_.size()) return;
            auto &next = state->segments_[idx + 1];
            size_t nextLen = utf8CharCount(next.reading);
            if (nextLen <= 1) {
                // Next segment would become empty; merge it entirely
                cur.reading += next.reading;
                state->segments_.erase(state->segments_.begin() + idx + 1);
            } else {
                // Move one char from next to current
                std::string movedChar = utf8Substr(next.reading, 0, 1);
                std::string remaining = utf8Substr(next.reading, 1, nextLen - 1);
                cur.reading += movedChar;
                next.reading = remaining;
            }
        } else {
            // Shrink: give one char to next segment
            if (curLen <= 1) return; // Can't shrink further
            std::string movedChar = utf8Substr(cur.reading, curLen - 1, 1);
            cur.reading = utf8Substr(cur.reading, 0, curLen - 1);

            if (idx + 1 < (int)state->segments_.size()) {
                // Prepend to next segment
                state->segments_[idx + 1].reading =
                    movedChar + state->segments_[idx + 1].reading;
            } else {
                // Create new segment after current
                Segment newSeg;
                newSeg.reading = movedChar;
                newSeg.candidates.push_back(movedChar);
                state->segments_.insert(
                    state->segments_.begin() + idx + 1, std::move(newSeg));
            }
        }

        // Re-convert the active segment with its new reading, then everything after it
        reconvertSegment(state, idx);
        reconvertRest(state, idx);
        updateConversionDisplay(ic, state);
    }

    // Fetch LLM candidates for the active segment (blocking, called on first Space)
    void fetchLlmCandidates(LlmImeState *state) {
        int idx = state->activeSegment_;
        if (idx < 0 || idx >= (int)state->segments_.size()) return;
        auto &seg = state->segments_[idx];
        seg.llmFetched = true;

        try {
            std::string context = state->textBefore_;
            for (int i = 0; i < idx; i++) {
                auto &s = state->segments_[i];
                context += s.candidates[s.selectedIndex];
            }

            json req = {{"input", seg.reading}, {"context", context}, {"n", 5}};
            json resp = ask(state, "/api/segment-candidates", req);
            takeCandidates(seg, resp);
        } catch (const std::exception &) {
            // LLM fetch failed; keep existing Mozc candidates
        }
    }

    // Fetches the candidates of the active bunsetsu in the background, so that the first Space finds them in order.
    // The answer is taken on the main thread, and only if the conversion and the reading of the bunsetsu are the
    // same and its candidates were not fetched meanwhile. One fetch runs at a time: the server answers one request
    // after another, so fetches asked for while moving across the bunsetsu would otherwise queue up, and the one the
    // user waits for would come after all of them (0.8 s behind six). A fetch asked for while one runs is made when it
    // ends, for the bunsetsu active then; the bunsetsu passed by in between are not fetched.
    void prefetchCandidates(InputContext *ic, LlmImeState *state) {
        int idx = state->activeSegment_;
        if (!state->converting_ || idx < 0 || idx >= (int)state->segments_.size() ||
            state->segments_[idx].llmFetched) {
            return;
        }
        if (prefetching_) {
            prefetchNext_ = ic->watch();
            return;
        }
        prefetching_ = true;
        std::string context = state->textBefore_;
        for (int i = 0; i < idx; i++) {
            auto &s = state->segments_[i];
            context += s.candidates[s.selectedIndex];
        }
        std::string reading = state->segments_[idx].reading;
        unsigned id = state->conversionId_;
        auto ref = ic->watch();
        runInBackground([this, ref, idx, reading, context, id]() {
            std::optional<json> resp;
            try {
                llm_ime::HttpClient client(kDaemonUrl);
                resp = client.post("/api/segment-candidates",
                                   {{"input", reading}, {"context", context}, {"n", 5}, {"background", "candidates"}});
                if (isSuperseded(*resp)) {
                    resp.reset();  // the first Space fetches them then
                }
            } catch (const std::exception &) {
                // the first Space fetches them then
            }
            dispatcher_.schedule([this, ref, idx, reading, id, resp = std::move(resp)]() {
                prefetching_ = false;
                auto *ic = ref.get();
                if (ic && resp) {
                    auto *state = ic->propertyFor(&factory_);
                    if (state->conversionId_ == id && idx < (int)state->segments_.size()) {
                        auto &seg = state->segments_[idx];
                        if (!seg.llmFetched && seg.reading == reading) {
                            takeCandidates(seg, *resp);
                            seg.llmFetched = true;
                            if (state->converting_ && state->activeSegment_ == idx) {
                                updateConversionDisplay(ic, state);
                            }
                        }
                    }
                }
                if (auto *next = prefetchNext_.get()) {
                    prefetchNext_.unwatch();
                    prefetchCandidates(next, next->propertyFor(&factory_));
                }
            });
        });
    }

    // Re-fetch candidates for a segment after its reading changed
    void reconvertSegment(LlmImeState *state, int segIdx) {
        if (segIdx < 0 || segIdx >= (int)state->segments_.size()) return;
        auto &seg = state->segments_[segIdx];

        try {
            // Build context from the text before the cursor and the preceding segments
            std::string context = state->textBefore_;
            for (int i = 0; i < segIdx; i++) {
                auto &s = state->segments_[i];
                context += s.candidates[s.selectedIndex];
            }

            json req = {{"input", seg.reading}, {"context", context}, {"n", 5}};
            json resp = ask(state, "/api/segment-candidates", req);

            if (resp.contains("candidates")) {
                seg.candidates.clear();
                for (auto &c : resp["candidates"]) {
                    seg.candidates.push_back(c.get<std::string>());
                }
            }
            if (seg.candidates.empty()) {
                seg.candidates.push_back(seg.reading);
            }
            seg.selectedIndex = 0;
            seg.llmFetched = true;   // the model's candidates after the text before it: the list can be shown
            seg.singleKanji = false;
        } catch (const std::exception &) {
            // Keep reading as sole candidate on error
            seg.candidates.clear();
            seg.candidates.push_back(seg.reading);
            seg.selectedIndex = 0;
        }
    }

    // Convert again everything after segment 'idx', in one request. The text before the cursor is what the
    // conversion started with plus what was chosen up to and including segment 'idx'. After a border was moved
    // the segments behind it begin where the user put the border, often inside a word, and the model converts
    // them better as one stretch of reading, which it cuts into bunsetsu itself, than one segment at a time.
    // The segments made here are the server's offer, not the user's choice, so they are added to offered_.
    void reconvertRest(LlmImeState *state, int idx) {
        if (idx + 1 >= (int)state->segments_.size()) return;
        std::string rest;
        for (int i = idx + 1; i < (int)state->segments_.size(); i++) {
            rest += state->segments_[i].reading;
        }
        std::string context = state->textBefore_;
        for (int i = 0; i <= idx; i++) {
            auto &s = state->segments_[i];
            context += s.candidates[s.selectedIndex];
        }

        try {
            json req = {{"input", rest}, {"n", 5}};
            if (!context.empty()) {
                req["context"] = context;
            }
            json resp = ask(state, "/api/segment-convert", req);
            if (!resp.contains("segments")) return;

            std::vector<Segment> fresh;
            std::string joined;
            for (auto &segJson : resp["segments"]) {
                Segment s;
                s.reading = segJson.value("reading", "");
                if (segJson.contains("candidates")) {
                    for (auto &c : segJson["candidates"]) {
                        s.candidates.push_back(c.get<std::string>());
                    }
                }
                if (s.reading.empty()) return;
                if (s.candidates.empty()) {
                    s.candidates.push_back(s.reading);
                }
                joined += s.reading;
                fresh.push_back(std::move(s));
            }
            // Use the answer only if its segments are exactly the reading that was asked for
            if (fresh.empty() || joined != rest) return;

            state->segments_.erase(state->segments_.begin() + idx + 1, state->segments_.end());
            for (auto &s : fresh) {
                state->offered_.push_back({s.reading, s.candidates.front()});
                state->segments_.push_back(std::move(s));
            }
        } catch (const std::exception &) {
            // Keep the segments as they are
        }
    }

    // Byte offset of the n-th UTF-8 character of s (s.size() if s has fewer characters)
    static size_t byteOffsetOfChar(const std::string &s, size_t n) {
        size_t i = 0;
        while (n > 0 && i < s.size()) {
            unsigned char c = s[i];
            i += c < 0x80 ? 1 : c < 0xE0 ? 2 : c < 0xF0 ? 3 : 4;
            n--;
        }
        return std::min(i, s.size());
    }

    // How many characters before the cursor are read from the application or kept from the commits. The server
    // gives the model the last -Dmodel.contextChars of them (the context_chars file of the model), at most this many.
    static constexpr size_t kContextChars = 100;

    // Get the last `maxChars` characters before the cursor from the input context, so that the conversion can use
    // what the user has already written
    std::string getSurroundingContext(InputContext *ic, size_t maxChars = kContextChars) {
        if (ic->capabilityFlags().test(CapabilityFlag::SurroundingText)) {
            auto &st = ic->surroundingText();
            if (st.isValid()) {
                const std::string &text = st.text();
                // cursor() counts characters, not bytes
                std::string before = text.substr(0, byteOffsetOfChar(text, st.cursor()));
                size_t chars = utf8CharCount(before);
                if (chars > maxChars) {
                    before = before.substr(byteOffsetOfChar(before, chars - maxChars));
                }
                return before;
            }
        }
        return "";
    }

    // Number of characters of committed text kept for each input context
    static constexpr size_t kCommittedChars = kContextChars;

    // Whether the application tells the text around the cursor
    static bool tellsSurroundingText(InputContext *ic) {
        return ic->capabilityFlags().test(CapabilityFlag::SurroundingText) && ic->surroundingText().isValid();
    }

    // The text before the cursor for a conversion: what the application tells, or, when it tells nothing,
    // the text committed in this input context
    std::string textBeforeCursor(InputContext *ic, LlmImeState *state) {
        if (isPrivate(ic)) {
            return "";
        }
        return tellsSurroundingText(ic) ? getSurroundingContext(ic) : state->committed_;
    }

    // A password field, or a field the application marks as sensitive: what is typed there is not learned, not kept
    // as the text before the cursor, and not read from the application.
    static bool isPrivate(InputContext *ic) {
        return ic->capabilityFlags().testAny(CapabilityFlag::PasswordOrSensitive);
    }

    static void rememberCommitted(InputContext *ic, LlmImeState *state, const std::string &text) {
        if (isPrivate(ic)) {
            return;
        }
        state->committed_ = appendCommitted(state->committed_, text, kCommittedChars);
    }

    // Take the last commit back (Ctrl+Shift+Insert right after it): delete the committed text in the application and
    // show the conversion again as it was just before the commit. False, and nothing is changed, when the text before
    // the cursor no longer ends with the commit.
    bool takeBackLastCommit(InputContext *ic, LlmImeState *state) {
        LlmImeState::LastCommit last = state->lastCommit_;
        state->lastCommit_.valid = false;
        const size_t chars = utf8CharCount(last.text);
        if (tellsSurroundingText(ic)) {
            if (!endsWithText(getSurroundingContext(ic, chars), last.text)) {
                return false;
            }
            ic->deleteSurroundingText(-static_cast<int>(chars), static_cast<unsigned int>(chars));
        } else {
            // The application tells nothing: one BackSpace for each character
            for (size_t i = 0; i < chars; i++) {
                ic->forwardKey(Key(FcitxKey_BackSpace), false);
                ic->forwardKey(Key(FcitxKey_BackSpace), true);
            }
        }
        state->committed_ = withoutEnd(state->committed_, last.text);
        state->segments_ = std::move(last.segments);
        state->activeSegment_ = last.activeSegment;
        state->llmMode_ = last.llmMode;
        state->fullHiragana_ = std::move(last.fullHiragana);
        state->textBefore_ = std::move(last.textBefore);
        state->offered_ = std::move(last.offered);
        state->converting_ = true;
        updateConversionDisplay(ic, state);
        return true;
    }

    void startConversion(InputContext *ic, LlmImeState *state) {
        std::string hiragana = romajiToHiragana(state->buffer_.userInput());
        state->fullHiragana_ = hiragana;

        try {
            std::string context = textBeforeCursor(ic, state);
            state->textBefore_ = context;
            json req = {{"input", hiragana}, {"n", 5}};
            if (!context.empty()) {
                req["context"] = context;
            }
            json resp = ask(state, "/api/segment-convert", req);

            state->segments_.clear();
            state->activeSegment_ = 0;
            state->converting_ = true;
            state->conversionId_++;
            state->llmMode_ = false;

            if (resp.contains("segments")) {
                for (auto &segJson : resp["segments"]) {
                    Segment s;
                    s.reading = segJson.value("reading", "");
                    if (segJson.contains("candidates")) {
                        for (auto &c : segJson["candidates"]) {
                            s.candidates.push_back(c.get<std::string>());
                        }
                    }
                    if (s.candidates.empty()) {
                        s.candidates.push_back(s.reading);
                    }
                    state->segments_.push_back(std::move(s));
                }
            }

            // Fallback if no segments returned
            if (state->segments_.empty()) {
                Segment s;
                s.reading = hiragana;
                s.candidates.push_back(hiragana);
                state->segments_.push_back(std::move(s));
            }

            rememberOffered(state);
            updateConversionDisplay(ic, state);
            prefetchCandidates(ic, state);
        } catch (const std::exception &e) {
            // On error, just commit the hiragana
            ic->commitString(hiragana);
            resetState(ic, state);
        }
    }

    // LLM full-sentence conversion: send entire hiragana to /api/convert
    // and show result as a single segment with the LLM result as first candidate
    void startLlmConversion(InputContext *ic, LlmImeState *state) {
        std::string hiragana;
        if (state->converting_) {
            // Already in conversion mode: use stored hiragana
            hiragana = state->fullHiragana_;
        } else {
            hiragana = romajiToHiragana(state->buffer_.userInput());
        }
        state->fullHiragana_ = hiragana;

        try {
            std::string context = textBeforeCursor(ic, state);
            state->textBefore_ = context;
            json req = {{"input", hiragana}};
            if (!context.empty()) {
                req["context"] = context;
            }
            json resp = ask(state, "/api/convert", req);

            state->segments_.clear();
            state->activeSegment_ = 0;
            state->converting_ = true;
            state->llmMode_ = true;

            Segment s;
            s.reading = hiragana;

            // Read candidates array from response (multiple LLM results)
            if (resp.contains("candidates") && resp["candidates"].is_array()) {
                for (auto &c : resp["candidates"]) {
                    std::string val = c.get<std::string>();
                    if (!val.empty() && val != hiragana) {
                        s.candidates.push_back(val);
                    }
                }
            }
            // Fallback: use "output" field if candidates is empty
            if (s.candidates.empty() && resp.contains("output")) {
                std::string llmResult = resp["output"].get<std::string>();
                if (!llmResult.empty() && llmResult != hiragana) {
                    s.candidates.push_back(llmResult);
                }
            }
            // Raw hiragana as last fallback
            s.candidates.push_back(hiragana);
            state->segments_.push_back(std::move(s));

            rememberOffered(state);
            updateConversionDisplay(ic, state);
        } catch (const std::exception &) {
            // On error, fall back to normal Mozc conversion
            if (!state->converting_) {
                startConversion(ic, state);
            }
        }
    }

    // Remember what the server offered, to tell at commit time which bunsetsu the user changed.
    void rememberOffered(LlmImeState *state) {
        state->offered_.clear();
        for (auto &seg : state->segments_) {
            state->offered_.push_back({seg.reading, seg.candidates.front()});
        }
    }

    // Commits the reading as it is shown (with its live conversion, if any)
    void commitReading(InputContext *ic, LlmImeState *state) {
        std::string shown = shownReading(state);
        ic->commitString(shown);
        // The reading committed as it is (no conversion) is not kept as the text before the cursor
        if (!isPrivate(ic)) {
            state->committed_ = committedAfterReading(state->committed_, shown,
                                                      romajiToHiragana(state->buffer_.userInput()), kCommittedChars);
        }
        resetState(ic, state);
    }

    void commitConversion(InputContext *ic, LlmImeState *state) {
        std::string hiragana = state->fullHiragana_;
        std::string result;
        for (auto &seg : state->segments_) {
            result += seg.candidates[seg.selectedIndex];
        }
        state->lastCommit_ = {true, result, state->segments_, state->activeSegment_, state->llmMode_,
                              state->fullHiragana_, state->textBefore_, state->offered_,
                              std::chrono::steady_clock::now()};
        ic->commitString(result);

        sendRecord(ic, state);
        if (!isPrivate(ic)) {
            std::vector<Choice> committed;
            for (auto &seg : state->segments_) {
                committed.push_back({seg.reading, seg.candidates[seg.selectedIndex]});
            }
            state->pendingRecord_ = {true, hiragana, result, state->offered_, std::move(committed), 0};
        }

        rememberCommitted(ic, state, result);

        resetState(ic, state);
    }

    // Sends what the user changed in the last commit to be learned, leaving out the bunsetsu erased since.
    // "corrections" lists the segments the user changed: a candidate other than the first was taken, or a border
    // between segments was moved (the first candidate of the new reading is then taken as it is). The reading itself
    // may be what the user took (the result equals the hiragana): that is a change as well, so the result is not
    // compared with the reading. "turnedDown" is the text offered for the same reading, so that an earlier choice
    // put into it and taken out by the user is forgotten.
    void sendRecord(InputContext *ic, LlmImeState *state) {
        LlmImeState::PendingRecord pending = std::move(state->pendingRecord_);
        state->pendingRecord_ = {};
        if (!pending.valid || isPrivate(ic)) {
            return;
        }
        try {
            std::vector<Choice> committed;
            for (auto &c : notErased(pending.committed, pending.erased)) {
                // Letters put in with F9 or F10 are not learned: the next time the reading should be converted
                if (!onlyLetters(c.text)) {
                    committed.push_back(c);
                }
            }
            json corrections = json::array();
            std::string committedText;  // what the user committed, for the predictions of the server
            for (auto &c : committed) {
                committedText += c.text;
            }
            // each changed bunsetsu joined to the one before it (or after it, for the first), so that a short reading
            // carries the text it was chosen in (おかねが|いる, not へやに|いる)
            for (auto &learned : learnedChoices(pending.offered, committed)) {
                json correction = {{"reading", learned.choice.reading}, {"chosen", learned.choice.text}};
                if (!learned.turnedDown.empty()) {
                    correction["turnedDown"] = learned.turnedDown;
                }
                corrections.push_back(correction);
            }
            if (!corrections.empty() || !committedText.empty()) {
                learnInBackground({{"input", pending.input}, {"output", pending.output}, {"corrections", corrections},
                                   {"committed", committedText}});
            }
        } catch (...) {
            // Ignore record failures
        }
    }

    // Has the choices learned on another thread: the conversion server may be busy converting. One
    // thread at a time takes them in the order they were made, because the order decides which choice wins a tie.
    void learnInBackground(json request) {
        std::lock_guard<std::mutex> lock(learnMutex_);
        toLearn_.push_back(std::move(request));
        if (learning_) {
            return;
        }
        learning_ = true;
        runInBackground([this]() {
            for (;;) {
                json request;
                {
                    std::lock_guard<std::mutex> lock(learnMutex_);
                    if (toLearn_.empty()) {
                        learning_ = false;
                        return;
                    }
                    request = std::move(toLearn_.front());
                    toLearn_.pop_front();
                }
                try {
                    httpClient_.post("/api/record", request);
                } catch (...) {
                    // Ignore record failures
                }
            }
        });
    }


    // Select a continuation candidate and commit it
    bool selectContinuation(InputContext *ic, int index) {
        if (index < 0 || index >= (int)continuationCandidates_.size()) return false;

        std::string text = continuationCandidates_[index];
        ic->commitString(text);
        rememberCommitted(ic, ic->propertyFor(&factory_), text);

        // Clear continuation state
        continuationCandidates_.clear();
        continuationIndex_ = 0;

        auto &panel = ic->inputPanel();
        panel.reset();
        ic->updateUserInterface(UserInterfaceComponent::InputPanel);
        return true;
    }

    // Request LLM continuation asynchronously
    void fetchContinuationAsync(InputContext *ic) {
        std::string context = ic->propertyFor(&factory_)->committed_;
        if (context.empty()) return;

        // Run in background thread; the input context may be gone when the answer comes
        auto ref = ic->watch();
        runInBackground([this, ref, context]() {
            try {
                json req = {{"context", context}, {"n", 5}};
                llm_ime::HttpClient client(kDaemonUrl);
                json resp = client.post("/api/continue", req);

                // Schedule UI update on main thread
                // shown only if nothing was typed or committed since it was asked for
                dispatcher_.schedule([this, ref, context, resp = std::move(resp)]() {
                    if (auto *ic = ref.get()) {
                        auto *state = ic->propertyFor(&factory_);
                        if (state->buffer_.size() == 0 && !state->converting_ && state->committed_ == context) {
                            showContinuationCandidates(ic, resp);
                        }
                    }
                });
            } catch (const std::exception &) {
                dispatcher_.schedule([ref]() {
                    if (auto *ic = ref.get()) {
                        ic->inputPanel().reset();
                        ic->updateUserInterface(UserInterfaceComponent::InputPanel);
                    }
                });
            }
        });
    }

    // Store continuation candidates and show in UI (called on main thread)
    void showContinuationCandidates(InputContext *ic, const json &resp) {
        continuationCandidates_.clear();
        continuationIndex_ = 0;

        if (resp.is_array()) {
            for (int i = 0; i < (int)resp.size(); i++) {
                if (resp[i].contains("text")) {
                    continuationCandidates_.push_back(
                        resp[i]["text"].get<std::string>());
                }
            }
        }

        if (continuationCandidates_.empty()) {
            auto &panel = ic->inputPanel();
            panel.reset();
            ic->updateUserInterface(UserInterfaceComponent::InputPanel);
            return;
        }

        showContinuationWithSelection(ic);
    }

    // Rebuild candidate list with current selection highlighted
    void showContinuationWithSelection(InputContext *ic) {
        auto &panel = ic->inputPanel();
        panel.reset();

        // As the predictions: the mark » where the candidates of a conversion have their numbers, italics, and the one
        // chosen with Down and Up highlighted
        auto candidateList = std::make_unique<CommonCandidateList>();
        candidateList->setPageSize(5);
        candidateList->setLayoutHint(CandidateLayoutHint::Vertical);
        for (int i = 0; i < (int)continuationCandidates_.size(); i++) {
            candidateList->append<PredictionWord>(this, Text(continuationCandidates_[i], TextFormatFlag::Italic), i,
                                                  true);
        }
        candidateList->setLabels(std::vector<std::string>(continuationCandidates_.size(), "» "));
        candidateList->setGlobalCursorIndex(continuationIndex_);
        panel.setCandidateList(std::move(candidateList));

        ic->updateUserInterface(UserInterfaceComponent::InputPanel);
    }

    // (sync fetchContinuation removed — all continuation is now async via Ctrl+Tab)

    void updatePreedit(InputContext *ic, LlmImeState *state) {
        auto &panel = ic->inputPanel();
        panel.reset();

        if (state->buffer_.size() > 0) {
            std::string hiragana = romajiToHiragana(state->buffer_.userInput());
            size_t chars = utf8CharCount(hiragana);
            if (chars < state->liveAskedAt_) {
                // erased below where it was asked for: asked for again when it grows long again
                state->liveAskedAt_ = 0;
                state->live_ = {};
            }
            std::string shown = shownReading(state);
            // The predictions are for the kana of the reading: a romaji consonant still pending (おせわなk) is not
            // one, and the predictions shown stay while it is
            const std::string typed = completeKana(hiragana);
            const bool predicting = utf8CharCount(typed) >= 5;

            // Predictions of the server for the reading typed so far: asked for on another thread, and shown when
            // they come for the reading still typed. Those already shown are kept, as far as the kana typed since
            // are the next kana of their readings, until the answer for the longer reading comes.
            if (predicting && predictionsFor_ != typed) {
                if (!predictions_.empty() && startsWith(typed, predictionsFor_)) {
                    predictions_ = narrowedTo(predictions_, predictionsFor_, typed);
                    predictionsFor_ = typed;
                    if (predictionIndex_ >= static_cast<int>(predictions_.size())) {
                        predictionIndex_ = 0;
                        predictionChosen_ = false;
                    }
                }
                requestPredictions(ic, typed);
            }

            Text preedit;
            preedit.append(shown,
                           TextFormatFlag::Underline);
            if (shown == hiragana) {
                preedit.setCursor(shownCursorBytes(state->buffer_.userInput(), state->buffer_.cursor()));
            } else {
                preedit.setCursor(shown.size());
            }
            requestLiveConversion(ic, state, hiragana);
            awaitPause(ic, state, hiragana);
            // What Tab commits, after the reading: in the client preedit the application shows it after the cursor
            // (DontCommit: it is not text of the application), else the panel does
            const bool ghostShown = predicting && predictionsFor_ == typed && !predictions_.empty();
            if (ghostShown) {
                const Prediction &chosen = predictions_[predictionIndex_];
                const std::string ghost = ghostText(chosen, convertedHeadOf(chosen));
                if (!ghost.empty()) {
                    TextFormatFlags flags = TextFormatFlag::DontCommit;
                    flags |= TextFormatFlag::Italic;
                    preedit.append(ghost, flags);
                }
            }
            if (ic->capabilityFlags().test(CapabilityFlag::Preedit)) {
                panel.setClientPreedit(preedit);
            } else {
                panel.setPreedit(preedit);
            }
            if (ghostShown) {
                showPredictions(ic);
            }
        }
        ic->updatePreedit();
        ic->updateUserInterface(UserInterfaceComponent::InputPanel);
    }

    // What the reading is shown as: with the live conversion of its start when the cursor is at its end (a cursor
    // inside it edits the kana, which are then shown)
    std::string shownReading(LlmImeState *state) const {
        std::string hiragana = romajiToHiragana(state->buffer_.userInput());
        if (state->buffer_.cursor() != state->buffer_.userInput().size()) {
            return hiragana;
        }
        return liveShown(hiragana, state->live_);
    }

    // Sets the timer of the pause after the last key for the reading `hiragana`, when it is not the one it is set for
    // already (the preedit is also redrawn when no key was typed: a prediction or a conversion came). When it runs out
    // with the reading unchanged, the reading is converted (see wantsPausedConversion).
    void awaitPause(InputContext *ic, LlmImeState *state, const std::string &hiragana) {
        const int ms = *config_.liveConversionPauseMs;
        if (ms <= 0 || hiragana == state->livePauseFor_) {
            return;
        }
        state->livePauseFor_ = hiragana;
        state->livePause_.reset();
        if (state->buffer_.cursor() != state->buffer_.userInput().size() ||
            !wantsPausedConversion(hiragana, state->liveAskedFor_)) {
            return;
        }
        auto ref = ic->watch();
        state->livePause_ = instance_->eventLoop().addTimeEvent(
            CLOCK_MONOTONIC, fcitx::now(CLOCK_MONOTONIC) + static_cast<uint64_t>(ms) * 1000, 0,
            [this, ref, hiragana](fcitx::EventSourceTime *, uint64_t) {
                auto *ic = ref.get();
                if (ic != nullptr) {
                    auto *state = ic->propertyFor(&factory_);
                    if (!state->converting_ && romajiToHiragana(state->buffer_.userInput()) == hiragana) {
                        requestLiveConversion(ic, state, hiragana, true);
                    }
                }
                return true;
            });
    }

    // Asks the server, on another thread, for the conversion of the reading once it is long enough, or when it ends
    // with a punctuation mark, or when the user has stopped typing (`paused`; see live-conversion.h), one request at a
    // time; shown when it comes, if the reading still starts with what was asked.
    void requestLiveConversion(InputContext *ic, LlmImeState *state, const std::string &hiragana,
                               bool paused = false) {
        size_t chars = utf8CharCount(hiragana);
        if (paused && state->liveAsking_) {
            state->livePausePending_ = true;  // asked for when the answer being waited for comes
            return;
        }
        const bool wanted = paused ? wantsPausedConversion(hiragana, state->liveAskedFor_)
                                   : wantsLiveConversion(chars, state->liveAskedAt_,
                                                         static_cast<size_t>(*config_.liveConversionChars),
                                                         endsWithPunctuation(hiragana));
        if (state->liveAsking_ || state->converting_ || !wanted) {
            return;
        }
        // a letter still waiting for the rest of its kana (the k of か) is not a reading
        unsigned char last = hiragana.empty() ? 0 : static_cast<unsigned char>(hiragana.back());
        if (last < 0x80) {
            return;
        }
        state->liveAsking_ = true;
        state->liveAskedAt_ = chars;
        state->liveAskedFor_ = hiragana;
        // in the background: the server lets the keys' requests go first (see isSuperseded)
        json req = {{"input", hiragana}, {"n", 1}, {"background", "live"}};
        std::string context = textBeforeCursor(ic, state);
        if (!context.empty()) {
            req["context"] = context;
        }
        // the last bunsetsu stays kana, unless the reading ends with a punctuation mark (liveConversionOf)
        const bool keepLast = !endsWithPunctuation(hiragana);
        auto ref = ic->watch();
        runInBackground([this, ref, hiragana, req, keepLast]() {
            LiveConversion live;
            bool superseded = false;
            try {
                llm_ime::HttpClient client(kDaemonUrl);
                json resp = client.post("/api/segment-convert", req);
                superseded = isSuperseded(resp);
                std::vector<LiveBunsetsu> answer;
                std::string joined;
                if (resp.contains("segments") && resp["segments"].is_array()) {
                    for (auto &segJson : resp["segments"]) {
                        std::string reading = segJson.value("reading", "");
                        std::string text = reading;
                        if (segJson.contains("candidates") && segJson["candidates"].is_array() &&
                            !segJson["candidates"].empty() && segJson["candidates"][0].is_string()) {
                            text = segJson["candidates"][0].get<std::string>();
                        }
                        joined += reading;
                        answer.push_back({std::move(reading), std::move(text)});
                    }
                }
                // used only if its bunsetsu are exactly the reading that was asked for
                if (joined == hiragana) {
                    live = liveConversionOf(answer, keepLast);
                }
            } catch (const std::exception &) {
                // nothing is shown when the server does not answer
            }
            dispatcher_.schedule([this, ref, hiragana, superseded, live = std::move(live)]() mutable {
                auto *ic = ref.get();
                if (ic == nullptr) {
                    return;
                }
                auto *state = ic->propertyFor(&factory_);
                state->liveAsking_ = false;
                if (superseded && state->liveAskedFor_ == hiragana) {
                    state->liveAskedFor_.clear();  // not converted: the pause may ask for it again
                }
                const bool pending = state->livePausePending_;
                state->livePausePending_ = false;
                if (state->converting_ || state->buffer_.size() == 0) {
                    return;
                }
                const std::string reading = romajiToHiragana(state->buffer_.userInput());
                if (live.text != live.reading && liveConversionApplies(reading, live)) {
                    state->live_ = std::move(live);
                    updatePreedit(ic, state);
                }
                // the user stopped typing while this was asked for: the reading as it is now
                if (pending && state->buffer_.cursor() == state->buffer_.userInput().size()) {
                    requestLiveConversion(ic, state, reading, true);
                }
            });
        });
    }

    // Percent-encode a UTF-8 string for use in URL query parameters
    static std::string urlEncode(const std::string &s) {
        std::string result;
        for (unsigned char c : s) {
            if (isalnum(c) || c == '-' || c == '_' || c == '.' || c == '~') {
                result += c;
            } else {
                char hex[4];
                snprintf(hex, sizeof(hex), "%%%02X", c);
                result += hex;
            }
        }
        return result;
    }

    // Asks the server for the predictions of a reading on another thread, one request at a time: a reading typed
    // while one is asked for is asked for after it, if it is still the one typed then.
    void requestPredictions(InputContext *ic, const std::string &hiragana) {
        if (predicting_) {
            predictNext_ = ic->watch();
            return;
        }
        predicting_ = true;
        auto ref = ic->watch();
        runInBackground([this, ref, hiragana]() {
            std::vector<Prediction> found;
            try {
                llm_ime::HttpClient client(kDaemonUrl);
                // tail=1: the reading is matched from its tail too, and each answer says from which kana
                json resp = client.get("/api/predict?prefix=" + urlEncode(hiragana) + "&limit=5&tail=1");
                if (resp.is_array()) {
                    for (auto &r : resp) {
                        if (r.contains("candidate") && r["candidate"].is_string()) {
                            Prediction p;
                            p.text = r["candidate"].get<std::string>();
                            if (r.contains("from") && r["from"].is_number_integer()) {
                                p.from = r["from"].get<int>();
                            }
                            if (r.contains("reading") && r["reading"].is_string()) {
                                p.reading = r["reading"].get<std::string>();
                            }
                            found.push_back(std::move(p));
                        }
                    }
                }
            } catch (const std::exception &) {
                // No predictions when the server does not answer
            }
            dispatcher_.schedule([this, ref, hiragana, found = std::move(found)]() {
                predicting_ = false;
                predictions_ = found;
                predictionsFor_ = hiragana;
                predictionIndex_ = 0;
                predictionChosen_ = false;
                headFailed_.clear();
                if (auto *ic = ref.get()) {
                    auto *state = ic->propertyFor(&factory_);
                    if (!state->converting_ && state->buffer_.size() > 0 &&
                        completeKana(romajiToHiragana(state->buffer_.userInput())) == hiragana) {
                        updatePreedit(ic, state);
                    }
                }
                if (auto *next = predictNext_.get()) {
                    predictNext_.unwatch();
                    auto *state = next->propertyFor(&factory_);
                    if (!state->converting_ && state->buffer_.size() > 0) {
                        std::string typed = completeKana(romajiToHiragana(state->buffer_.userInput()));
                        if (typed != hiragana && utf8CharCount(typed) >= 5) {
                            requestPredictions(next, typed);
                        }
                    }
                }
            });
        });
    }

    // The predictions for the reading typed so far as a list under it, told from the candidates of a conversion
    // by the mark » where those have their numbers, and by italics; the one chosen with Down and Up is highlighted.
    // A prediction found from the tail of the reading is shown after its head as converted; while the head is
    // not converted, after it as typed, and with the mark … in place of », as it cannot be committed yet.
    void showPredictions(InputContext *ic) {
        if (predictions_.empty()) {
            return;
        }
        auto candidateList = std::make_unique<CommonCandidateList>();
        candidateList->setPageSize(5);
        candidateList->setLayoutHint(CandidateLayoutHint::Vertical);
        std::vector<std::string> labels;
        for (int i = 0; i < (int)predictions_.size(); i++) {
            const Prediction &p = predictions_[i];
            candidateList->append<PredictionWord>(
                this, Text(listedText(p, predictionsFor_, convertedHeadOf(p)), TextFormatFlag::Italic), i);
            labels.push_back(predictionIsReady(i) ? "» " : "… ");
        }
        candidateList->setLabels(labels);
        candidateList->setGlobalCursorIndex(predictionIndex_);
        ic->inputPanel().setCandidateList(std::move(candidateList));
        convertHeadOfChosen(ic);
    }

    // The head of the reading as converted for a prediction found from its tail, once it has come; else empty
    std::string convertedHeadOf(const Prediction &p) const {
        if (!needsHead(p)) {
            return "";
        }
        auto it = headConverted_.find(headOf(predictionsFor_, p.from));
        return it == headConverted_.end() ? "" : it->second;
    }

    // Whether the prediction at `index` can be committed now: not a prediction from the tail whose head is waiting
    bool predictionIsReady(int index) const {
        if (index < 0 || index >= (int)predictions_.size()) {
            return false;
        }
        const Prediction &p = predictions_[index];
        return !needsHead(p) || !convertedHeadOf(p).empty();
    }

    // Asks the model, on another thread, for the conversion of the head of the reading for the prediction chosen if
    // it is found from the tail, so that what Tab commits can be shown before it is committed. One head at a time;
    // a head that failed is not asked again until new predictions come.
    void convertHeadOfChosen(InputContext *ic) {
        if (predictionIndex_ < 0 || predictionIndex_ >= (int)predictions_.size()) {
            return;
        }
        const Prediction &p = predictions_[predictionIndex_];
        if (!needsHead(p)) {
            return;
        }
        const std::string head = headOf(predictionsFor_, p.from);
        if (head.empty() || headConverted_.count(head) || headFailed_.count(head) || !headAsking_.empty()) {
            return;
        }
        headAsking_ = head;
        const std::string context = textBeforeCursor(ic, ic->propertyFor(&factory_));
        auto ref = ic->watch();
        runInBackground([this, ref, head, context]() {
            std::string converted;
            bool superseded = false;
            try {
                llm_ime::HttpClient client(kDaemonUrl);
                json req = {{"input", head}, {"background", "head"}};
                if (!context.empty()) {
                    req["context"] = context;
                }
                json resp = client.post("/api/convert", req);
                if (isSuperseded(resp)) {
                    superseded = true;
                } else if (resp.contains("candidates") && resp["candidates"].is_array() && !resp["candidates"].empty() &&
                    resp["candidates"][0].is_string()) {
                    converted = resp["candidates"][0].get<std::string>();
                } else if (resp.contains("output") && resp["output"].is_string()) {
                    converted = resp["output"].get<std::string>();
                }
            } catch (const std::exception &) {
                // not converted: the prediction is not committed
            }
            dispatcher_.schedule([this, ref, head, superseded, converted = std::move(converted)]() {
                headAsking_.clear();
                if (superseded) {
                    // not asked: it is asked for again when the prediction is chosen again
                } else if (converted.empty()) {
                    headFailed_.insert(head);
                } else {
                    headConverted_[head] = converted;
                }
                if (auto *ic = ref.get()) {
                    auto *state = ic->propertyFor(&factory_);
                    if (!state->converting_ && state->buffer_.size() > 0 &&
                        completeKana(romajiToHiragana(state->buffer_.userInput())) == predictionsFor_) {
                        updatePreedit(ic, state);
                    }
                }
            });
        });
    }

public:
    // Commits the prediction at `index` in place of the reading typed, if it is still the one shown
    void commitPrediction(InputContext *ic, int index) {
        auto *state = ic->propertyFor(&factory_);
        if (index < 0 || index >= (int)predictions_.size() || state->converting_ || state->buffer_.size() == 0 ||
            predictionsFor_ != completeKana(romajiToHiragana(state->buffer_.userInput())) ||
            !predictionIsReady(index)) {
            return;
        }
        // The text the user saw after the reading; a consonant pending is dropped with the reading
        std::string text = committedText(predictions_[index], convertedHeadOf(predictions_[index]));
        ic->commitString(text);
        rememberCommitted(ic, state, text);
        resetState(ic, state);
        // what came after it, so that Tab after Tab types the rest of a text written before
        fetchContinuationAsync(ic);
    }

    // Commits the continuation at `index`, and asks for what comes after it
    void commitContinuation(InputContext *ic, int index) {
        if (selectContinuation(ic, index)) {
            fetchContinuationAsync(ic);
        }
    }

private:

    // Every candidate of the dictionary for the reading of a bunsetsu, not only the first ones the list shows: the
    // kanji of a reading like こう are more than a hundred. The model puts the first of them in order after the text
    // before the bunsetsu. Without an answer, the candidates the bunsetsu has.
    std::vector<std::string> singleKanjiOf(LlmImeState *state, int idx) {
        auto &seg = state->segments_[idx];
        std::string context = state->textBefore_;
        for (int i = 0; i < idx; i++) {
            auto &s = state->segments_[i];
            context += s.candidates[s.selectedIndex];
        }
        try {
            json resp = ask(state, "/api/segment-candidates",
                            {{"input", seg.reading}, {"context", context}, {"n", 1000}});
            if (resp.contains("candidates")) {
                return resp["candidates"].get<std::vector<std::string>>();
            }
        } catch (const std::exception &) {
        }
        return seg.candidates;
    }

    // Back from the candidates of one kanji to all of them, with the selection there before
    static void leaveSingleKanji(Segment &seg) {
        seg.candidates = std::move(seg.allCandidates);
        seg.selectedIndex = seg.allSelectedIndex;
        seg.allCandidates.clear();
        seg.singleKanji = false;
    }

    // Whether the candidate list of the active bunsetsu is on the screen. It is shown once the model's candidates
    // are in it: shown before, it would change under the user when they come (the key would pick another word than
    // the one the user saw). The model's conversion of the whole reading (llmMode_) has only the model's candidates.
    static bool listShown(const LlmImeState *state) {
        return state->llmMode_ || state->segments_[state->activeSegment_].llmFetched;
    }

    void updateConversionDisplay(InputContext *ic, LlmImeState *state) {
        auto &panel = ic->inputPanel();
        panel.reset();

        // Build preedit showing current selected conversion for each segment
        Text preedit;
        int activeStart = 0;   // byte offset of the active segment in the shown text: the cursor goes there
        int shownBytes = 0;
        for (int i = 0; i < (int)state->segments_.size(); i++) {
            auto &seg = state->segments_[i];
            std::string display = seg.candidates[seg.selectedIndex];
            if (i == state->activeSegment_) {
                activeStart = shownBytes;
                preedit.append(display,
                               TextFormatFlag::HighLight);
            } else {
                preedit.append(display,
                               TextFormatFlag::Underline);
            }
            shownBytes += (int)display.size();
        }
        preedit.setCursor(activeStart);
        // Set both client preedit and aux text for maximum compatibility
        panel.setClientPreedit(preedit);
        panel.setPreedit(preedit);

        // Show candidates for active segment, once they are in the order they keep (takeCandidates)
        auto &activeSeg = state->segments_[state->activeSegment_];
        if (!listShown(state)) {
            ic->updatePreedit();
            ic->updateUserInterface(UserInterfaceComponent::InputPanel);
            return;
        }
        auto candidateList = std::make_unique<CommonCandidateList>();
        candidateList->setPageSize(kPageSize);
        candidateList->setLayoutHint(CandidateLayoutHint::Vertical);
        for (int i = 0; i < (int)activeSeg.candidates.size(); i++) {
            candidateList->append<LlmCandidate>(
                Text(activeSeg.candidates[i]),
                state->activeSegment_, i);
        }
        // The numbers 1 to 9 on each page: the number keys choose on the page shown
        candidateList->setSelectionKey(Key::keyListFromString("1 2 3 4 5 6 7 8 9"));
        if (activeSeg.selectedIndex < (int)candidateList->totalSize()) {
            candidateList->setPage(activeSeg.selectedIndex / kPageSize);
            candidateList->setGlobalCursorIndex(activeSeg.selectedIndex);
        }
        panel.setCandidateList(std::move(candidateList));

        ic->updatePreedit();
        ic->updateUserInterface(UserInterfaceComponent::InputPanel);
    }

    void resetState(InputContext *ic, LlmImeState *state) {
        state->buffer_.clear();
        state->segments_.clear();
        state->activeSegment_ = 0;
        state->converting_ = false;
        state->llmMode_ = false;
        state->fullHiragana_.clear();
        state->offered_.clear();
        state->live_ = {};
        state->liveAskedAt_ = 0;
        state->liveAskedFor_.clear();
        state->livePause_.reset();
        state->livePauseFor_.clear();
        state->livePausePending_ = false;
        headConverted_.clear();
        headFailed_.clear();

        auto &panel = ic->inputPanel();
        panel.reset();
        ic->updatePreedit();
        ic->updateUserInterface(UserInterfaceComponent::InputPanel);
    }

    // The cursor moves a while after a commit, when the application shows the committed text. A later move is the
    // user's (a click of the mouse), and the take-back would then delete other text.
    static constexpr std::chrono::milliseconds kCommitShown{500};

    // The last commit is forgotten when the input context loses the focus, and, in an application that does not
    // tell the text around the cursor (so that the take-back cannot check what it deletes), when the cursor moves
    // after the commit was shown.
    void watchCursor(Instance *instance) {
        eventHandlers_.push_back(instance->watchEvent(
            EventType::InputContextFocusOut, EventWatcherPhase::Default, [this](Event &event) {
                auto *ic = static_cast<InputContextEvent &>(event).inputContext();
                // The text committed here is no longer what is before the cursor of the next field
                ic->propertyFor(&factory_)->committed_ = committedAfterFocusOut(ic->propertyFor(&factory_)->committed_);
                ic->propertyFor(&factory_)->lastCommit_.valid = false;
                sendRecord(ic, ic->propertyFor(&factory_));
            }));
        eventHandlers_.push_back(instance->watchEvent(
            EventType::InputContextCursorRectChanged, EventWatcherPhase::Default, [this](Event &event) {
                auto *ic = static_cast<InputContextEvent &>(event).inputContext();
                auto &last = ic->propertyFor(&factory_)->lastCommit_;
                if (last.valid && !tellsSurroundingText(ic) &&
                    std::chrono::steady_clock::now() - last.at > kCommitShown) {
                    last.valid = false;
                }
            }));
    }

    // Runs `work` on another thread. The engine counts such work and waits for it when it is destroyed.
    void runInBackground(std::function<void()> work) {
        {
            std::lock_guard<std::mutex> lock(backgroundMutex_);
            backgroundRunning_++;
        }
        std::thread([this, work = std::move(work)]() {
            work();
            std::lock_guard<std::mutex> lock(backgroundMutex_);
            if (--backgroundRunning_ == 0) {
                backgroundDone_.notify_all();
            }
        }).detach();
    }

    static constexpr const char *kConfigFile = "conf/llm-ime.conf";

    // The keys of every operation in the chosen profile
    void applyKeys() {
        keys_.assign(actionInfos().size(), KeyList());
        for (size_t i = 0; i < actionInfos().size(); i++) {
            const auto &info = actionInfos()[i];
            keys_[static_cast<size_t>(info.action)] = configKeys(config_, i);
        }
    }

    bool is(const Key &key, Action action) const {
        size_t i = static_cast<size_t>(action);
        return i < keys_.size() && key.checkKeyList(keys_[i]);
    }

    // Which of F6 to F10 (in the chosen profile) the key is
    std::optional<Action> kindAction(const Key &key) const {
        for (Action a : {Action::ToHiragana, Action::ToKatakana, Action::ToHalfKatakana, Action::ToWideLatin,
                         Action::ToLatin}) {
            if (is(key, a)) {
                return a;
            }
        }
        return std::nullopt;
    }

    // Text of ASCII or full-width ASCII only
    static bool onlyLetters(const std::string &text) {
        for (char32_t c : llmime::conversion::toU32(text)) {
            if (!((c > 0x20 && c < 0x7F) || (c >= 0xFF01 && c <= 0xFF5E) || c == U' ' || c == 0x3000)) {
                return false;
            }
        }
        return !text.empty();
    }

    // The whole reading as one bunsetsu in another kind of characters, without asking the model: the conversion
    // starts with that one candidate, and Space then gives the other candidates of the reading.
    void startKindConversion(InputContext *ic, LlmImeState *state, Action kind) {
        std::string hiragana = romajiToHiragana(state->buffer_.userInput());
        state->fullHiragana_ = hiragana;
        state->textBefore_ = textBeforeCursor(ic, state);
        state->segments_.clear();
        Segment s;
        s.reading = hiragana;
        s.candidates.push_back(hiragana);
        state->segments_.push_back(std::move(s));
        state->activeSegment_ = 0;
        state->converting_ = true;
        state->conversionId_++;
        state->llmMode_ = false;
        rememberOffered(state);
        applyKind(state, 0, kind);
        updateConversionDisplay(ic, state);
        prefetchCandidates(ic, state);
    }

    // Puts the reading of bunsetsu `idx` in the kind of characters of `kind` among its candidates and selects it.
    // Pressing F9 or F10 again changes the letters: lower case, upper case, the first letter in upper case.
    void applyKind(LlmImeState *state, int idx, Action kind) {
        if (idx < 0 || idx >= (int)state->segments_.size()) return;
        auto &seg = state->segments_[idx];
        const std::string shown = seg.candidates[seg.selectedIndex];
        std::string text;
        if (kind == Action::ToHiragana) {
            text = seg.reading;
        } else if (kind == Action::ToKatakana) {
            text = hiraganaToKatakana(seg.reading);
        } else if (kind == Action::ToHalfKatakana) {
            text = toHalfKatakana(seg.reading);
        } else {
            // The letters as typed when the bunsetsu is the whole reading, else the kana written back in letters
            std::string letters = state->segments_.size() == 1 && seg.reading == state->fullHiragana_ &&
                                          state->buffer_.size() > 0
                                      ? state->buffer_.userInput()
                                      : kanaToRomaji(seg.reading);
            std::string lower = letters;
            for (char &c : lower) {
                if (c >= 'A' && c <= 'Z') c += 32;
            }
            if (kind == Action::ToLatin) {
                text = nextLatinForm(lower, shown);
            } else {
                // Which form of the letters is shown now, in full width
                std::string shownLetters;
                std::string form = lower;
                do {
                    if (toWideLatin(form) == shown) {
                        shownLetters = form;
                        break;
                    }
                    form = nextLatinForm(lower, form);
                } while (form != lower);
                text = toWideLatin(nextLatinForm(lower, shownLetters));
            }
        }
        auto at = std::find(seg.candidates.begin(), seg.candidates.end(), text);
        if (at == seg.candidates.end()) {
            seg.candidates.push_back(text);
            at = seg.candidates.end() - 1;
        }
        seg.selectedIndex = (int)(at - seg.candidates.begin());
    }

    Instance *instance_;
    SlmImeConfig config_;
    std::vector<KeyList> keys_;
    llm_ime::HttpClient httpClient_;
    llm_ime::HttpClient predictClient_;
    // The predictions of the server and the reading they are for; whether one is being asked for, and the input
    // context whose reading is to be asked for after it
    std::vector<Prediction> predictions_;
    std::string predictionsFor_;
    // The heads of the reading as the model converted them, for the predictions found from the tail of it; the heads
    // it did not convert; the head it is converting now (empty if none)
    std::map<std::string, std::string> headConverted_;
    std::set<std::string> headFailed_;
    std::string headAsking_;
    bool predicting_ = false;
    int predictionIndex_ = 0;  // the prediction chosen with Down and Up
    bool predictionChosen_ = false;  // whether Down or Up was pressed since the predictions came
    TrackableObjectReference<InputContext> predictNext_;
    FactoryFor<LlmImeState> factory_;
    EventDispatcher dispatcher_;
    std::vector<std::unique_ptr<HandlerTableEntry<EventHandler>>> eventHandlers_;
    bool prefetching_ = false;                          // a fetch of candidates runs in the background
    bool handlingKey_ = false;                          // a key is handled now: ask() does not make the request here
    TrackableObjectReference<InputContext> prefetchNext_;  // the input context to fetch for when it ends
    std::mutex backgroundMutex_;
    std::condition_variable backgroundDone_;
    int backgroundRunning_ = 0;  // work running on other threads (runInBackground)
    std::mutex learnMutex_;
    std::deque<json> toLearn_;  // choices to be learned, in the order they were made
    bool learning_ = false;     // a thread takes them now
    std::vector<std::string> continuationCandidates_;  // current continuation candidates
    int continuationIndex_ = 0;    // currently highlighted continuation candidate
};

void PredictionWord::select(InputContext *ic) const {
    if (continuation_) {
        engine_->commitContinuation(ic, index_);
    } else {
        engine_->commitPrediction(ic, index_);
    }
}

class LlmImeEngineFactory : public AddonFactory {
public:
    AddonInstance *create(AddonManager *manager) override {
        registerDomain(FCITX_GETTEXT_DOMAIN, FCITX_INSTALL_LOCALEDIR);
        return new LlmImeEngine(manager->instance());
    }
};

} // namespace

FCITX_ADDON_FACTORY(LlmImeEngineFactory)
