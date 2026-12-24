#pragma once
/**
 * @file
 * The conversion inside the engine, in the same process. It answers the requests in the form that version 1 of the
 * engine sent to its conversion server (post("/api/segment-convert", ...) and the others); this version has no
 * server, and the engine calls this class with the same requests.
 *
 * The model is in $SLM_IME_MODEL_DIR, or /usr/share/slm-ime/model: model.safetensors and tokenizer.json, and the
 * words given to it as hints are those of the user dictionary, $XDG_DATA_HOME/slm-ime/user_dictionary.tsv
 * ($SLM_IME_HINTS names another table); the engine does not read hard_words.tsv.
 * Anthy gives the dictionary candidates; without Anthy there are none.
 */
#include <nlohmann/json.hpp>

#include <atomic>
#include <future>
#include <memory>
#include <string>

namespace llmime::conversion {
class Converter;
}

namespace llm_ime {

/**
 * The conversion run inside the engine, taking the requests that version 1 sent to its conversion server; the model is
 * read on another thread at construction.
 *
 * The engine owns one instance. It calls {@link llm_ime::LocalConversion::post} while it handles the keys and from a
 * worker thread that fetches a conversion, and {@link llm_ime::LocalConversion::reloadHints} when its configuration is
 * read again. The work is done by {@code llmime::conversion::Converter}.
 */
class LocalConversion {
    /** The converter, ready when the model has been read (or holding the error of reading it). */
    std::shared_future<std::shared_ptr<llmime::conversion::Converter>> converter_;
    /** Set when the user dictionary was changed: the next conversion reads the table of hints again first. */
    std::atomic<bool> hintsDirty_{false};
public:
    /**
     * Starts reading the model in the background, so that the first conversion does not wait for it.
     *
     * Returns at once; a failure to read the model is kept for {@link llm_ime::LocalConversion::post} to report.
     */
    LocalConversion();
    /**
     * Destroys the converter.
     */
    ~LocalConversion();

    /**
     * Answers a request in the form of the conversion server of version 1; waits until the model is read.
     *
     * If the user dictionary was changed since the last call, it is read again first; a failure to read it is logged
     * and the old one stays.
     *
     * @param path the path of the request, for example "/api/segment-convert"
     * @param body the body of the request
     * @return the body of the answer
     * @throws std::runtime_error if the model could not be read
     * @throws std::exception if the converter fails on the request; the failure is logged first
     */
    nlohmann::json post(const std::string &path, const nlohmann::json &body);

    /**
     * Tells that the user dictionary was changed: it is read again before the next conversion.
     *
     * It only sets a flag and never reads the table on the thread that calls it, which may be the one that handles
     * the keys, while the model is still being read.
     */
    void reloadHints() { hintsDirty_ = true; }
};
} // namespace llm_ime
