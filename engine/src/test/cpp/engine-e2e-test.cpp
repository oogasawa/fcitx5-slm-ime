// End-to-end tests of the keys of the engine: a fcitx5 instance with its test frontend runs the engine built with
// the scripted converter (scripted-conversion.cpp), and each scenario types into it and looks at what is committed,
// shown and passed to the application. The scenario is chosen by the argument. A scenario is a list of steps run on
// the event loop: a step runs when its condition holds, so that no order depends on a sleep.
#include "conversion-script.h"
#include "testfrontend_public.h"
#include <fcitx-utils/event.h>
#include <fcitx-utils/key.h>
#include <fcitx-utils/testing.h>
#include <fcitx/addonmanager.h>
#include <fcitx/candidatelist.h>
#include <fcitx/inputcontext.h>
#include <fcitx/inputcontextmanager.h>
#include <fcitx/inputmethodgroup.h>
#include <fcitx/inputmethodmanager.h>
#include <fcitx/inputpanel.h>
#include <fcitx/instance.h>
#include <deque>
#include <functional>
#include <iostream>
#include <map>
#include <memory>
#include <string>
#include <vector>

using namespace fcitx;
using json = nlohmann::json;
namespace script = slmtest;

namespace {

// How long a step waits for its condition
constexpr uint64_t kLimitUs = 5'000'000;
// The period of the check of the condition of the next step
constexpr uint64_t kTickUs = 2'000;
// The turns of the event loop between a condition and its step, so that what was dispatched has run
constexpr int kTurns = 3;

// One step: run when `ready` holds
struct Step {
    std::string what;
    std::function<bool()> ready;
    std::function<void()> run;
};

int failures = 0;
Instance *instance = nullptr;
AddonInstance *frontend = nullptr;
ICUUID uuid;
InputContext *ic = nullptr;
std::vector<std::string> commits;
std::deque<Step> steps;
int probesForwarded = 0;
int keysForwarded = 0;

void expect(bool ok, const std::string &what) {
    std::cout << (ok ? "ok   " : "FAIL ") << what << std::endl;
    if (!ok) {
        failures++;
    }
}

void expectText(const std::string &actual, const std::string &wanted, const std::string &what) {
    expect(actual == wanted, what + ": wanted [" + wanted + "], got [" + actual + "]");
}

// The text shown as being typed
std::string shown() {
    auto &panel = ic->inputPanel();
    std::string client = panel.clientPreedit().toString();
    return client.empty() ? panel.preedit().toString() : client;
}

// The candidates of the list, separated by spaces, the selected one in brackets; empty without a list
std::string list() {
    auto candidates = std::dynamic_pointer_cast<CommonCandidateList>(ic->inputPanel().candidateList());
    if (!candidates) {
        return "";
    }
    std::string s;
    for (int i = 0; i < candidates->totalSize(); i++) {
        std::string text = candidates->candidateFromAll(i).text().toString();
        bool selected = candidates->globalCursorIndex() == i;
        s += (s.empty() ? "" : " ") + (selected ? "[" + text + "]" : text);
    }
    return s;
}

// Sends a press (or a release) and says whether the engine took it
bool send(const std::string &key, bool isRelease = false) {
    return frontend->call<ITestFrontend::sendKeyEvent>(uuid, Key(key), isRelease);
}

void type(const std::string &letters) {
    for (char c : letters) {
        send(std::string(1, c));
    }
}

void then(const std::string &what, std::function<void()> run) {
    steps.push_back({what, [] { return true; }, std::move(run)});
}

void when(const std::string &what, std::function<bool()> ready, std::function<void()> run = [] {}) {
    steps.push_back({what, std::move(ready), std::move(run)});
}

// Waits until no key waits for the model: a key the engine does not take is queued behind the waiting ones and
// reaches the application when they have been handled
void idle() {
    auto wanted = std::make_shared<int>(0);
    then("probe", [wanted] {
        const int before = probesForwarded;
        *wanted = send("F12") ? before + 1 : before;
    });
    when("the waiting keys have been handled", [wanted] { return probesForwarded >= *wanted; });
}

json words(std::vector<std::string> candidates) {
    return {{"candidates", candidates}};
}

json segments(const std::vector<std::pair<std::string, std::vector<std::string>>> &list) {
    json array = json::array();
    for (const auto &[reading, candidates] : list) {
        array.push_back({{"reading", reading}, {"candidates", candidates}});
    }
    return {{"segments", array}};
}

// Types the reading of two bunsetsu and converts it
void convertTwo() {
    script::answer("convert:あいうえ", segments({{"あい", {"愛", "藍"}}, {"うえ", {"上"}}}));
    then("convert", [] {
        type("aiue");
        send("space");
    });
    idle();
}

// Live 1: after the take-back, Escape gives the reading back, and it can be edited
void takeBackThenEscape() {
    script::answer("convert:あい", segments({{"あい", {"愛", "藍"}}}));
    then("convert", [] {
        type("ai");
        send("space");
    });
    idle();
    then("commit, take back, Escape", [] {
        send("Return");
        send("Control+Shift+Insert");
        expectText(shown(), "愛", "the take-back shows the conversion");
        send("Escape");
    });
    idle();
    then("edit", [] {
        expectText(shown(), "あい", "Escape shows the reading again");
        type("u");
        expectText(shown(), "あいう", "the reading can be typed on");
    });
}

// Live 1: the same for the conversion of the model, where Space after its last candidate converts the reading again
void takeBackModelConversion() {
    script::answer("model:あい", words({"亜衣"}));
    script::answer("convert:あい", segments({{"あい", {"愛"}}}));
    then("convert with the model", [] {
        type("ai");
        send("Control+Return");
    });
    idle();
    then("commit, take back, past the last candidate", [] {
        send("Return");
        send("Control+Shift+Insert");
        expectText(shown(), "亜衣", "the take-back shows the conversion");
        send("space");
        send("space");
    });
    idle();
    then("check", [] { expectText(shown(), "愛", "the reading is converted in bunsetsu, not lost"); });
}

// Live 2: a failed conversion of the longer bunsetsu undoes the resize
void resizeBunsetsuFails() {
    convertTwo();
    script::fail("cand:あいう");
    then("make the bunsetsu longer", [] { send("Shift+Right"); });
    idle();
    then("check", [] {
        expectText(shown(), "愛上", "nothing is doubled or lost");
        send("Return");
        expectText(commits.empty() ? "" : commits.back(), "愛上", "committed");
    });
}

// Live 2: the same when the rest is answered with another reading
void resizeRestMismatches() {
    convertTwo();
    script::answer("cand:あいう", words({"藍宇"}));
    script::answer("convert:え", segments({{"えん", {"円"}}}));
    then("make the bunsetsu longer", [] { send("Shift+Right"); });
    idle();
    then("check", [] { expectText(shown(), "愛上", "nothing is doubled or lost"); });
}

// Live 3: a resized conversion of the model is not thrown away by Space
void resizeModelConversion() {
    script::answer("model:あいうえ", words({"愛上"}));
    script::answer("cand:あいう", words({"藍宇", "相生"}));
    script::answer("convert:え", segments({{"え", {"絵"}}}));
    script::answer("convert:あいうえ", segments({{"あいうえ", {"別物"}}}));
    then("convert with the model", [] {
        type("aiue");
        send("Control+Return");
    });
    idle();
    then("make the bunsetsu shorter", [] { send("Shift+Left"); });
    idle();
    then("past the last candidate", [] {
        expectText(shown(), "藍宇絵", "resized");
        send("space");
        send("space");
    });
    idle();
    then("check", [] { expectText(shown(), "藍宇絵", "the resized bunsetsu stay"); });
}

// Live 4: `key` pressed while no list is on the screen only shows it, when the prefetch is answered first
void keyBeforeList(const std::string &key) {
    std::vector<std::string> many;
    for (int i = 0; i < 12; i++) {
        many.push_back("藍" + std::to_string(i));
    }
    script::answer("convert:あい", segments({{"あい", {"愛"}}}));
    script::answer("cand:あい", words(many));
    script::hold("cand:あい");
    then("convert", [] {
        type("ai");
        send("space");
    });
    when("the prefetch is asked for", [] { return script::arrived("cand:あい") == 1; }, [key] { send(key); });
    when("the key asks", [] { return script::arrived("cand:あい") == 2; },
         [] { script::release("cand:あい", 1); });
    when("the prefetch is answered", [] { return script::delivered("cand:あい") == 1; },
         [] { script::release("cand:あい", 1); });
    when("the key is answered", [] { return script::delivered("cand:あい") == 2; });
    idle();
    then("check", [] {
        expectText(shown(), "愛", "the shown candidate stays selected");
        expect(list().rfind("[愛] 藍0", 0) == 0, "the list is shown with the first selected: " + list());
    });
}

// The labels of the candidate list on the screen, joined
std::string labels() {
    auto candidates = ic->inputPanel().candidateList();
    std::string s;
    for (int i = 0; candidates && i < candidates->size(); i++) {
        s += candidates->label(i).toString();
    }
    return s;
}

// A digit right after the conversion is text: it commits the conversion and starts the next reading, although the list
// has come by itself meanwhile
void digitAfterConversion() {
    script::answer("convert:あい", segments({{"あい", {"愛"}}}));
    script::answer("cand:あい", words({"愛", "藍", "会い"}));
    then("convert", [] {
        type("ai");
        send("space");
    });
    when("the list is shown", [] { return !list().empty(); }, [] {
        expectText(labels(), "", "the digits do not choose yet, and the list does not show them");
        type("234");
    });
    then("check", [] {
        expectText(shown(), "234", "the digits are the next reading");
        expect(commits == std::vector<std::string>{"愛"}, "the conversion is committed");
    });
}

// Once the user has pressed a key of the list, a digit chooses from it
void digitWhileChoosing() {
    script::answer("convert:あい", segments({{"あい", {"愛"}}}));
    script::answer("cand:あい", words({"愛", "藍", "会い"}));
    then("convert", [] {
        type("ai");
        send("space");
    });
    when("the list is shown", [] { return !list().empty(); }, [] { send("space"); });
    idle();
    then("check", [] {
        expect(labels().find("3") != std::string::npos, "the list shows the digits: " + labels());
        send("3");
        expectText(shown(), "会い", "the digit chooses");
        expect(commits.empty(), "nothing is committed");
    });
}

// The symbols inside a number stay as they are typed
void numberKeepsSymbols() {
    then("type", [] {
        for (const char *key : {"3", "period", "1", "4"}) {
            send(key);
        }
        expectText(shown(), "3.14", "the full stop inside the number");
        send("Return");
        expect(commits == std::vector<std::string>{"3.14"}, "the number is committed");
    });
}

// An English word whose letters are no Japanese spelling stays letters, and is erased letter by letter
void englishWordKept() {
    script::answer("convert:printfで", segments({{"printfで", {"printfで"}}}));
    then("type", [] {
        type("printfde");
        expectText(shown(), "printfで", "the word stays letters");
        send("BackSpace");
        send("BackSpace");
        expectText(shown(), "print", "one letter is erased");
        type("fde");
        send("space");
    });
    idle();
    then("check", [] {
        send("Return");
        expect(commits == std::vector<std::string>{"printfで"}, "the word is committed");
    });
}

// An English word whose letters are all kana is the second candidate
void englishCandidate() {
    script::answer("convert:まけを", segments({{"まけを", {"負けを"}}}));
    script::answer("cand:まけを", words({"負けを", "巻けを"}));
    then("convert", [] {
        type("makewo");
        send("space");
    });
    when("the list is shown", [] { return !list().empty(); },
         [] { expectText(list(), "[負けを] 巻けを makeを", "the word comes after the candidates of the model"); });
    then("choose", [] {
        send("space");
        send("space");
        send("Return");
        expect(commits == std::vector<std::string>{"makeを"}, "the word is committed");
    });
}

void nextPageBeforeList() { keyBeforeList("Next"); }

// Live 5: a late prefetch is not mixed into the conversion of the model
void latePrefetch() {
    script::answer("convert:あい", segments({{"あい", {"愛"}}}));
    script::answer("cand:あい", words({"藍"}));
    script::answer("model:あい", words({"亜衣"}));
    script::hold("cand:あい");
    then("convert", [] {
        type("ai");
        send("space");
    });
    when("the prefetch is asked for", [] { return script::arrived("cand:あい") == 1; },
         [] { send("Control+Return"); });
    idle();
    then("release the prefetch", [] { script::release("cand:あい", 1); });
    when("the prefetch is answered", [] { return script::delivered("cand:あい") == 1; });
    then("check", [] { expectText(list(), "[亜衣] あい", "only the candidates of the model"); });
}

// Live 6: erasing and typing the same reading again shows the live conversion
void retypeSameReading() {
    script::answer("live:きょうは", segments({{"きょう", {"今日"}}, {"は", {"は"}}}));
    then("type", [] { type("kyouha"); });
    when("the live conversion is shown", [] { return shown() == "今日は"; }, [] {
        send("BackSpace");
        if (!shown().empty() && shown().back() == 'h') {
            send("BackSpace");
        }
        type("ha");
    });
    when("the live conversion is shown again", [] { return shown() == "今日は"; });
}

// Live 7: a resize that fails while the candidates of one kanji are shown leaves no candidates of another reading
void resizeSingleKanjiFails() {
    script::answer("cand:あい", words({"愛", "藍"}));
    convertTwo();
    then("one kanji", [] { send("F5"); });
    idle();
    then("make the bunsetsu longer", [] {
        script::fail("cand:あいう");
        send("Shift+Right");
    });
    idle();
    then("back, hiragana", [] {
        send("Escape");
        send("F6");
    });
    idle();
    then("check", [] { expectText(shown(), "あい上", "the bunsetsu keeps its reading"); });
}

// Live 8: nothing committed in a private field is kept. A field marked sensitive, since fcitx5 gives a password field
// to the keyboard unless configured otherwise.
void takeBackInPrivateField() {
    script::answer("convert:あい", segments({{"あい", {"愛"}}}));
    then("convert", [] {
        ic->setCapabilityFlags(CapabilityFlag::Sensitive);
        type("ai");
        send("space");
    });
    idle();
    then("commit, take back", [] {
        send("Return");
        expectText(commits.empty() ? "" : commits.back(), "愛", "committed");
        send("Control+Shift+Insert");
        expectText(shown(), "", "nothing is shown again");
        expect(keysForwarded == 0, "nothing is erased in the application");
    });
}

// Key 1: the release of a key whose press the application got reaches it while the engine waits
void releaseWhileWaiting() {
    script::answer("model:あい", words({"亜衣"}));
    script::hold("model:あい");
    then("press Control and Return", [] {
        type("ai");
        expect(!send("Control_L"), "the press of Control goes to the application");
        send("Control+Return");
        expect(!send("Control_L", true), "its release goes to the application");
        script::release("model:あい", 1);
    });
    idle();
}

// Key 3: Space without a reading goes to the application
void spaceWithoutReading() {
    then("Space", [] {
        expect(!send("space"), "the engine does not take Space");
        expectText(shown(), "", "no reading");
    });
}

// Key 4: Backspace deletes a kana, and the letters not yet kana one by one
void backspaceKana() {
    then("Backspace", [] {
        type("ka");
        send("BackSpace");
        expectText(shown(), "", "the kana is deleted");
        type("kaky");
        send("BackSpace");
        expectText(shown(), "かk", "one letter");
        send("BackSpace");
        expectText(shown(), "か", "the other letter");
    });
}

// Types aiai, moves left twice and types k: the cursor stands inside the kana ka of aikai
void caretInsideKa() {
    type("aiai");
    send("Left");
    send("Left");
    type("k");
    expectText(shown(), "あいかい", "typed inside the reading");
}

// Key 6: Left from inside a kana goes one kana left of the shown cursor, not to the start
void leftInsideKana() {
    then("left, then type", [] {
        caretInsideKa();
        send("Left");
        type("o");
        expectText(shown(), "あおいかい", "one kana to the left");
    });
}

// Key 7: Delete inside a kana deletes the whole kana
void deleteInsideKana() {
    then("delete", [] {
        caretInsideKa();
        send("Delete");
        expectText(shown(), "あいい", "the whole kana is deleted");
    });
}

// Key 7: Backspace inside a kana deletes the kana before the shown cursor, not everything up to the start
void backspaceInsideKana() {
    then("backspace", [] {
        caretInsideKa();
        send("BackSpace");
        expectText(shown(), "あかい", "one kana before the cursor is deleted");
    });
}

// Sets options of the engine as the configuration tool does; the others keep their values
void configure(const std::map<std::string, std::string> &options) {
    RawConfig raw;
    for (const auto &[name, value] : options) {
        raw.setValueByPath(name, value);
    }
    instance->addonManager().addon("llm-ime")->setConfig(raw);
}

// The live conversion on: shown at a punctuation mark and after a pause, without the convert key
void liveConversionOn() {
    script::answer("live:あいう。", segments({{"あい", {"愛"}}, {"う。", {"鵜。"}}}));
    script::answer("live:あいう", segments({{"あい", {"愛"}}, {"う", {"鵜"}}}));
    then("type to a mark", [] {
        configure({{"LiveConversion", "True"}, {"LiveConversionPauseMs", "0"}});
        type("aiu.");
    });
    when("the conversion is shown at the mark", [] { return shown() == "愛鵜。"; });
    then("type and pause", [] {
        send("Return");
        configure({{"LiveConversionPauseMs", "1"}});
        type("aiu");
    });
    when("the conversion is shown after the pause", [] { return shown() == "愛う"; });
}

// The live conversion off: neither a mark, nor the number of characters, nor a pause asks for one, and Space converts
void liveConversionOff() {
    script::answer("live:あいう。", segments({{"あい", {"愛"}}, {"う。", {"鵜。"}}}));
    script::answer("convert:あいう。", segments({{"あい", {"愛"}}, {"う。", {"鵜。"}}}));
    auto typedAt = std::make_shared<uint64_t>(0);
    then("type to a mark", [typedAt] {
        configure({{"LiveConversion", "False"}, {"LiveConversionChars", "2"}, {"LiveConversionPauseMs", "1"}});
        type("aiu.");
        *typedAt = now(CLOCK_MONOTONIC);
    });
    // 200 times the pause: a conversion that is asked for has arrived by then
    when("the pause is over", [typedAt] { return now(CLOCK_MONOTONIC) - *typedAt > 200'000; }, [] {
        for (const char *reading : {"live:あい", "live:あいう", "live:あいう。"}) {
            expect(script::arrived(reading) == 0, std::string("not asked for: ") + reading);
        }
        expectText(shown(), "あいう。", "the reading stays in kana");
        send("space");
    });
    idle();
    then("converted", [] { expectText(shown(), "愛鵜。", "Space converts the reading"); });
}

const std::map<std::string, void (*)()> scenarios = {
    {"backspace-kana", backspaceKana},
    {"left-inside-kana", leftInsideKana},
    {"delete-inside-kana", deleteInsideKana},
    {"backspace-inside-kana", backspaceInsideKana},
    {"late-prefetch", latePrefetch},
    {"live-conversion-off", liveConversionOff},
    {"live-conversion-on", liveConversionOn},
    {"next-page-before-list", nextPageBeforeList},
    {"digit-after-conversion", digitAfterConversion},
    {"digit-while-choosing", digitWhileChoosing},
    {"number-keeps-symbols", numberKeepsSymbols},
    {"english-word-kept", englishWordKept},
    {"english-candidate", englishCandidate},
    {"release-while-waiting", releaseWhileWaiting},
    {"resize-bunsetsu-fails", resizeBunsetsuFails},
    {"resize-model-conversion", resizeModelConversion},
    {"resize-rest-mismatches", resizeRestMismatches},
    {"resize-single-kanji-fails", resizeSingleKanjiFails},
    {"retype-same-reading", retypeSameReading},
    {"space-without-reading", spaceWithoutReading},
    {"take-back-in-private-field", takeBackInPrivateField},
    {"take-back-model-conversion", takeBackModelConversion},
    {"take-back-then-escape", takeBackThenEscape},
};
} // namespace

