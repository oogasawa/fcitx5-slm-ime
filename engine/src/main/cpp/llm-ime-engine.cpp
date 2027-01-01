#include "local-conversion.h"
#include "char-kinds.h"
#include "committed-text.h"
#include "live-conversion.h"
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
#include <system_error>
#include <thread>
#include <vector>

namespace {

using namespace fcitx;
using namespace llmime;
/** The JSON type of the requests and answers of the conversion. */
using json = nlohmann::json;

/**
 * One bunsetsu of the conversion shown: its reading, its candidates and which of them is selected.
 *
 * It is made from the answer of {@code /api/segment-convert} (or, for the model's conversion of the whole reading, of
 * {@code /api/convert}) and changed by the keys of the converting mode.
 */
struct Segment {
    /** The hiragana this bunsetsu converts. */
    std::string reading;
    /** The texts to choose from, in the order of the list; the preedit and the commit need at least one. */
    std::vector<std::string> candidates;
    /** Index into {@code candidates} of the text shown and committed. */
    int selectedIndex = 0;
    /**
     * Whether the model's candidates were asked for (also when that request failed); the candidate list is shown only
     * then.
     */
    bool llmFetched = false;
    /** Whether {@code candidates} holds the candidates of one kanji (SingleKanji) instead of all of them. */
    bool singleKanji = false;
    /** While {@code singleKanji}: the candidates to go back to; empty otherwise. */
    std::vector<std::string> allCandidates;
    /** While {@code singleKanji}: the selection in {@code allCandidates} to go back to. */
    int allSelectedIndex = 0;
};

/**
 * The number of candidates on one page of the candidate list. It is 9 because the number keys 1 to 9 choose a candidate
 * on the page shown; a change also needs the selection keys and the number key loop to change.
 */
constexpr int kPageSize = 9;

/**
 * Puts the candidates of an {@code /api/segment-candidates} answer into a bunsetsu.
 *
 * The text shown for the bunsetsu comes first, so that it stays what it is; then the candidates in the order the model
 * gives them after the text before the bunsetsu, so that the next candidate is the model's best other one; then the
 * candidates the answer does not have. Duplicates are dropped and the first candidate is selected. The candidate list
 * is shown only after this ({@link LlmImeEngine#updateConversionDisplay}): the list the user sees is the list the keys
 * act on.
 *
 * @param seg the bunsetsu to change; it is left as it is when the answer has no {@code "candidates"}
 * @param resp the answer; {@code "candidates"}, when present, is an array of strings
 * @throws nlohmann::json::exception when an element of {@code "candidates"} is not a string
 */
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

/** One entry of the candidate list shown by fcitx5, with the bunsetsu and the candidate it stands for. */
class LlmCandidate : public CandidateWord {
    /** Index of the bunsetsu the entry belongs to. */
    int segIndex_;
    /** Index of the entry within the candidates of its bunsetsu. */
    int candIndex_;
public:
    /**
     * Builds one entry of the candidate list.
     *
     * @param text the text the list shows
     * @param segIndex index of the bunsetsu the entry belongs to
     * @param candIndex index of the entry within the candidates of that bunsetsu
     */
    LlmCandidate(Text text, int segIndex, int candIndex)
        : CandidateWord(std::move(text)), segIndex_(segIndex),
          candIndex_(candIndex) {}
    /**
     * Returns the index of this candidate within the candidates of its bunsetsu.
     *
     * @return the index given to the constructor
     */
    int candIndex() const { return candIndex_; }

    /**
     * Returns the index of the bunsetsu this candidate belongs to.
     *
     * @return the index given to the constructor
     */
    int segIndex() const { return segIndex_; }

    /**
     * Does nothing: the keys of the engine choose the candidate, not the candidate list UI. A choice made in the list
     * UI therefore changes nothing.
     */
    void select(InputContext * /*ic*/) const override {}
};

/**
 * The state of the IME in one input context: the reading, the conversion, the waiting keys and the live conversion.
 *
 * One is made for each input context by the factory of {@link LlmImeEngine}. It is used only on the thread of the
 * fcitx5 event loop.
 */
class LlmImeState : public InputContextProperty {
public:
    /**
     * The last commit of a conversion, with the conversion as it was just before the commit, so that the TakeBack key
     * (Ctrl+Shift+Insert in the profiles) can show it again. It is forgotten at the next key that is not a modifier, at
     * a reset and at the next commit of a conversion, and on the events of {@link LlmImeEngine#watchCursor}.
     */
    struct LastCommit {
        /** Whether there is a commit that can be taken back; the other members mean nothing when it is false. */
        bool valid = false;
        /** The text that was committed. */
        std::string text;
        /** The bunsetsu as they were at the commit. */
        std::vector<Segment> segments;
        /** Index of the bunsetsu that was active. */
        int activeSegment = 0;
        /** Whether the conversion was the model's conversion of the whole reading. */
        bool llmMode = false;
        /** The whole reading of the conversion, in hiragana. */
        std::string fullHiragana;
        /** The text before the cursor that the conversion started with. */
        std::string textBefore;
        /** The letters typed: the reading that BackToReading goes back to. */
        std::string input;
        /** When the text was committed. */
        std::chrono::steady_clock::time_point at;
    };
    /** The reading as typed: ASCII letters, turned into hiragana when it is shown or converted. */
    fcitx::InputBuffer buffer_{
        fcitx::InputBufferOption::AsciiOnly};
    /** The bunsetsu of the conversion shown; empty while there is none. */
    std::vector<Segment> segments_;
    /** Index into {@code segments_} of the bunsetsu the keys act on. */
    int activeSegment_ = 0;
    /** Whether a conversion is shown (the converting mode), as opposed to the reading being typed. */
    bool converting_ = false;
    /** Counts the conversions, so that candidates fetched in the background for an earlier one are dropped. */
    unsigned conversionId_ = 0;
    /** Whether the user has done something with the conversion shown: the digits then choose from the list. */
    bool choosing_ = false;
    /** Whether the conversion shown is the model's conversion of the whole reading (ModelConvert). */
    bool llmMode_ = false;
    /** The whole reading of the conversion in hiragana, for converting it again. */
    std::string fullHiragana_;
    /**
     * The text before the cursor when the conversion started; it is the context of every request of this conversion.
     */
    std::string textBefore_;
    /**
     * The text committed in this input context (the last characters). It stands for the text before the cursor when the
     * application does not tell it, and the take-back removes the last commit from its end.
     */
    std::string committed_;
    /** What the TakeBack key would take back. */
    LastCommit lastCommit_;
    /** Live conversion: the conversion of the start of the reading, shown in place of that start. */
    LiveConversion live_;
    /** Length of the reading in characters when the live conversion was last asked for; 0 when none. */
    size_t liveAskedAt_ = 0;
    /** The reading the live conversion was last asked for; empty when none. */
    std::string liveAskedFor_;
    /** Whether an answer of a live conversion is still to come. */
    bool liveAsking_ = false;
    /** The timer of the pause after the last key ({@code LiveConversionPauseMs}); null when none is set. */
    std::unique_ptr<fcitx::EventSourceTime> livePause_;
    /** The reading the pause timer was last considered for, so that a redraw without a key does not set it again. */
    std::string livePauseFor_;
    /**
     * Whether the pause ran out while another live conversion was being asked for; the reading is then asked for when
     * that answer comes.
     */
    bool livePausePending_ = false;

