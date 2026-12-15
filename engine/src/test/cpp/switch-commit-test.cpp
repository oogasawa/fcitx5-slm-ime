// Switching to another input method (the trigger key turning the IME off) commits the reading shown, as Enter does,
// instead of throwing it away. A fcitx5 instance runs the engine built here with the test frontend and the test
// keyboard of fcitx5, types a reading, toggles the input method off and looks at what was committed.
#include "testfrontend_public.h"
#include <fcitx-utils/eventdispatcher.h>
#include <fcitx-utils/key.h>
#include <fcitx-utils/testing.h>
#include <fcitx/addonmanager.h>
#include <fcitx/inputcontextmanager.h>
#include <fcitx/inputmethodgroup.h>
#include <fcitx/inputmethodmanager.h>
#include <fcitx/instance.h>
#include <iostream>
#include <string>
#include <vector>

using namespace fcitx;

static int failures = 0;

static void expect(bool ok, const std::string &what) {
    std::cout << (ok ? "ok   " : "FAIL ") << what << std::endl;
    if (!ok) {
        failures++;
    }
}

static std::string joined(const std::vector<std::string> &texts) {
    std::string s;
    for (const auto &t : texts) {
        s += "[" + t + "]";
    }
    return s;
}

int main() {
    setupTestingEnvironment(TEST_BINARY_DIR, {"lib"}, {"test-data"});
    char arg0[] = "switch-commit-test";
    char arg1[] = "--disable=all";
    char arg2[] = "--enable=testim,testfrontend,llm-ime";
    char *argv[] = {arg0, arg1, arg2};
    Instance instance(3, argv);
    instance.addonManager().registerDefaultLoader(nullptr);
    EventDispatcher dispatcher;
    dispatcher.attach(&instance.eventLoop());

    std::vector<std::string> commits;
    auto watcher = instance.watchEvent(EventType::InputContextCommitString, EventWatcherPhase::PreInputMethod,
                                       [&commits](Event &event) {
                                           commits.push_back(static_cast<CommitStringEvent &>(event).text());
                                       });

    dispatcher.schedule([&]() {
        auto &manager = instance.inputMethodManager();
        InputMethodGroup group = manager.currentGroup();
        group.inputMethodList().clear();
        group.inputMethodList().push_back(InputMethodGroupItem("keyboard-us"));
        group.inputMethodList().push_back(InputMethodGroupItem("llm-ime"));
        group.setDefaultInputMethod("");
        manager.setGroup(group);

        auto *frontend = instance.addonManager().addon("testfrontend");
        auto uuid = frontend->call<ITestFrontend::createInputContext>("switch-commit-test");
        auto *ic = instance.inputContextManager().findByUUID(uuid);
        ic->focusIn();

        instance.toggle();
        expect(instance.inputMethod(ic) == "llm-ime", "the trigger key turns the IME on");
        frontend->call<ITestFrontend::keyEvent>(uuid, Key("a"), false);
        frontend->call<ITestFrontend::keyEvent>(uuid, Key("i"), false);
        expect(commits.empty(), "typing commits nothing: " + joined(commits));

        instance.toggle();
        expect(instance.inputMethod(ic) == "keyboard-us", "the trigger key turns the IME off");
        expect(commits == std::vector<std::string>{"あい"}, "turning the IME off commits the reading: " + joined(commits));

        commits.clear();
        instance.toggle();
        instance.toggle();
        expect(commits.empty(), "turning it off with nothing typed commits nothing: " + joined(commits));

        // In a conversion (F7, katakana, needs no server) the candidate shown is committed
        instance.toggle();
        frontend->call<ITestFrontend::keyEvent>(uuid, Key("a"), false);
        frontend->call<ITestFrontend::keyEvent>(uuid, Key("i"), false);
        frontend->call<ITestFrontend::keyEvent>(uuid, Key("F7"), false);
        expect(commits.empty(), "F7 commits nothing: " + joined(commits));
        instance.toggle();
        expect(commits == std::vector<std::string>{"アイ"},
               "turning the IME off in a conversion commits the candidate shown: " + joined(commits));

        frontend->call<ITestFrontend::destroyInputContext>(uuid);
        instance.exit();
    });
    instance.exec();
    std::cout << (failures == 0 ? "all passed" : std::to_string(failures) + " failed") << std::endl;
    return failures == 0 ? 0 : 1;
}
