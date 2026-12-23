// Types a reading into the installed engine and prints what it commits. A fcitx5 instance is started in this process
// with the addons installed on the system (the packaged llm-ime.so) and the test frontend of fcitx5; no display and
// no D-Bus are needed. Used by the release program (data-processing/plan) to check installed packages.
//
// usage: release-typing ROMAJI   (prints "committed: TEXT")
#include "testfrontend_public.h"
#include <fcitx-utils/eventdispatcher.h>
#include <fcitx-utils/event.h>
#include <fcitx-utils/key.h>
#include <fcitx/addonmanager.h>
#include <fcitx/inputcontextmanager.h>
#include <fcitx/inputmethodgroup.h>
#include <fcitx/inputmethodmanager.h>
#include <fcitx/instance.h>
#include <iostream>
#include <memory>
#include <string>

using namespace fcitx;

namespace {

// the time a conversion may take, the first one including the loading of the model
constexpr uint64_t CONVERSION_WAIT_USEC = 20 * 1000 * 1000;

int run(const std::string &romaji) {
    char arg0[] = "release-typing";
    char arg1[] = "--disable=all";
    char arg2[] = "--enable=testfrontend,llm-ime";
    char *argv[] = {arg0, arg1, arg2};
    Instance instance(3, argv);
    instance.addonManager().registerDefaultLoader(nullptr);
    EventDispatcher dispatcher;
    dispatcher.attach(&instance.eventLoop());

    std::string committed;
    auto watcher = instance.watchEvent(EventType::InputContextCommitString, EventWatcherPhase::PreInputMethod,
                                       [&committed](Event &event) {
                                           committed += static_cast<CommitStringEvent &>(event).text();
                                       });
    std::unique_ptr<EventSourceTime> timer;
    dispatcher.schedule([&]() {
        auto &manager = instance.inputMethodManager();
        InputMethodGroup group = manager.currentGroup();
        group.inputMethodList().clear();
        group.inputMethodList().push_back(InputMethodGroupItem("llm-ime"));
        group.setDefaultInputMethod("llm-ime");
        manager.setGroup(group);

        auto *frontend = instance.addonManager().addon("testfrontend");
        if (!frontend) {
            std::cerr << "error: the test frontend of fcitx5 is not installed" << std::endl;
            instance.exit();
            return;
        }
        auto uuid = frontend->call<ITestFrontend::createInputContext>("release-typing");
        auto *ic = instance.inputContextManager().findByUUID(uuid);
        ic->focusIn();
        instance.setCurrentInputMethod(ic, "llm-ime", false);
        if (instance.inputMethod(ic) != "llm-ime") {
            std::cerr << "error: the input method llm-ime is not available" << std::endl;
            instance.exit();
            return;
        }
        for (char c : romaji) {
            frontend->call<ITestFrontend::keyEvent>(uuid, Key(std::string(1, c)), false);
        }
        frontend->call<ITestFrontend::keyEvent>(uuid, Key("space"), false);
        timer = instance.eventLoop().addTimeEvent(
            CLOCK_MONOTONIC, now(CLOCK_MONOTONIC) + CONVERSION_WAIT_USEC, 0,
            [&instance, frontend, uuid](EventSourceTime *, uint64_t) {
                frontend->call<ITestFrontend::keyEvent>(uuid, Key("Return"), false);
                instance.exit();
                return true;
            });
    });
    instance.exec();
    std::cout << "committed: " << committed << std::endl;
    return committed.empty() ? 1 : 0;
}

} // namespace

int main(int argc, char **argv) {
    if (argc != 2) {
        std::cerr << "usage: release-typing ROMAJI" << std::endl;
        return 2;
    }
    return run(argv[1]);
}
