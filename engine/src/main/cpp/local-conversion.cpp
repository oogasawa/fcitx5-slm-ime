#include "local-conversion.h"

#include "conversion/converter.h"

#include <fcitx-utils/log.h>

#include <cstdlib>
#include <filesystem>
#include <stdexcept>

namespace llm_ime {

namespace {

using llmime::conversion::AnthyCandidates;
using llmime::conversion::CandidateSource;
using llmime::conversion::Converter;
using llmime::conversion::ConverterSettings;

/**
 * Reads an environment variable.
 *
 * @param name the name of the variable
 * @param otherwise the value to give when the variable is unset or empty
 * @return the value of {@code name}, or {@code otherwise}
 */
std::string environment(const char *name, const std::string &otherwise) {
    const char *value = std::getenv(name);
    return value != nullptr && *value != '\0' ? value : otherwise;
}

/**
 * Reads the model and the user dictionary and builds the converter; the first conversion is run here as a warm-up.
 *
 * Makes the data directory ($XDG_DATA_HOME/slm-ime) readable by the user only, because the user dictionary holds the
 * words of the user. Without Anthy the converter has no dictionary candidates, and a warning is logged.
 *
 * @return the converter, ready for use
 * @throws std::exception if the model or the tokenizer cannot be read
 */
std::shared_ptr<Converter> load() {
    std::string model = environment("SLM_IME_MODEL_DIR", "/usr/share/slm-ime/model");
    std::filesystem::path data =
        std::filesystem::path(environment("XDG_DATA_HOME", environment("HOME", ".") + "/.local/share")) / "slm-ime";
    // The user dictionary holds words of the user: only the user may read the directory
    std::error_code ignored;
    std::filesystem::create_directories(data, ignored);
    std::filesystem::permissions(data, std::filesystem::perms::owner_all, ignored);

    ConverterSettings settings;
    settings.weightsPath = model + "/model.safetensors";
    settings.tokenizerPath = model + "/tokenizer.json";
    // The words given to the model as hints: the user dictionary ($SLM_IME_HINTS names another table, for tests). The
    // table may not exist: the model then gets no hints. The distributed dictionary of terms, hard_words.tsv, is not
    // read: the user takes words from it into the user dictionary.
    settings.hintsPath = environment("SLM_IME_HINTS", (data / "user_dictionary.tsv").string());
    std::unique_ptr<CandidateSource> anthy;
    try {
        anthy = std::make_unique<AnthyCandidates>();
    } catch (const std::exception &e) {
        FCITX_WARN() << "slm-ime: no dictionary candidates: " << e.what();
    }
    auto converter = std::make_shared<Converter>(settings, std::move(anthy));
    if (!converter->hintsProblem().empty()) {
        FCITX_WARN() << "slm-ime: the user dictionary gives no hints: " << converter->hintsProblem();
    }
    // One conversion reads the pages of the weights from the disk now, not at the first key of the user.
    converter->translate(U"あ", U"");
    return converter;
}
} // namespace

// A failure of load() is logged here and left in the future for post() to report.
LocalConversion::LocalConversion() : converter_(std::async(std::launch::async, [] {
                                         try {
                                             return load();
                                         } catch (const std::exception &e) {
                                             FCITX_ERROR() << "slm-ime: the model could not be read: " << e.what();
                                             throw;
                                         }
                                     }).share()) {}

// Defined here so that Converter is a complete type where the pointer to it is destroyed.
LocalConversion::~LocalConversion() = default;

// The failure of the converter is logged without the typed text, and thrown again.
nlohmann::json LocalConversion::post(const std::string &path, const nlohmann::json &body) {
    std::shared_ptr<Converter> converter;
    try {
        converter = converter_.get();
    } catch (const std::exception &e) {
        throw std::runtime_error(std::string("no model: ") + e.what());
    }
    if (hintsDirty_.exchange(false)) {
        try {
            FCITX_INFO() << "slm-ime: the user dictionary was read again: " << converter->reloadHints() << " words";
        } catch (const std::exception &e) {
            FCITX_WARN() << "slm-ime: the user dictionary could not be read, the old one stays: " << e.what();
        }
    }
    try {
        return converter->post(path, body);
    } catch (const std::exception &e) {
        // The callers go on without the answer, so this is the only record. The typed text is not written.
        FCITX_WARN() << "slm-ime: " << path << " failed: " << e.what();
        throw;
    }
}
} // namespace llm_ime
