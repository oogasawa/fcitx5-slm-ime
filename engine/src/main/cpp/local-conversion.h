#pragma once
// The conversion inside the engine. It answers the requests that the engine sent to the conversion server of
// version 1 (post("/api/segment-convert", ...) and the others), so that the engine calls it as it called the server.
//
// The model is in $SLM_IME_MODEL_DIR, or /usr/share/slm-ime/model: slm-ime-weights.bin and tokenizer.json, and the
// words given to it as hints are those of the user dictionary, $XDG_DATA_HOME/slm-ime/user_dictionary.tsv
// ($SLM_IME_HINTS names another table); the engine does not read hard_words.tsv. The
// choices of the user are kept in $XDG_DATA_HOME/slm-ime/user_history.tsv, the file of version 1. Anthy gives the
// dictionary candidates; without Anthy there are none.
#include <nlohmann/json.hpp>

#include <atomic>
#include <future>
#include <memory>
#include <string>

namespace llmime::conversion {
class Converter;
}

namespace llm_ime {

class LocalConversion {
public:
    // Starts reading the model in the background, so that the first conversion does not wait for it.
    LocalConversion();
    ~LocalConversion();

    // Waits until the model is read. Throws std::runtime_error when it could not be read.
    nlohmann::json post(const std::string &path, const nlohmann::json &body);

    // Whether the choices of the user are used and added to (Converter::setHistoryUsed). May be called at any time,
    // also before the model is read; it takes effect with the next post().
    void setHistoryUsed(bool used) { historyUsed_ = used; }

    // The user dictionary was changed: it is read again before the next conversion (never on the thread that calls
    // this, which may be the one that handles the keys, while the model is still being read).
    void reloadHints() { hintsDirty_ = true; }

private:
    std::atomic<bool> hintsDirty_{false};
    std::shared_future<std::shared_ptr<llmime::conversion::Converter>> converter_;
    std::atomic<bool> historyUsed_{true};
};

} // namespace llm_ime
