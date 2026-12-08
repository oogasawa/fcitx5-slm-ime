// The requests the engine makes on its own carry the background mark, and the live conversion is asked for at a
// punctuation mark and not every few characters. A fcitx5 instance runs the engine built here with the test frontend;
// a server on the engine's port (8190) answers like the conversion server and keeps every request it gets.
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
#include <fcitx/inputpanel.h>
#include <fcitx/instance.h>
#include <netinet/in.h>
#include <nlohmann/json.hpp>
#include <sys/socket.h>
#include <unistd.h>
#include <atomic>
#include <iostream>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

using namespace fcitx;
using json = nlohmann::json;

static int failures = 0;

static void expect(bool ok, const std::string &what) {
    std::cout << (ok ? "ok   " : "FAIL ") << what << std::endl;
    if (!ok) {
        failures++;
    }
}

// A server on 127.0.0.1:8190 that answers every conversion with 今日は、 and keeps the requests it got.
class FakeServer {
public:
    struct Request {
        std::string path;
        json body;
    };

    bool start() {
        fd_ = socket(AF_INET, SOCK_STREAM, 0);
        int one = 1;
        setsockopt(fd_, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
        sockaddr_in addr{};
        addr.sin_family = AF_INET;
        addr.sin_port = htons(8190);
        addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        if (bind(fd_, reinterpret_cast<sockaddr *>(&addr), sizeof(addr)) != 0 || listen(fd_, 16) != 0) {
            return false;
        }
        thread_ = std::thread([this]() { serve(); });
        return true;
    }

    void stop() {
        stopping_ = true;
        shutdown(fd_, SHUT_RDWR);
        close(fd_);
        thread_.join();
    }

    // The requests to `path` got so far
    std::vector<Request> requests(const std::string &path) {
        std::lock_guard<std::mutex> lock(mutex_);
        std::vector<Request> found;
        for (const auto &r : requests_) {
            if (r.path == path) {
                found.push_back(r);
            }
        }
        return found;
    }

private:
    void serve() {
        while (!stopping_) {
            int client = accept(fd_, nullptr, nullptr);
            if (client < 0) {
                continue;
            }
            std::string data;
            char buf[4096];
            size_t headerEnd = std::string::npos;
            size_t length = 0;
            while (true) {
                ssize_t n = recv(client, buf, sizeof(buf), 0);
                if (n <= 0) {
                    break;
                }
                data.append(buf, n);
                if (headerEnd == std::string::npos && (headerEnd = data.find("\r\n\r\n")) != std::string::npos) {
                    for (const char *name : {"Content-Length: ", "content-length: "}) {
                        size_t at = data.find(name);
                        if (at != std::string::npos && at < headerEnd) {
                            length = std::stoul(data.substr(at + std::string(name).size()));
                        }
                    }
                }
                if (headerEnd != std::string::npos && data.size() >= headerEnd + 4 + length) {
                    break;
                }
            }
            std::string target = data.substr(data.find(' ') + 1);
            target = target.substr(0, target.find(' '));
            std::string path = target.substr(0, target.find('?'));
            std::string body = headerEnd == std::string::npos ? "" : data.substr(headerEnd + 4, length);
            {
                std::lock_guard<std::mutex> lock(mutex_);
                requests_.push_back({path, body.empty() ? json() : json::parse(body, nullptr, false)});
            }
            std::string answer = "{}";
            if (path == "/api/convert" || path == "/api/segment-candidates") {
                answer = R"({"candidates":["今日は、"],"output":"今日は、"})";
            } else if (path == "/api/segment-convert") {
                answer = R"({"segments":[{"reading":"きょうは、","candidates":["今日は、"]}]})";
            } else if (path == "/api/predict") {
                answer = "[]";
            }
            std::string response = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " +
                                    std::to_string(answer.size()) + "\r\nConnection: close\r\n\r\n" + answer;
            send(client, response.data(), response.size(), 0);
            close(client);
        }
    }

    int fd_ = -1;
    std::atomic<bool> stopping_{false};
    std::thread thread_;
    std::mutex mutex_;
    std::vector<Request> requests_;
};

static bool background(const FakeServer::Request &r, const std::string &kind) {
    return r.body.is_object() && r.body.contains("background") && r.body["background"] == kind;
}

// The requests to `path` marked `kind` in the background, or, `kind` being empty, not marked
static std::vector<FakeServer::Request> marked(FakeServer &server, const std::string &path, const std::string &kind) {
    std::vector<FakeServer::Request> found;
    for (auto &r : server.requests(path)) {
        if (kind.empty() ? !(r.body.is_object() && r.body.contains("background")) : background(r, kind)) {
            found.push_back(r);
        }
    }
    return found;
}

static std::string preeditOf(InputContext *ic) {
    return ic->inputPanel().clientPreedit().toString() + ic->inputPanel().preedit().toString();
}

int main() {
    FakeServer server;
    if (!server.start()) {
        std::cout << "FAIL the port 8190 is taken" << std::endl;
        return 1;
    }
    setupTestingEnvironment(TEST_BINARY_DIR, {"lib"}, {"test-data"});
    char arg0[] = "live-priority-test";
    char arg1[] = "--disable=all";
    char arg2[] = "--enable=testim,testfrontend,llm-ime";
    char *argv[] = {arg0, arg1, arg2};
    Instance instance(3, argv);
    instance.addonManager().registerDefaultLoader(nullptr);
    EventDispatcher dispatcher;
    dispatcher.attach(&instance.eventLoop());

    AddonInstance *frontend = nullptr;
    ICUUID uuid{};
    InputContext *ic = nullptr;
    std::vector<std::unique_ptr<EventSourceTime>> timers;
    // runs `step` `ms` milliseconds from now, on the event loop, so that the answers of the server come meanwhile
    auto after = [&](int ms, std::function<void()> step) {
        timers.push_back(instance.eventLoop().addTimeEvent(
            CLOCK_MONOTONIC, now(CLOCK_MONOTONIC) + static_cast<uint64_t>(ms) * 1000, 0,
            [step](EventSourceTime *, uint64_t) {
                step();
                return true;
            }));
    };
    auto type = [&](const std::string &keys) {
        for (char c : keys) {
            frontend->call<ITestFrontend::keyEvent>(uuid, Key(std::string(1, c) == "," ? "comma" : std::string(1, c)),
                                                    false);
        }
    };

    dispatcher.schedule([&]() {
        auto &manager = instance.inputMethodManager();
        InputMethodGroup group = manager.currentGroup();
        group.inputMethodList().clear();
        group.inputMethodList().push_back(InputMethodGroupItem("keyboard-us"));
        group.inputMethodList().push_back(InputMethodGroupItem("llm-ime"));
        group.setDefaultInputMethod("");
        manager.setGroup(group);
        frontend = instance.addonManager().addon("testfrontend");
        uuid = frontend->call<ITestFrontend::createInputContext>("live-priority-test");
        ic = instance.inputContextManager().findByUUID(uuid);
        ic->focusIn();
        instance.toggle();
        expect(instance.inputMethod(ic) == "llm-ime", "the IME is on");

        // twelve characters without a punctuation mark: no live conversion while typing (the pause is 1000 ms)
        type("aiueoaiueoai");
        after(300, [&]() {
            expect(server.requests("/api/segment-convert").empty(),
                   "no live conversion for 12 characters typed: " +
                       std::to_string(server.requests("/api/segment-convert").size()));
            instance.toggle();  // commits the reading
            instance.toggle();

            // a punctuation mark: the live conversion, asked for in the background
            type("kyouha,");
            after(500, [&]() {
                auto converts = server.requests("/api/segment-convert");
                expect(converts.size() == 1, "one live conversion at the comma: " + std::to_string(converts.size()));
                expect(!converts.empty() && converts.back().body.value("input", "") == "きょうは、" &&
                           background(converts.back(), "live"),
                       "it is marked live: " + (converts.empty() ? std::string() : converts.back().body.dump()));
                // the reading ends with a punctuation mark: its last bunsetsu is converted too
                expect(preeditOf(ic).find("今日は、") != std::string::npos, "it is shown: " + preeditOf(ic));

                // Space: the conversion the user asked for, not marked
                frontend->call<ITestFrontend::keyEvent>(uuid, Key("space"), false);
                after(500, [&]() {
                    auto segments = marked(server, "/api/segment-convert", "");
                    expect(segments.size() == 1 && segments[0].body.is_object() &&
                               !segments[0].body.contains("background"),
                           "Space's request is not marked: " +
                               (segments.empty() ? std::string("none") : segments[0].body.dump()));
                    auto fetched = server.requests("/api/segment-candidates");
                    expect(!fetched.empty() && background(fetched[0], "candidates"),
                           "the candidates fetched ahead are marked: " +
                               (fetched.empty() ? std::string("none") : fetched[0].body.dump()));
                    frontend->call<ITestFrontend::destroyInputContext>(uuid);
                    instance.exit();
                });
            });
        });
    });
    instance.exec();
    server.stop();
    std::cout << (failures == 0 ? "all passed" : std::to_string(failures) + " failed") << std::endl;
    return failures == 0 ? 0 : 1;
}