    /**
     * Whether the keys wait for an answer of the model. A key that needs one waits, with the keys typed after it, and
     * they are handled in order when it comes.
     */
    bool waiting_ = false;
    /** Counts the waits, so that an answer for a wait given up (reset) is dropped. */
    unsigned waitId_ = 0;
    /** The keys waiting, the one that needs the answer first. */
    std::deque<Key> queued_;
    /** The keys whose press the application got, so that it gets their release too. */
    std::set<KeySym> passed_;
    /**
     * The answers fetched so far for the key being handled, by path and request; an empty value is a failed request.
     */
    std::map<std::string, std::optional<nlohmann::json>> answers_;
};

/**
 * The input method engine: turns the keys of every input context into a reading, converts it through the in-process
 * conversion and shows the result in the preedit and the candidate list.
 *
 * fcitx5 calls it on the thread of its event loop. Conversions that take long run on other threads
 * ({@link LlmImeEngine#runInBackground}), and their results come back to the event loop through the event dispatcher.
 */
class LlmImeEngine : public InputMethodEngineV2 {
public:
    /**
     * Thrown for a request of the model whose answer is not there yet. It is not a {@code std::exception}, so that the
     * handlers of failed requests let it through up to {@link LlmImeEngine#handleOrWait}.
     */
    struct Waiting {
        /** The path of the request, such as {@code /api/segment-convert}. */
        std::string path;
        /** The body of the request. */
        json request;
    };

    /**
     * What a key may change before it finds that it needs the model, put back when it waits. The committed text and the
     * last commit are not in it: they change only after the model has answered.
     */
    struct Conversion {
        /** The typed letters of the reading. */
        std::string input;
        /** The cursor, as an offset into the typed letters. */
        size_t cursor;
        /** The bunsetsu. */
        std::vector<Segment> segments;
        /** Index of the active bunsetsu. */
        int activeSegment;
        /** Whether a conversion is shown. */
        bool converting;
        /** The number of the conversion. */
        unsigned conversionId;
        /** Whether it is the model's conversion of the whole reading. */
        bool llmMode;
        /** The whole reading in hiragana. */
        std::string fullHiragana;
        /** The text before the cursor that the conversion started with. */
        std::string textBefore;
    };
private:

    /**
     * How many characters before the cursor are read from the application or kept from the commits. The conversion
     * gives the model at most the last {@code context_chars} of them, a number stored in the weights; if the weights
     * name more than this, the model gets only this many. Commit {@code ed65e7a} set it to 100 (the engine read 500
     * before). Chosen by hand; no measurement is recorded.
     */
    static constexpr size_t kContextChars = 100;

    /**
     * Number of characters of committed text kept for each input context. It equals {@code kContextChars} because the
     * committed text stands for the text before the cursor, of which no more than that is used.
     */
    static constexpr size_t kCommittedChars = kContextChars;

    /**
     * The configuration file of the engine, relative to the fcitx5 user configuration directory. It is {@code conf/}
     * followed by the addon name, {@code llm-ime}.
     */
    static constexpr const char *kConfigFile = "conf/llm-ime.conf";

    /**
     * How long after a commit a move of the cursor is still taken for the application showing the committed text. A
     * later move is the user's (a click of the mouse), and the take-back would then delete other text. A larger value
     * risks that deletion; a smaller one forgets the commit when a slow application shows it late. Chosen by hand; no
     * measurement is recorded.
     */
    static constexpr std::chrono::milliseconds kCommitShown{500};

    /** The fcitx5 instance the engine runs in; not owned. */
    Instance *instance_;
    /** The configuration as last read or saved. */
    SlmImeConfig config_;
    /** The keys of every operation, indexed by {@code Action}, taken from {@code config_} by {@code applyKeys}. */
    std::vector<KeyList> keys_;
    /** The model and the dictionary, in this process. */
    llm_ime::LocalConversion conversion_;
    /** Makes the {@link LlmImeState} of each input context. */
    FactoryFor<LlmImeState> factory_;
    /** Brings the results of the other threads back to the event loop. */
    EventDispatcher dispatcher_;
    /** The handlers of {@code watchCursor}; they stop when this is destroyed. */
    std::vector<std::unique_ptr<HandlerTableEntry<EventHandler>>> eventHandlers_;
    /** Whether a fetch of candidates runs in the background. */
    bool prefetching_ = false;
    /** Whether a key is being handled now; {@code ask} then does not make the request on this thread. */
    bool handlingKey_ = false;
    /** The input context to fetch candidates for when the running fetch ends; empty when none. */
    TrackableObjectReference<InputContext> prefetchNext_;
    /** Guards {@code backgroundRunning_}. */
    std::mutex backgroundMutex_;
    /** Signalled when {@code backgroundRunning_} becomes 0. */
    std::condition_variable backgroundDone_;
    /** The number of pieces of work running on other threads ({@code runInBackground}). */
    int backgroundRunning_ = 0;
public:
    /**
     * Registers the per-input-context state, attaches the event dispatcher, watches the cursor and loads the
     * configuration. The model starts to be read in the background.
     *
     * @param instance the fcitx5 instance; it must outlive the engine
     */
    LlmImeEngine(Instance *instance)
        : instance_(instance),
          factory_([](InputContext & /*ic*/) {
              return new LlmImeState();
          }) {
        instance->inputContextManager().registerProperty("llmImeState",
                                                          &factory_);
        dispatcher_.attach(&instance->eventLoop());
        watchCursor(instance);
        loadEnglishWords();
        reloadConfig();
    }