int main(int argc, char **argv) {
    if (argc < 2 || scenarios.count(argv[1]) == 0) {
        std::cerr << "usage: engine-e2e-test <scenario>" << std::endl;
        return 2;
    }
    setupTestingEnvironment(TEST_BINARY_DIR, {"lib"}, {"e2e-data"});
    char arg0[] = "engine-e2e-test";
    char arg1[] = "--disable=all";
    char arg2[] = "--enable=testim,testfrontend,llm-ime";
    char *args[] = {arg0, arg1, arg2};
    Instance app(3, args);
    instance = &app;
    app.addonManager().registerDefaultLoader(nullptr);

    auto commitWatcher = app.watchEvent(
        EventType::InputContextCommitString, EventWatcherPhase::PreInputMethod,
        [](Event &event) { commits.push_back(static_cast<CommitStringEvent &>(event).text()); });
    auto forwardWatcher = app.watchEvent(
        EventType::InputContextForwardKey, EventWatcherPhase::PreInputMethod, [](Event &event) {
            auto &forwarded = static_cast<ForwardKeyEvent &>(event);
            if (forwarded.rawKey().sym() != FcitxKey_F12) {
                keysForwarded++;
            } else if (!forwarded.isRelease()) {
                probesForwarded++;
            }
        });

    uint64_t waitingSince = 0;
    int turns = 0;
    auto finish = [] {
        script::releaseAll();
        frontend->call<ITestFrontend::destroyInputContext>(uuid);
        instance->exit();
    };
    std::unique_ptr<EventSourceTime> timer = app.eventLoop().addTimeEvent(
        CLOCK_MONOTONIC, now(CLOCK_MONOTONIC), 1, [&](EventSourceTime *source, uint64_t) {
            if (frontend == nullptr) {
                auto &manager = app.inputMethodManager();
                InputMethodGroup group = manager.currentGroup();
                group.inputMethodList().clear();
                group.inputMethodList().push_back(InputMethodGroupItem("keyboard-us"));
                group.inputMethodList().push_back(InputMethodGroupItem("llm-ime"));
                group.setDefaultInputMethod("");
                manager.setGroup(group);
                frontend = app.addonManager().addon("testfrontend");
                uuid = frontend->call<ITestFrontend::createInputContext>("engine-e2e-test");
                ic = app.inputContextManager().findByUUID(uuid);
                ic->focusIn();
                app.toggle();
                expect(app.inputMethod(ic) == "llm-ime", "the IME is on");
                scenarios.at(argv[1])();
                waitingSince = now(CLOCK_MONOTONIC);
            } else if (steps.empty()) {
                finish();
                return true;
            } else if (steps.front().ready()) {
                if (++turns >= kTurns) {
                    Step step = std::move(steps.front());
                    steps.pop_front();
                    step.run();
                    turns = 0;
                    waitingSince = now(CLOCK_MONOTONIC);
                }
            } else if (now(CLOCK_MONOTONIC) - waitingSince > kLimitUs) {
                expect(false, "timed out: " + steps.front().what + "; shown [" + shown() + "], list " + list());
                finish();
                return true;
            }
            source->setNextInterval(kTickUs);
            source->setOneShot();
            return true;
        });
    app.exec();
    std::cout << (failures == 0 ? "all passed" : std::to_string(failures) + " failed") << std::endl;
    return failures == 0 ? 0 : 1;
}
