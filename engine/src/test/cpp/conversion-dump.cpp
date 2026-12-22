// Answers requests of the engine with the C++ conversion, to compare its answers with those of the conversion
// server of version 1 (data-processing/src/main/python/eval/compare_cpp_java.py).
//
// Usage: conversion-dump <weights> <tokenizer.json> [hard_words.tsv] < requests > answers
// $SLM_IME_HISTORY (hints, substitute or both) and $SLM_IME_MOST_HINTS (the most hints of a reading, kMostHints when not set)
// change how the engine is set.
// Every input line is {"path": "/api/...", "request": {...}}; every output line is the answer, JSON, and the time
// it took. The history is kept in memory only, and Anthy gives the dictionary candidates.
#include "conversion/converter.h"

#include <cstdlib>
#include <chrono>
#include <iostream>
#include <string>

using namespace llmime::conversion;

int main(int argc, char **argv) {
    if (argc < 3) {
        std::cerr << "usage: conversion-dump <weights> <tokenizer.json> [hard_words.tsv] < requests\n";
        return 2;
    }
    ConverterSettings settings;
    settings.weightsPath = argv[1];
    settings.tokenizerPath = argv[2];
    if (argc > 3) {
        settings.hintsPath = argv[3]; // the words given to the model as hints
    }
    // How the user's choices are used, as $SLM_IME_HISTORY tells the engine: hints, substitute or both
    const char *use = std::getenv("SLM_IME_HISTORY");
    std::string how = use ? use : "both";
    settings.historyHints = how != "substitute";
    settings.historySubstitution = how != "hints";
    // How many words of the table are given to the model as hints at most, as $SLM_IME_MOST_HINTS tells the engine
    // (the default of the engine, kMostHints, when it is not set)
    if (const char *most = std::getenv("SLM_IME_MOST_HINTS")) {
        char *end = nullptr;
        long n = std::strtol(most, &end, 10);
        if (end == most || *end != '\0' || n < 1) {
            std::cerr << "SLM_IME_MOST_HINTS must be a positive number: " << most << "\n";
            return 2;
        }
        settings.mostHints = static_cast<size_t>(n);
    }
    std::unique_ptr<CandidateSource> anthy;
    try {
        anthy = std::make_unique<AnthyCandidates>();
    } catch (const std::exception &e) {
        std::cerr << "no Anthy: " << e.what() << "\n";
    }
    Converter converter(settings, std::move(anthy));
    std::string line;
    while (std::getline(std::cin, line)) {
        auto in = nlohmann::json::parse(line);
        auto t0 = std::chrono::steady_clock::now();
        auto answer = converter.post(in.at("path").get<std::string>(), in.at("request"));
        double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
        std::cout << nlohmann::json{{"answer", answer}, {"ms", ms}}.dump() << "\n";
    }
    return 0;
}