    /**
     * Reads the English words that stay letters in a reading, from the directory the package installs them to or from
     * {@code $SLM_IME_WORDS_DIR}. Without them every word is read as kana.
     */
    static void loadEnglishWords() {
        if (!englishWords().empty()) {
            return;
        }
        const char *dir = std::getenv("SLM_IME_WORDS_DIR");
        const std::string from = dir != nullptr ? dir : SLM_IME_WORDS_DIR;
        for (const char *name : {"/english-words.txt", "/computing-words.txt"}) {
            if (!englishWords().load(from + name)) {
                FCITX_WARN() << "slm-ime: no English words, cannot read " << from << name;
            }
        }
    }

    /** Waits for the work still running on other threads, because that work uses the engine. */
    ~LlmImeEngine() override {
        std::unique_lock<std::mutex> lock(backgroundMutex_);
        backgroundDone_.wait(lock, [this] { return backgroundRunning_ == 0; });
    }

    /**
     * Returns the answer of the model to a request.
     *
     * While a key is handled, the answer is the one already fetched for this key; when there is none, {@code Waiting}
     * is thrown so that it is fetched on another thread. Outside the handling of a key the request is made here and
     * blocks.
     *
     * @param state the state of the input context that holds the fetched answers
     * @param path the path of the request, such as {@code /api/convert}
     * @param request the body of the request
     * @return the answer
     * @throws Waiting when a key is being handled and the answer is not there yet
     * @throws std::runtime_error when the fetched answer is a failed request; outside the handling of a key, whatever
     *         {@code post} throws
     */
    json ask(LlmImeState *state, const std::string &path, const json &request) {
        if (!handlingKey_) {
            return conversion_.post(path, request);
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

    /**
     * Takes a copy of the part of the state a key may change, to put it back if the key has to wait.
     *
     * @param state the state to copy from
     * @return the copy
     */
    static Conversion conversionOf(LlmImeState *state) {
        return {state->buffer_.userInput(), state->buffer_.cursor(), state->segments_, state->activeSegment_,
                state->converting_, state->conversionId_, state->llmMode_, state->fullHiragana_,
                state->textBefore_};
    }

    /**
     * Commits what is shown when the user switches to another input method (the trigger key turning the IME off, among
     * others), as Enter does, instead of throwing it away; {@code reset} then clears the rest. Other reasons of
     * deactivation commit nothing.
     *
     * @param entry the input method being left
     * @param event the deactivation; its type and its input context are used
     */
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
    /**
     * Returns the configuration shown by the configuration tool.
     *
     * @return the configuration of the engine, owned by the engine
     */
    const Configuration *getConfig() const override { return &config_; }

    /**
     * Handles one key: the take-back and commit bookkeeping first, then the key of the converting or of the typing
     * mode.
     *
     * The TakeBack key is always taken from the application, even when there is nothing to take back, because
     * applications bind keys like it to deletions.
     *
     * @param ic the input context the key was typed in
     * @param state its state
     * @param event the key; it is filtered when the engine takes it
     * @throws Waiting when it needs an answer of the model that is not there yet
     */
    void handleKey(InputContext *ic, LlmImeState *state, KeyEvent &event) {
        // The take-back key (Ctrl+Shift+Insert) right after a commit takes the commit back; any other key forgets the
        // commit.
        // The key never goes to the application, even when there is nothing to take back, because the applications
        // bind keys like it to deletions (Emacs: Ctrl+BackSpace and Ctrl+Shift+BackSpace delete a word and a line).
        if (!event.isRelease()) {
            auto key = event.key();
            if (is(key, Action::TakeBack)) {
                if (state->lastCommit_.valid && !state->converting_ && state->buffer_.size() == 0) {
                    takeBackLastCommit(ic, state);
                }
                state->lastCommit_.valid = false;
                event.filterAndAccept();
                return;
            }
            if ((key.check(Key(FcitxKey_Return)) || key.check(Key(FcitxKey_KP_Enter))) && !state->converting_ &&
                state->buffer_.size() == 0) {
                // Enter goes to the application (it sends the message): what was committed is forgotten
                state->committed_ = committedAfterBareEnter(state->committed_);
            }
            if (!key.isModifier()) {
                state->lastCommit_.valid = false;
            }
        }

        if (state->converting_) {
            handleConvertingKey(ic, state, event);
        } else {
            handleInputKey(ic, state, event);
        }
    }

    /**
     * Handles the key, or makes it wait for the model.
     *
     * When the key needs an answer that is not there yet, the state is put back as it was before the key, the request
     * runs on another thread, and the key is handled again from the start when the answer comes ({@code resume}), with
     * every answer fetched for it so far. A key that needs two answers waits twice. The caller keeps the key in the
     * queue.
     *
     * @param ic the input context the key was typed in
     * @param state its state
     * @param event the key
     * @return true when the key was handled; false when it now waits
     * @throws std::exception whatever other than {@code Waiting} the handling of the key lets through
     */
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
                    answer = conversion_.post(w.path, w.request);
                } catch (const std::exception &) {
                    // answered as failed: the key then does what it does when the conversion fails
                }
                dispatcher_.schedule([this, ref, id, name, answer = std::move(answer)]() mutable {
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
        } catch (...) {
            // Any other failure goes on to the caller; the next request is not one made while handling a key
            handlingKey_ = false;
            throw;
        }
    }
    /**
     * Receives a key from fcitx5.
     *
     * The model never runs on this thread, which handles the keys of every application: a key that needs an answer of
     * the model waits for it, and the keys typed meanwhile wait behind it (see {@code handleOrWait}). A release is
     * taken from the application while keys wait, unless the application got the press.
     *
     * @param event the key event; it is filtered when the engine takes or delays the key
     */
    void keyEvent(const InputMethodEntry & /*entry*/, KeyEvent &event) override {
        auto *ic = event.inputContext();
        auto *state = ic->propertyFor(&factory_);
        const KeySym sym = event.rawKey().sym();
        if (state->waiting_ || !state->queued_.empty()) {
            if (event.isRelease()) {
                if (state->passed_.erase(sym) != 0) {
                    return;
                }
            } else {
                state->passed_.erase(sym);
                state->queued_.push_back(event.key());
            }
            event.filterAndAccept();
            return;
        }
        if (!handleOrWait(ic, state, event)) {
            state->queued_.push_back(event.key());
            event.filterAndAccept();
        }
        if (event.isRelease() || event.filtered()) {
            state->passed_.erase(sym);
        } else {
            state->passed_.insert(sym);
        }
    }

    /**
     * Reads the configuration file again and marks the user dictionary to be read again before the next conversion.
     *
     * The list of keys always holds the keys in effect: read from the file, a profile other than Custom gives its keys
     * to the list. The user dictionary editor also asks for this through ReloadAddonConfig after saving.
     */
    void reloadConfig() override {
        readAsIni(config_, kConfigFile);
        if (*config_.profile != KeyProfile::Custom) {
            takeKeysOf(*config_.profile);
        }
        applyKeys();
        // Also what the user dictionary editor asks for through ReloadAddonConfig after saving
        conversion_.reloadHints();
    }

    /**
     * Gives up the waiting keys and clears the reading and the conversion; nothing is committed. The last commit can no
     * longer be taken back.
     *
     * @param event the event whose input context is reset
     */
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
    }

