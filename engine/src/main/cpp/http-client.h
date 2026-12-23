#pragma once

#include <string>
#include <nlohmann/json.hpp>

namespace llm_ime {

// Simple HTTP client of the conversion server.
class HttpClient {
public:
    explicit HttpClient(const std::string &baseUrl);
    ~HttpClient();

    // POST JSON to the given path, return parsed JSON response.
    nlohmann::json post(const std::string &path, const nlohmann::json &body);

private:
    std::string baseUrl_;
};

} // namespace llm_ime
