#include "local-conversion.h"

#include <fcitx-utils/log.h>

#include <stdexcept>

namespace llm_ime {

namespace {
// The port of slm-ime-server
constexpr const char *kServerUrl = "http://localhost:8190";
} // namespace

// Only remembers the address; see the declaration.
LocalConversion::LocalConversion() : client_(kServerUrl) {}

// Tells the server of a changed dictionary first, then sends the request.
nlohmann::json LocalConversion::post(const std::string &path, const nlohmann::json &body) {
    if (hintsDirty_.exchange(false)) {
        try {
            nlohmann::json answer = client_.post("/api/reload-dictionary", nlohmann::json::object());
            FCITX_INFO() << "slm-ime: the user dictionary was read again: " << answer.value("words", 0) << " words";
        } catch (const std::exception &e) {
            hintsDirty_ = true;  // tried again before the next request
            FCITX_WARN() << "slm-ime: the server did not read the user dictionary again: " << e.what();
        }
    }
    try {
        return client_.post(path, body);
    } catch (const std::runtime_error &) {
        throw;
    } catch (const std::exception &e) {
        throw std::runtime_error(std::string("the answer of the server cannot be read: ") + e.what());
    }
}
} // namespace llm_ime
