// LocalConversion for the end-to-end tests: linked into a test addon of the engine in place of local-conversion.cpp,
// it answers from the script of the test (conversion-script.h) instead of reading the model.
#include "conversion-script.h"
#include "local-conversion.h"

namespace llm_ime {

LocalConversion::LocalConversion() = default;

LocalConversion::~LocalConversion() = default;

nlohmann::json LocalConversion::post(const std::string &path, const nlohmann::json &body) {
    return slmtest::post(path, body);
}

} // namespace llm_ime
