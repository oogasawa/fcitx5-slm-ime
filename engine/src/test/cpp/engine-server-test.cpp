// The engine keeps working when the conversion server is absent, slow or answers what cannot be used. A server of this
// test stands for slm-ime-server; a fcitx5 instance with its test frontend runs the engine built here.
#include "local-conversion.h"
#include "testfrontend_public.h"

#include <arpa/inet.h>
#include <fcitx-utils/event.h>
#include <fcitx-utils/eventdispatcher.h>
#include <fcitx-utils/key.h>
#include <fcitx-utils/testing.h>
#include <fcitx/addonmanager.h>
#include <fcitx/inputcontextmanager.h>
#include <fcitx/inputmethodgroup.h>
#include <fcitx/inputmethodmanager.h>
#include <fcitx/instance.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>

#include <atomic>
#include <chrono>
#include <cstdlib>
#include <functional>
#include <iostream>
#include <memory>
#include <string>
#include <thread>
#include <vector>

using namespace fcitx;

namespace {
// How the server of this test answers
enum class Mode { Good, Slow, NotJson, WrongTypes, WrongCandidates, WrongReload };

std::atomic<Mode> mode{Mode::Good};
std::atomic<int> candidateRequests{0};
int failures = 0;

// The answer of the server to a request for `path`
std::string answerTo(const std::string &path) {
    const std::string segments = R"({"segments":[{"reading":"あい","candidates":["愛"]}]})";
    if (path == "/api/reload-dictionary") {
        return mode == Mode::WrongReload ? "<html>" : R"({"words":0})";
    }
    if (mode == Mode::NotJson) {
        return "<html>";
    }
    if (path == "/api/segment-convert") {
        return mode == Mode::WrongTypes ? R"({"segments":[{"reading":"あい","candidates":[1]}]})" : segments;
    }
    if (path == "/api/segment-candidates") {
        candidateRequests++;
        return mode == Mode::WrongCandidates ? R"({"candidates":[null]})" : R"({"candidates":["愛","藍"]})";
    }
    return R"({"output":"愛"})";
}

// Records the result of one check
void expect(bool ok, const std::string &what) {
    std::cout << (ok ? "ok   " : "FAIL ") << what << std::endl;
    if (!ok) {
        failures++;
    }
}

// Reads one request from `connection`, answers it and closes
void serve(int connection) {
    std::string request;
    char buffer[4096];
    for (;;) {
        ssize_t n = read(connection, buffer, sizeof buffer);
        if (n <= 0) {
            break;
        }
        request.append(buffer, static_cast<size_t>(n));
        size_t end = request.find("\r\n\r\n");
        size_t length = request.find("Content-Length: ");
        if (end != std::string::npos &&
            (length == std::string::npos || request.size() >= end + 4 + std::stoul(request.substr(length + 16)))) {
            break;
        }
    }
    size_t from = request.find(' ');
    std::string path = from == std::string::npos ? "" : request.substr(from + 1, request.find(' ', from + 1) - from - 1);
    if (mode == Mode::Slow) {
        std::this_thread::sleep_for(std::chrono::milliseconds(1500));
    }
    std::string body = answerTo(path);
    std::string response = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n"
                           "Content-Length: " + std::to_string(body.size()) + "\r\n\r\n" + body;
    send(connection, response.data(), response.size(), MSG_NOSIGNAL);
    close(connection);
}

// Whether post() throws std::runtime_error
bool fails(llm_ime::LocalConversion &conversion) {
    try {
        conversion.post("/api/segment-convert", {{"input", "あい"}});
    } catch (const std::runtime_error &) {
        return true;
    }
    return false;
}

// One thing to do, and what has to become true after it
struct Step {
    std::string what;
    std::function<void()> act;
    std::function<bool()> done;
};
} // namespace