    /**
     * Puts back the copy of the state made by {@code conversionOf}.
     *
     * @param state the state to change
     * @param c the copy; its contents are moved into the state
     */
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
    }

    /**
     * Handles the keys that waited, in order, until one of them waits again. A key the engine does not take goes to the
     * application, as it would have gone when it was typed.
     *
     * @param ic the input context whose answer arrived
     * @param state its state
     */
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
    /**
     * Takes the configuration saved in the configuration tool, writes it to the file and applies its keys. A profile
     * just chosen puts its keys into the list; keys changed by hand under a profile make it Custom.
     *
     * @param raw the values the tool sends
     */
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
    /**
     * Puts the keys of a profile into the list of keys of the configuration.
     *
     * @param profile the profile whose keys are taken
     */
    void takeKeysOf(KeyProfile profile) { configTakeKeysOf(config_, profile); }
private:

    /** Takes the keys of every operation in the chosen profile from the configuration into {@code keys_}. */
    void applyKeys() {
        keys_.assign(actionInfos().size(), KeyList());
        for (size_t i = 0; i < actionInfos().size(); i++) {
            const auto &info = actionInfos()[i];
            keys_[static_cast<size_t>(info.action)] = configKeys(config_, i);
        }
    }

    /**
     * Puts the reading of a bunsetsu in another kind of characters among its candidates and selects it.
     *
     * Pressing the key of the letters again changes their case: lower case, upper case, the first letter in upper case.
     *
     * @param state the state that holds the conversion
     * @param idx index of the bunsetsu; an index outside the conversion does nothing
     * @param kind one of ToHiragana, ToKatakana, ToHalfKatakana, ToWideLatin and ToLatin
     */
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

    /**
     * Sets the timer of the pause after the last key for a reading, unless it was already set for that reading (the
     * preedit is also redrawn when no key was typed: a conversion came). When the timer runs out with the reading
     * unchanged, the reading is converted. No timer is set when the live conversion is off, when the pause is
     * configured as 0, when the cursor is not at the end, or when {@code wantsPausedConversion} declines the reading.
     *
     * @param ic the input context
     * @param state its state
     * @param hiragana the reading as it is now
     */
    void awaitPause(InputContext *ic, LlmImeState *state, const std::string &hiragana) {
        const int ms = *config_.liveConversionPauseMs;
        if (!*config_.liveConversion || ms <= 0 || hiragana == state->livePauseFor_) {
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

    /**
     * Returns the byte offset of a character of a UTF-8 string.
     *
     * @param s the string, in UTF-8
     * @param n the number of characters before the wanted place
     * @return the offset in bytes of the character with index {@code n}; {@code s.size()} when {@code s} has no more
     *         than {@code n} characters
     */
    static size_t byteOffsetOfChar(const std::string &s, size_t n) {
        size_t i = 0;
        while (n > 0 && i < s.size()) {
            unsigned char c = s[i];
            i += c < 0x80 ? 1 : c < 0xE0 ? 2 : c < 0xF0 ? 3 : 4;
            n--;
        }
        return std::min(i, s.size());
    }

    /**
     * Commits the selected candidate of every bunsetsu, keeps the conversion for the take-back, remembers the text as
     * committed, and clears the state. In a private field nothing is kept.
     *
     * @param ic the input context to commit to
     * @param state its state, holding a conversion
     */
    void commitConversion(InputContext *ic, LlmImeState *state) {
        std::string result;
        for (auto &seg : state->segments_) {
            result += seg.candidates[seg.selectedIndex];
        }
        // What was committed in a private field is not kept, and so cannot be taken back
        state->lastCommit_ = {};
        if (!isPrivate(ic)) {
            state->lastCommit_ = {true, result, state->segments_, state->activeSegment_, state->llmMode_,
                                  state->fullHiragana_, state->textBefore_, state->buffer_.userInput(),
                                  std::chrono::steady_clock::now()};
        }
        ic->commitString(result);

        rememberCommitted(ic, state, result);

        resetState(ic, state);
    }

    /**
     * Commits the reading as it is shown (with its live conversion, if any) and clears the state. It cannot be taken
     * back.
     *
     * @param ic the input context to commit to
     * @param state its state
     */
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

    /**
     * Puts the candidate with an English word ({@code englishCandidate}) at the end of the first page of the candidates
     * of a bunsetsu, unless the bunsetsu has it already. Nothing is added when the reading is no longer the one of the
     * typed letters. The place keeps the word in sight without moving the candidates of the model: one bunsetsu in a
     * hundred has letters that are an English word by chance.
     *
     * @param state the state that holds the conversion
     * @param idx index of the bunsetsu; it must be in the conversion
     */
    void addEnglishCandidate(LlmImeState *state, int idx) {
        const std::string &input = state->buffer_.userInput();
        if (state->fullHiragana_ != romajiToHiragana(input, true)) {
            return;
        }
        size_t from = 0;
        for (int i = 0; i < idx; i++) {
            from += state->segments_[i].reading.size();
        }
        auto &seg = state->segments_[idx];
        const std::string text = englishCandidate(input, from, from + seg.reading.size());
        if (text.empty() || std::find(seg.candidates.begin(), seg.candidates.end(), text) != seg.candidates.end()) {
            return;
        }
        seg.candidates.insert(seg.candidates.begin() + std::min<size_t>(seg.candidates.size(), kPageSize - 1), text);
    }

    /**
     * Fetches the model's candidates for the active bunsetsu. It is called by the keys that need the list
     * (NextCandidate, PrevCandidate, NextPage, PrevPage, SingleKanji and the number keys). When the request fails, the
     * candidates of the bunsetsu stay as they were and the list is shown with them.
     *
     * @param state the state that holds the conversion
     * @throws Waiting when the answer is not there yet
     */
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
            addEnglishCandidate(state, idx);
        } catch (const std::exception &) {
            // The fetch failed; keep the candidates of the segment conversion
        }
    }

