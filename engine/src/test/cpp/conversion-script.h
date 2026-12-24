#pragma once
// The script of the conversions of the end-to-end tests: what each request of the engine is answered, and when.
// scripted-conversion.cpp (in the test addon of the engine) asks it, and the test writes it; it is a shared library
// so that the two see the same script.
#include <nlohmann/json.hpp>

#include <string>

namespace slmtest {

// Requests are named "<kind>:<reading>": "convert" (/api/segment-convert), "live" (the same with n = 1), "cand"
// (/api/segment-candidates) and "model" (/api/convert). A request without an answer in the script fails.

// Sets the answer of the requests named `name`, replacing an earlier one.
void answer(const std::string &name, const nlohmann::json &response);

// The number of requests named `name` that have arrived.
int arrived(const std::string &name);

// The number of threads that have ended after being answered a request named `name`: the engine has then handed the
// answer to its dispatcher.
int delivered(const std::string &name);

// Makes the requests named `name` fail.
void fail(const std::string &name);

// Makes the requests named `name` that arrive from now on wait until they are released.
void hold(const std::string &name);

// Answers one request named `name`, called by the converter of the test addon; throws for a failure.
nlohmann::json post(const std::string &path, const nlohmann::json &body);

// Lets the first `count` requests named `name` that arrived go on.
void release(const std::string &name, int count);

// Lets every request go on, now and later.
void releaseAll();

} // namespace slmtest