int main() {
    // A port that refuses connections until listen() is called
    int listener = socket(AF_INET, SOCK_STREAM, 0);
    sockaddr_in address{};
    address.sin_family = AF_INET;
    address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    socklen_t size = sizeof address;
    if (bind(listener, reinterpret_cast<sockaddr *>(&address), size) != 0 ||
        getsockname(listener, reinterpret_cast<sockaddr *>(&address), &size) != 0) {
        std::cout << "FAIL no port for the server of the test" << std::endl;
        return 1;
    }
    std::string url = "http://127.0.0.1:" + std::to_string(ntohs(address.sin_port));
    setenv("SLM_IME_SERVER_URL", url.c_str(), 1);
    auto start = [listener] {
        listen(listener, 16);
        std::thread([listener] {
            for (;;) {
                int connection = accept(listener, nullptr, nullptr);
                if (connection < 0) {
                    return;
                }
                std::thread(serve, connection).detach();
            }
        }).detach();
    };

    setupTestingEnvironment(TEST_BINARY_DIR, {"lib"}, {"test-data"});
    char arg0[] = "engine-server-test";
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
    llm_ime::LocalConversion conversion;
    std::vector<Step> steps;
    std::unique_ptr<EventSourceTime> timer;
    ICUUID uuid;
    AddonInstance *frontend = nullptr;
    // Types a key; the thread of the keys must not wait for the server
    auto type = [&](const char *key) {
        auto before = std::chrono::steady_clock::now();
        frontend->call<ITestFrontend::keyEvent>(uuid, Key(key), false);
        expect(std::chrono::steady_clock::now() - before < std::chrono::milliseconds(500),
               std::string("the key ") + key + " does not wait for the server");
    };
    auto convert = [&] {
        commits.clear();
        type("a");
        type("i");
        type("space");
    };
    auto committed = [&](const std::string &text) {
        return [&commits, text] { return commits == std::vector<std::string>{text}; };
    };
    auto after = [](int ms) {
        auto since = std::make_shared<std::chrono::steady_clock::time_point>();
        return std::pair<std::function<void()>, std::function<bool()>>(
            [since] { *since = std::chrono::steady_clock::now(); },
            [since, ms] { return std::chrono::steady_clock::now() - *since > std::chrono::milliseconds(ms); });
    };
    auto pause = after(500);

    steps.push_back({"no server: the reading is committed", [&] {
                         expect(fails(conversion), "no server: post() throws");
                         convert();
                     }, committed("あい")});
    auto slow = after(3500);
    steps.push_back({"slow server: waited",
                     [&, slow] {
                        start();
                        mode = Mode::Slow;
                        convert();
                        expect(commits.empty(), "slow server: nothing is committed while waiting");
                        slow.first();
                    },
                     slow.second});
    steps.push_back({"slow server: Enter commits the conversion", [&] { type("Return"); }, committed("愛")});
    steps.push_back({"an answer that is not JSON: the reading is committed", [&] {
                         mode = Mode::NotJson;
                         expect(fails(conversion), "not JSON: post() throws std::runtime_error");
                         convert();
                     }, committed("あい")});
    steps.push_back({"a conversion of the wrong types: the reading is committed", [&] {
                         mode = Mode::WrongTypes;
                         convert();
                     }, committed("あい")});
    steps.push_back({"candidates of the wrong type are asked for", [&] {
                         mode = Mode::WrongCandidates;
                         candidateRequests = 0;
                         convert();
                     }, [] { return candidateRequests > 0; }});
    steps.push_back({"the engine takes that answer", pause.first, pause.second});
    steps.push_back({"candidates of the wrong type: Enter commits the conversion", [&] { type("Return"); },
                     committed("愛")});
    steps.push_back({"a reload of the dictionary that fails does not stop the conversion", [&] {
                         mode = Mode::WrongReload;
                         conversion.reloadHints();
                         expect(!fails(conversion), "reload answered wrongly: the conversion is still made");
                     }, [] { return true; }});

    size_t step = 0;
    bool acted = false;
    auto deadline = std::chrono::steady_clock::now();
    dispatcher.schedule([&]() {
        auto &manager = instance.inputMethodManager();
        InputMethodGroup group = manager.currentGroup();
        group.inputMethodList().clear();
        group.inputMethodList().push_back(InputMethodGroupItem("keyboard-us"));
        group.inputMethodList().push_back(InputMethodGroupItem("llm-ime"));
        group.setDefaultInputMethod("");
        manager.setGroup(group);
        frontend = instance.addonManager().addon("testfrontend");
        uuid = frontend->call<ITestFrontend::createInputContext>("engine-server-test");
        instance.inputContextManager().findByUUID(uuid)->focusIn();
        instance.toggle();

        timer = instance.eventLoop().addTimeEvent(
            CLOCK_MONOTONIC, now(CLOCK_MONOTONIC), 0, [&](EventSourceTime *source, uint64_t) {
                if (!acted) {
                    acted = true;
                    deadline = std::chrono::steady_clock::now() + std::chrono::seconds(10);
                    steps[step].act();
                } else if (steps[step].done()) {
                    expect(true, steps[step].what);
                    step++;
                    acted = false;
                } else if (std::chrono::steady_clock::now() > deadline) {
                    expect(false, steps[step].what);
                    step = steps.size();
                }
                if (step >= steps.size()) {
                    instance.exit();
                    return true;
                }
                source->setNextInterval(20000);
                source->setOneShot();
                return true;
            });
    });
    instance.exec();
    std::cout << (failures == 0 ? "all passed" : std::to_string(failures) + " failed") << std::endl;
    return failures == 0 ? 0 : 1;
}
