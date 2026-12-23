#pragma once
// The conversion, asked of the Java conversion server of this user (slm-ime-server) over HTTP on the loopback
// address. The engine of version 2 asks its converter in the same way, post(path, body).
//
// The server computes the model and reads the user dictionary; it is told to read the dictionary again when the
// engine learns that it was changed.
#include <nlohmann/json.hpp>

#include <atomic>
#include <string>

#include "http-client.h"

namespace llm_ime {

class LocalConversion {
    HttpClient client_;
    // Set when the user dictionary was changed: the next conversion first tells the server to read it again
    std::atomic<bool> hintsDirty_{false};
public:
    // A client of the server on its port; nothing is sent until the first request.
    LocalConversion();

    // The answer of the server. Throws std::runtime_error when the server gives none.
    nlohmann::json post(const std::string &path, const nlohmann::json &body);

    // The user dictionary was changed: the server reads it again before the next conversion (nothing is sent on the
    // thread that calls this, which may be the one that handles the keys).
    void reloadHints() { hintsDirty_ = true; }
};
} // namespace llm_ime