    /**
     * Returns the last characters before the cursor as the application tells them, so that the conversion can use what
     * the user has already written.
     *
     * @param ic the input context to ask
     * @param maxChars the most characters (not bytes) to return
     * @return the text before the cursor, in UTF-8; empty when the application does not tell the surrounding text
     */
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

    /**
     * Handles a key while a conversion is shown: choosing candidates, moving between and resizing bunsetsu, converting
     * by kind, going back to the reading, and committing. A letter commits and starts the next reading. Releases are
     * ignored.
     *
     * @param ic the input context
     * @param state its state, holding a conversion
     * @param event the key; a key that means nothing here is left unfiltered, for the application
     * @throws Waiting when the key needs an answer of the model that is not there yet
     */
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

        // Any other operation on the conversion begins the choosing: the digits choose from the list from now on
        for (size_t i = 0; i < keys_.size() && !state->choosing_; i++) {
            state->choosing_ = key.checkKeyList(keys_[i]);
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
                // In LLM mode: cycle through the model's candidates, then switch to the segment conversion
                if (seg.selectedIndex < (int)seg.candidates.size() - 1) {
                    seg.selectedIndex++;
                    updateConversionDisplay(ic, state);
                } else {
                    // The model's candidates are exhausted: switch to the segment conversion (/api/segment-convert)
                    startConversion(ic, state);
                }
            } else {
                // In segment conversion mode: cycle through the candidates, fetching the model's first if needed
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

        // Number keys 1-9 -> select candidate directly, once the user has begun to choose. Right after the conversion
        // a digit is the next thing typed: the list comes by itself, so whether it is there tells nothing of the user.
        for (int n = 1; n <= 9; n++) {
            if (key.check(Key(static_cast<KeySym>(FcitxKey_1 + n - 1)))) {
                if (!state->choosing_) {
                    break;    // text, as a letter is (below)
                }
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
    /**
     * Handles a key while the reading is being typed (no conversion shown): starts a conversion, commits or forgets the
     * reading, moves the cursor in it, or types a letter. Releases are ignored.
     *
     * @param ic the input context
     * @param state its state
     * @param event the key; a key that means nothing here is left unfiltered, for the application
     * @throws Waiting when the key needs an answer of the model that is not there yet
     */
    void handleInputKey(InputContext *ic, LlmImeState *state,
                        KeyEvent &event) {
        if (event.isRelease()) return;
        auto key = event.key();


        if (state->buffer_.size() == 0) {
            // Without a reading the operations below do nothing and their keys go to the application, as Space
            // does; a letter starts the reading
            if (!key.check(Key(FcitxKey_space))) {
                typeLetter(ic, state, key, event);
            }
            return;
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

        // Cursor keys edit the reading before the conversion: one kana left or right, the ends, and the kana after
        // the cursor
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
                    state->buffer_.erase(kanaStart(input, cursor), movedByOneKana(input, cursor, +1));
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
            const size_t cursor = state->buffer_.cursor();
            // The kana before the place where the cursor is shown: a kana that holds the cursor stays
            const size_t start = kanaStart(state->buffer_.userInput(), cursor);
            if (start > 0) {
                state->buffer_.erase(movedByOneKana(state->buffer_.userInput(), start, -1), start);
            }
            updatePreedit(ic, state);
            event.filterAndAccept();
            return;
        }

        typeLetter(ic, state, key, event);
    }

    /**
     * Returns whether the key is one of the keys bound to an operation in the chosen profile.
     *
     * @param key the key pressed
     * @param action the operation
     * @return true when the key is bound to the operation
     */
    bool is(const Key &key, Action action) const {
        size_t i = static_cast<size_t>(action);
        return i < keys_.size() && key.checkKeyList(keys_[i]);
    }

    /**
     * Returns whether the key is one that goes into the reading: a printable ASCII key without modifiers.
     *
     * @param key the key pressed
     * @return true for such a key
     */
    static bool isLetter(const Key &key) {
        if (!key.isSimple() || key.hasModifier()) return false;
        auto ch = Key::keySymToUnicode(key.sym());
        return ch > 0 && ch < 128;
    }

    /**
     * Returns whether the field is a password field or one the application marks as sensitive. What is typed there is
     * not kept as the text before the cursor, and not read from the application.
     *
     * @param ic the input context of the field
     * @return true for such a field
     */
    static bool isPrivate(InputContext *ic) {
        return ic->capabilityFlags().testAny(CapabilityFlag::PasswordOrSensitive);
    }

    /**
     * Returns which conversion by kind of characters (F6 to F10 in the Default profile) the key asks for.
     *
     * @param key the key pressed
     * @return the operation in the chosen profile; empty when the key is none of them
     */
    std::optional<Action> kindAction(const Key &key) const {
        for (Action a : {Action::ToHiragana, Action::ToKatakana, Action::ToHalfKatakana, Action::ToWideLatin,
                         Action::ToLatin}) {
            if (is(key, a)) {
                return a;
            }
        }
        return std::nullopt;
    }

    /**
     * Goes back from the candidates of one kanji to all of them, with the selection there before.
     *
     * @param seg a bunsetsu showing the candidates of one kanji ({@code singleKanji})
     */
    static void leaveSingleKanji(Segment &seg) {
        seg.candidates = std::move(seg.allCandidates);
        seg.selectedIndex = seg.allSelectedIndex;
        seg.allCandidates.clear();
        seg.singleKanji = false;
    }

    /**
     * Returns whether the candidate list of the active bunsetsu is on the screen.
     *
     * It is shown once the model's candidates are in it: shown before, it would change under the user when they come,
     * and the key would pick another word than the one the user saw. The model's conversion of the whole reading has
     * only the model's candidates.
     *
     * @param state a state holding a conversion
     * @return true when the list is shown
     */
    static bool listShown(const LlmImeState *state) {
        return state->llmMode_ || state->segments_[state->activeSegment_].llmFetched;
    }

    /**
     * Fetches the candidates of the active bunsetsu in the background, so that the first Space finds them in order.
     *
     * The answer is taken on the main thread, and only if the conversion and the reading of the bunsetsu are the same,
     * no key waits for the model and the candidates were not fetched meanwhile. One fetch runs at a time: fetches asked
     * for while moving across the bunsetsu would otherwise queue up, and the one the user waits for would come after
     * all of them (0.8 s behind six). A fetch asked for while one runs is made when it ends, for the bunsetsu active
     * then; the bunsetsu passed by in between are not fetched.
     *
     * @param ic the input context
     * @param state its state; nothing is done without a conversion or when the candidates are there already
     */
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
                resp = conversion_.post("/api/segment-candidates",
                                        {{"input", reading}, {"context", context}, {"n", 5}});
            } catch (const std::exception &) {
                // the first key that needs them fetches them then (fetchLlmCandidates)
            }
            dispatcher_.schedule([this, ref, idx, reading, id, resp = std::move(resp)]() {
                prefetching_ = false;
                auto *ic = ref.get();
                if (ic && resp) {
                    auto *state = ic->propertyFor(&factory_);
                    // A key waiting for the model was pressed without a list on the screen: the list must not
                    // appear before that key is handled again, which would then choose from it
                    if (!state->waiting_ && state->conversionId_ == id && idx < (int)state->segments_.size()) {
                        auto &seg = state->segments_[idx];
                        if (!seg.llmFetched && seg.reading == reading) {
                            takeCandidates(seg, *resp);
                            addEnglishCandidate(state, idx);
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

    /**
     * Converts again everything after a bunsetsu, in one request.
     *
     * The text before the cursor is what the conversion started with plus what was chosen up to and including that
     * bunsetsu. After a border was moved, the bunsetsu behind it begin where the user put the border, often inside a
     * word, and the model converts them better as one stretch of reading, which it cuts into bunsetsu itself, than one
     * at a time.
     *
     * @param state the state that holds the conversion
     * @param idx index of the last bunsetsu to keep
     * @return true when the bunsetsu after {@code idx} were replaced or there are none; false when the request fails or
     *         the answer is not of this reading, and the bunsetsu are then left as they were
     * @throws Waiting when the answer is not there yet
     */
    bool reconvertRest(LlmImeState *state, int idx) {
        if (idx + 1 >= (int)state->segments_.size()) return true;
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
            if (!resp.contains("segments")) return false;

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
                if (s.reading.empty()) return false;
                if (s.candidates.empty()) {
                    s.candidates.push_back(s.reading);
                }
                joined += s.reading;
                fresh.push_back(std::move(s));
            }
            // Use the answer only if its segments are exactly the reading that was asked for
            if (fresh.empty() || joined != rest) return false;

            state->segments_.erase(state->segments_.begin() + idx + 1, state->segments_.end());
            for (auto &s : fresh) {
                state->segments_.push_back(std::move(s));
            }
            return true;
        } catch (const std::exception &) {
            return false;
        }
    }

    /**
     * Fetches the candidates of a bunsetsu again after its reading changed, and selects the first.
     *
     * @param state the state that holds the conversion
     * @param segIdx index of the bunsetsu
     * @return false, leaving the bunsetsu as it was, when the index is outside the conversion, the request fails or the
     *         answer has no {@code "candidates"}; true otherwise
     * @throws Waiting when the answer is not there yet
     */
    bool reconvertSegment(LlmImeState *state, int segIdx) {
        if (segIdx < 0 || segIdx >= (int)state->segments_.size()) return false;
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

            if (!resp.contains("candidates")) {
                return false;
            }
            seg.candidates.clear();
            for (auto &c : resp["candidates"]) {
                seg.candidates.push_back(c.get<std::string>());
            }
            if (seg.candidates.empty()) {
                seg.candidates.push_back(seg.reading);
            }
            seg.selectedIndex = 0;
            seg.llmFetched = true;   // the model's candidates after the text before it: the list can be shown
            seg.singleKanji = false;
            return true;
        } catch (const std::exception &) {
            return false;
        }
    }

    /**
     * Appends committed text to what is kept as the text before the cursor, except in a private field.
     *
     * @param ic the input context it was committed to
     * @param state its state
     * @param text the committed text, in UTF-8
     */
    static void rememberCommitted(InputContext *ic, LlmImeState *state, const std::string &text) {
        if (isPrivate(ic)) {
            return;
        }
        state->committed_ = appendCommitted(state->committed_, text, kCommittedChars);
    }

    /**
     * Asks for the live conversion of the reading on another thread, when one is due. Nothing is asked for when the
     * live conversion is off in the configuration.
     *
     * It is due when the reading has grown enough or ends with a punctuation mark, or, with {@code paused}, when the
     * user has stopped typing (see {@code live-conversion.h}). One request runs at a time. The answer is shown when it
     * comes, if the reading still starts with what was asked. A reading that ends in a letter still waiting for the
     * rest of its kana is not asked for, and a failed request shows nothing.
     *
     * @param ic the input context
     * @param state its state
     * @param hiragana the reading as it is now
     * @param paused whether the pause timer ran out; while a request runs it is then remembered and made afterwards
     */
    void requestLiveConversion(InputContext *ic, LlmImeState *state, const std::string &hiragana,
                               bool paused = false) {
        if (!*config_.liveConversion) {
            return;
        }
        size_t chars = utf8CharCount(hiragana);
        if (paused && state->liveAsking_) {
            state->livePausePending_ = true;  // asked for when the answer being waited for comes
            return;
        }
        const bool wanted = paused ? wantsPausedConversion(hiragana, state->liveAskedFor_)
                                   : wantsLiveConversion(chars, state->liveAskedAt_,
                                                         static_cast<size_t>(*config_.liveConversionChars),
                                                         endsWithPunctuation(hiragana) &&
                                                             !mayBeInsideNumber(hiragana));
        if (state->liveAsking_ || state->converting_ || !wanted) {
            return;
        }
        // a letter still waiting for the rest of its kana (the k of ka) is not a reading
        unsigned char last = hiragana.empty() ? 0 : static_cast<unsigned char>(hiragana.back());
        if (last < 0x80) {
            return;
        }
        state->liveAsking_ = true;
        state->liveAskedAt_ = chars;
        state->liveAskedFor_ = hiragana;
        json req = {{"input", hiragana}, {"n", 1}};
        std::string context = textBeforeCursor(ic, state);
        if (!context.empty()) {
            req["context"] = context;
        }
        // the last bunsetsu stays kana, unless the reading ends with a punctuation mark (liveConversionOf)
        const bool keepLast = !endsWithPunctuation(hiragana);
        auto ref = ic->watch();
        runInBackground([this, ref, hiragana, req, keepLast]() {
            LiveConversion live;
            try {
                json resp = conversion_.post("/api/segment-convert", req);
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
                // nothing is shown when the conversion fails
            }
            dispatcher_.schedule([this, ref, hiragana, live = std::move(live)]() mutable {
                auto *ic = ref.get();
                if (ic == nullptr) {
                    return;
                }
                auto *state = ic->propertyFor(&factory_);
                state->liveAsking_ = false;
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

    /**
     * Clears the reading, the conversion and the live conversion, and empties the input panel. The committed text, the
     * last commit and the waiting keys stay.
     *
     * @param ic the input context
     * @param state its state
     */
    void resetState(InputContext *ic, LlmImeState *state) {
        state->buffer_.clear();
        state->segments_.clear();
        state->activeSegment_ = 0;
        state->converting_ = false;
        state->choosing_ = false;
        state->llmMode_ = false;
        state->fullHiragana_.clear();
        state->live_ = {};
        state->liveAskedAt_ = 0;
        state->liveAskedFor_.clear();
        state->livePause_.reset();
        state->livePauseFor_.clear();
        state->livePausePending_ = false;

        auto &panel = ic->inputPanel();
        panel.reset();
        ic->updatePreedit();
        ic->updateUserInterface(UserInterfaceComponent::InputPanel);
    }

    /**
     * Makes the active bunsetsu longer or shorter by moving its end, then converts it and everything after it again.
     * When either conversion fails, the bunsetsu are put back as they were.
     *
     * @param ic the input context
     * @param state its state, holding a conversion
     * @param delta positive takes one character from the next bunsetsu; otherwise one character is given to the next
     *         bunsetsu. A bunsetsu of one character is not made shorter, and the last one is not made longer. Only one
     *         character moves, whatever the size of {@code delta}.
     * @throws Waiting when an answer is not there yet
     */
    void resizeSegment(InputContext *ic, LlmImeState *state, int delta) {
        int idx = state->activeSegment_;
        if (idx >= (int)state->segments_.size()) return;

        const std::vector<Segment> before = state->segments_;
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

        // Re-convert the active segment with its new reading, then everything after it. When either fails, the resize
        // is undone: candidates of the old readings next to the new ones would double or lose characters.
        if (!reconvertSegment(state, idx) || !reconvertRest(state, idx)) {
            state->segments_ = before;
        } else {
            // The bunsetsu are now the user's: Space after the last candidate must not convert the reading again
            state->llmMode_ = false;
        }
        updateConversionDisplay(ic, state);
    }

    /**
     * Runs work on another thread. The engine counts such work and waits for it when it is destroyed.
     *
     * When the system gives no more threads, the work runs here before this returns: the keys wait, but no answer is
     * lost.
     *
     * @param work the work; it must not throw
     */
    void runInBackground(std::function<void()> work) {
        {
            std::lock_guard<std::mutex> lock(backgroundMutex_);
            backgroundRunning_++;
        }
        auto counted = [this, work = std::move(work)]() {
            work();
            std::lock_guard<std::mutex> lock(backgroundMutex_);
            if (--backgroundRunning_ == 0) {
                backgroundDone_.notify_all();
            }
        };
        try {
            std::thread(counted).detach();
        } catch (const std::system_error &e) {
            FCITX_WARN() << "slm-ime: no thread for the conversion, it runs on the thread of the keys: " << e.what();
            counted();
        }
    }

    /**
     * Returns what the reading is shown as: with the live conversion of its start when the cursor is at its end (a
     * cursor inside it edits the kana, which are then shown).
     *
     * @param state the state that holds the reading
     * @return the text to show, in UTF-8
     */
    std::string shownReading(LlmImeState *state) const {
        std::string hiragana = romajiToHiragana(state->buffer_.userInput());
        if (state->buffer_.cursor() != state->buffer_.userInput().size()) {
            return hiragana;
        }
        return liveShown(hiragana, state->live_);
    }

    /**
     * Returns every candidate of the dictionary for the reading of a bunsetsu, not only the first ones the list shows:
     * the kanji of a reading like kou are more than a hundred. The model puts the first of them in order after the text
     * before the bunsetsu.
     *
     * @param state the state that holds the conversion
     * @param idx index of the bunsetsu; it must be in the conversion
     * @return the candidates, not yet filtered to single kanji; the candidates the bunsetsu has when the request fails
     *         or the answer has none
     * @throws Waiting when the answer is not there yet
     */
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

    /**
     * Converts the whole reading into bunsetsu with {@code /api/segment-convert} and shows the first candidates. When
     * the request fails, the reading is committed as hiragana.
     *
     * @param ic the input context
     * @param state its state
     * @throws Waiting when the answer is not there yet
     */
    void startConversion(InputContext *ic, LlmImeState *state) {
        std::string hiragana = romajiToHiragana(state->buffer_.userInput(), true);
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
            state->choosing_ = false;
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

            updateConversionDisplay(ic, state);
            prefetchCandidates(ic, state);
        } catch (const std::exception &e) {
            // On error, just commit the hiragana
            ic->commitString(hiragana);
            resetState(ic, state);
        }
    }

    /**
     * Starts a conversion with the whole reading as one bunsetsu in another kind of characters, without asking the
     * model: the conversion starts with that one candidate, and Space then gives the other candidates of the reading.
     *
     * @param ic the input context
     * @param state its state
     * @param kind the kind of characters, as for {@code applyKind}
     */
    void startKindConversion(InputContext *ic, LlmImeState *state, Action kind) {
        std::string hiragana = romajiToHiragana(state->buffer_.userInput(), true);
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
        state->choosing_ = false;
        state->llmMode_ = false;
        applyKind(state, 0, kind);
        updateConversionDisplay(ic, state);
        prefetchCandidates(ic, state);
    }

    /**
     * Converts the whole reading with {@code /api/convert} and shows the result as one bunsetsu: the model's
     * candidates, then the hiragana. When the request fails while no conversion is shown, the conversion in bunsetsu is
     * started instead; while one is shown, it stays.
     *
     * @param ic the input context
     * @param state its state
     * @throws Waiting when the answer is not there yet
     */
    void startLlmConversion(InputContext *ic, LlmImeState *state) {
        std::string hiragana;
        if (state->converting_) {
            // Already in conversion mode: use stored hiragana
            hiragana = state->fullHiragana_;
        } else {
            hiragana = romajiToHiragana(state->buffer_.userInput(), true);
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
            state->conversionId_++;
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

            updateConversionDisplay(ic, state);
        } catch (const std::exception &) {
            // On error, fall back to the segment conversion (/api/segment-convert)
            if (!state->converting_) {
                startConversion(ic, state);
            }
        }
    }

    /**
     * Takes the last commit back: deletes the committed text in the application and shows the conversion again as it
     * was just before the commit.
     *
     * An application that tells the surrounding text is asked to delete the characters; one that does not gets one
     * BackSpace for each character. The commit is forgotten in either case.
     *
     * @param ic the input context
     * @param state its state, with the last commit in {@code lastCommit_}
     * @return false, with nothing deleted or shown, when the text before the cursor no longer ends with the commit;
     *         true otherwise
     */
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
        state->buffer_.clear();
        state->buffer_.type(last.input);
        state->converting_ = true;
        state->choosing_ = true;    // taken back to be changed
        updateConversionDisplay(ic, state);
        return true;
    }

    /**
     * Returns whether the application tells the text around the cursor.
     *
     * @param ic the input context
     * @return true when it declares the capability and its surrounding text is valid
     */
    static bool tellsSurroundingText(InputContext *ic) {
        return ic->capabilityFlags().test(CapabilityFlag::SurroundingText) && ic->surroundingText().isValid();
    }

    /**
     * Returns the text before the cursor for a conversion: what the application tells, or, when it tells nothing, the
     * text committed in this input context.
     *
     * @param ic the input context
     * @param state its state
     * @return the text, in UTF-8; empty in a private field
     */
    std::string textBeforeCursor(InputContext *ic, LlmImeState *state) {
        if (isPrivate(ic)) {
            return "";
        }
        return tellsSurroundingText(ic) ? getSurroundingContext(ic) : state->committed_;
    }

    /**
     * Adds the key to the reading when it is a printable ASCII key; any other key is left to the application.
     *
     * @param ic the input context
     * @param state its state
     * @param key the key pressed
     * @param event the event of the key; it is filtered when the key is added
     */
    void typeLetter(InputContext *ic, LlmImeState *state, const Key &key, KeyEvent &event) {
        if (isLetter(key)) {
            state->buffer_.type(Key::keySymToUnicode(key.sym()));
            updatePreedit(ic, state);
            event.filterAndAccept();
        }
    }

    /**
     * Shows the selected candidate of every bunsetsu as the preedit, the active one highlighted, and the candidate list
     * of the active bunsetsu when it is on the screen ({@code listShown}).
     *
     * @param ic the input context
     * @param state its state, holding a conversion with at least one bunsetsu
     */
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
        // Set both the client preedit and the preedit of the panel, so that it is shown either way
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
        // The numbers 1 to 9 on each page, once the number keys choose on the page shown
        candidateList->setSelectionKey(
            state->choosing_ ? Key::keyListFromString("1 2 3 4 5 6 7 8 9") : KeyList());
        if (activeSeg.selectedIndex < (int)candidateList->totalSize()) {
            candidateList->setPage(activeSeg.selectedIndex / kPageSize);
            candidateList->setGlobalCursorIndex(activeSeg.selectedIndex);
        }
        panel.setCandidateList(std::move(candidateList));

        ic->updatePreedit();
        ic->updateUserInterface(UserInterfaceComponent::InputPanel);
    }

    /**
     * Shows the reading (with its live conversion) as the underlined preedit, asks for the live conversion if it is
     * due, sets the pause timer and refreshes the input panel.
     *
     * @param ic the input context
     * @param state its state
     */
    void updatePreedit(InputContext *ic, LlmImeState *state) {
        auto &panel = ic->inputPanel();
        panel.reset();

        if (state->buffer_.size() > 0) {
            std::string hiragana = romajiToHiragana(state->buffer_.userInput());
            size_t chars = utf8CharCount(hiragana);
            if (chars < state->liveAskedAt_) {
                // erased below where it was asked for: asked for again when it grows long again
                state->liveAskedAt_ = 0;
                state->liveAskedFor_.clear();
                state->live_ = {};
            }
            std::string shown = shownReading(state);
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
            if (ic->capabilityFlags().test(CapabilityFlag::Preedit)) {
                panel.setClientPreedit(preedit);
            } else {
                panel.setPreedit(preedit);
            }
        }
        ic->updatePreedit();
        ic->updateUserInterface(UserInterfaceComponent::InputPanel);
    }

    /**
     * Forgets the last commit when an input context loses the focus, and, in an application that does not tell the text
     * around the cursor (so that the take-back cannot check what it deletes), when the cursor moves after the commit
     * was shown. At the loss of focus the committed text is forgotten too.
     *
     * @param instance the fcitx5 instance whose events are watched
     */
    void watchCursor(Instance *instance) {
        eventHandlers_.push_back(instance->watchEvent(
            EventType::InputContextFocusOut, EventWatcherPhase::Default, [this](Event &event) {
                auto *ic = static_cast<InputContextEvent &>(event).inputContext();
                // The text committed here is no longer what is before the cursor of the next field
                ic->propertyFor(&factory_)->committed_ = committedAfterFocusOut(ic->propertyFor(&factory_)->committed_);
                ic->propertyFor(&factory_)->lastCommit_.valid = false;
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
};

/** The factory fcitx5 uses to create the engine addon. */
class LlmImeEngineFactory : public AddonFactory {
public:
    /**
     * Registers the gettext domain and creates the engine.
     *
     * @param manager the addon manager of fcitx5
     * @return the new engine; the caller owns it
     */
    AddonInstance *create(AddonManager *manager) override {
        registerDomain(FCITX_GETTEXT_DOMAIN, FCITX_INSTALL_LOCALEDIR);
        return new LlmImeEngine(manager->instance());
    }
};
} // namespace

FCITX_ADDON_FACTORY(LlmImeEngineFactory)


