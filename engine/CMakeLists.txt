cmake_minimum_required(VERSION 3.16)
project(fcitx5-llm-ime VERSION 2.5.1 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)  # the fcitx5 headers of Fedora 44 and Debian sid use std::span
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Without a build type the compiler gets no optimisation, and the Eigen matrix code runs about 100 times slower
# (a conversion takes seconds instead of about 90 ms), so Release is the default
if(NOT CMAKE_BUILD_TYPE AND NOT CMAKE_CONFIGURATION_TYPES)
    set(CMAKE_BUILD_TYPE Release CACHE STRING "Build type" FORCE)
endif()

find_package(PkgConfig REQUIRED)
find_package(Fcitx5Core REQUIRED)
find_package(Fcitx5Module REQUIRED COMPONENTS Notifications)
find_package(nlohmann_json 3.2 REQUIRED)
# Eigen 3.3 or later (Ubuntu 24.04 has 3.4, Fedora 44 has 5): its configuration file accepts no other major version
# than the one asked for, so the version is checked here
find_package(Eigen3 REQUIRED NO_MODULE)
if(Eigen3_VERSION VERSION_LESS 3.3)
    message(FATAL_ERROR "Eigen 3.3 or later is needed (found ${Eigen3_VERSION})")
endif()


# fcitx5 addon install directory
include(GNUInstallDirs)
# Use fcitx5 macro to get addon install dir
set(FCITX_INSTALL_PKGDATADIR "${CMAKE_INSTALL_PREFIX}/share/fcitx5")
set(FCITX_INSTALL_ADDONDIR "${FCITX_INSTALL_PKGDATADIR}/addon")
set(FCITX_INSTALL_LIBDIR "${CMAKE_INSTALL_PREFIX}/${CMAKE_INSTALL_LIBDIR}/fcitx5")

# The conversion model, computed on the CPU with Eigen
add_library(slm-ime-model STATIC
    src/main/cpp/model/weights.cpp
    src/main/cpp/model/transformer.cpp
)
target_include_directories(slm-ime-model PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp)
target_link_libraries(slm-ime-model PUBLIC Eigen3::Eigen nlohmann_json::nlohmann_json)
set_target_properties(slm-ime-model PROPERTIES POSITION_INDEPENDENT_CODE ON)

# The conversion: the model, the readings of the bunsetsu and the candidates of Anthy
# Anthy is anthy on Debian and Ubuntu and anthy-unicode on Fedora, with the same API
pkg_search_module(ANTHY REQUIRED IMPORTED_TARGET anthy anthy-unicode)
add_library(slm-ime-conversion STATIC
    src/main/cpp/conversion/tokenizer.cpp
    src/main/cpp/conversion/reading-aligner.cpp
    src/main/cpp/conversion/anthy-candidates.cpp
    src/main/cpp/conversion/converter.cpp
    src/main/cpp/conversion/dictionary-hints.cpp
    src/main/cpp/conversion/hint-substitution.cpp
)
target_link_libraries(slm-ime-conversion PUBLIC slm-ime-model PkgConfig::ANTHY)
set_target_properties(slm-ime-conversion PROPERTIES POSITION_INDEPENDENT_CODE ON)

add_library(llm-ime MODULE
    src/main/cpp/llm-ime-engine.cpp
    src/main/cpp/local-conversion.cpp
)

target_link_libraries(llm-ime
    Fcitx5::Core
    slm-ime-conversion
)

target_include_directories(llm-ime PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp
)
# The labels of the configuration are English; po/ has their translations
target_compile_definitions(llm-ime PRIVATE FCITX_GETTEXT_DOMAIN="fcitx5-slm-ime"
                                           FCITX_INSTALL_LOCALEDIR="${CMAKE_INSTALL_FULL_LOCALEDIR}")

# slm-ime-keys shows the keys of every profile in a browser; the configuration has a button that starts it
target_compile_definitions(llm-ime PRIVATE SLM_IME_KEYS_PATH="${CMAKE_INSTALL_FULL_BINDIR}/slm-ime-keys")
add_executable(slm-ime-keys src/main/cpp/slm-ime-keys.cpp src/main/cpp/key-table.cpp)
target_include_directories(slm-ime-keys PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp)
target_link_libraries(slm-ime-keys PRIVATE Fcitx5::Core)
target_compile_definitions(slm-ime-keys PRIVATE FCITX_GETTEXT_DOMAIN="fcitx5-slm-ime"
                                                FCITX_INSTALL_LOCALEDIR="${CMAKE_INSTALL_FULL_LOCALEDIR}"
                                                SLM_IME_KEYS_PATH="${CMAKE_INSTALL_FULL_BINDIR}/slm-ime-keys"
                                                SLM_IME_DICTIONARY_PATH="${CMAKE_INSTALL_FULL_BINDIR}/slm-ime-dictionary")

# slm-ime-dictionary edits the user dictionary (Qt5, as fcitx5-configtool is); the configuration has a button that
# starts it. The window and the file functions are a library so that the test can use them without a display.
find_package(Qt5 REQUIRED COMPONENTS Widgets DBus)
set(CMAKE_AUTOMOC ON)
add_library(slm-ime-userdict STATIC src/main/cpp/userdict/user-dictionary-file.cpp
                                    src/main/cpp/userdict/dictionary-window.cpp)
target_include_directories(slm-ime-userdict PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp)
target_link_libraries(slm-ime-userdict PUBLIC Qt5::Widgets Qt5::DBus)
target_compile_definitions(slm-ime-userdict PRIVATE FCITX_INSTALL_LOCALEDIR="${CMAKE_INSTALL_FULL_LOCALEDIR}")
add_executable(slm-ime-dictionary src/main/cpp/slm-ime-dictionary.cpp)
target_link_libraries(slm-ime-dictionary PRIVATE slm-ime-userdict)
target_compile_definitions(slm-ime-dictionary PRIVATE FCITX_INSTALL_LOCALEDIR="${CMAKE_INSTALL_FULL_LOCALEDIR}")
target_compile_definitions(llm-ime PRIVATE SLM_IME_DICTIONARY_PATH="${CMAKE_INSTALL_FULL_BINDIR}/slm-ime-dictionary")

# The English words that stay letters in a Japanese reading
set(SLM_IME_WORDS_DIR "${CMAKE_INSTALL_FULL_DATADIR}/fcitx5-slm-ime")
target_compile_definitions(llm-ime PRIVATE SLM_IME_WORDS_DIR="${SLM_IME_WORDS_DIR}")

set_target_properties(llm-ime PROPERTIES
    PREFIX ""
    LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/lib"
)

# Translations
find_package(Gettext REQUIRED)
add_subdirectory(po)

# Install
install(TARGETS llm-ime DESTINATION "${FCITX_INSTALL_LIBDIR}")
install(TARGETS slm-ime-keys slm-ime-dictionary DESTINATION "${CMAKE_INSTALL_BINDIR}")
install(FILES src/main/cpp/llm-ime-addon.conf DESTINATION "${FCITX_INSTALL_ADDONDIR}" RENAME llm-ime.conf)
install(FILES src/main/cpp/llm-ime.conf DESTINATION "${FCITX_INSTALL_PKGDATADIR}/inputmethod" RENAME llm-ime.conf)
install(FILES src/main/data/english-words.txt src/main/data/english-words.copyright
              src/main/data/computing-words.txt DESTINATION "${SLM_IME_WORDS_DIR}")

# Tests that need no fcitx5: the reading and its cursor
enable_testing()
add_executable(romaji-test src/test/cpp/romaji-test.cpp)
target_include_directories(romaji-test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp)
add_test(NAME romaji-test COMMAND romaji-test ${CMAKE_CURRENT_SOURCE_DIR}/src/main/data)

# Tests that need no fcitx5: the committed text that stands for the text before the cursor and that can be taken back
add_executable(committed-text-test src/test/cpp/committed-text-test.cpp)
target_include_directories(committed-text-test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp)
add_test(NAME committed-text-test COMMAND committed-text-test)

# Tests that need no fcitx5: live conversion
add_executable(live-conversion-test src/test/cpp/live-conversion-test.cpp)
target_include_directories(live-conversion-test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp)
add_test(NAME live-conversion-test COMMAND live-conversion-test)
# Tests that need no fcitx5: the reading in other kinds of characters (F6 to F10)
add_executable(char-kinds-test src/test/cpp/char-kinds-test.cpp)
target_include_directories(char-kinds-test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp)
add_test(NAME char-kinds-test COMMAND char-kinds-test)

# Tests of the key binding profiles (the fcitx5 utilities read the keys)
add_executable(key-actions-test src/test/cpp/key-actions-test.cpp)
target_include_directories(key-actions-test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp)
target_link_libraries(key-actions-test PRIVATE Fcitx5::Utils)
add_test(NAME key-actions-test COMMAND key-actions-test)

# The table of the keys that slm-ime-keys shows: every operation once, in its group, with the keys of the profiles
add_executable(key-table-test src/test/cpp/key-table-test.cpp src/main/cpp/key-table.cpp)
target_include_directories(key-table-test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp)
add_test(NAME key-table-test COMMAND key-table-test)

# The configuration in three groups: every operation in one group, the keys of the profiles, save and load
add_executable(slm-ime-config-test src/test/cpp/slm-ime-config-test.cpp)
target_include_directories(slm-ime-config-test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp)
target_link_libraries(slm-ime-config-test PRIVATE Fcitx5::Core)
target_compile_definitions(slm-ime-config-test PRIVATE FCITX_GETTEXT_DOMAIN="fcitx5-slm-ime" SLM_IME_KEYS_PATH="slm-ime-keys"
                                                      SLM_IME_DICTIONARY_PATH="slm-ime-dictionary")
add_test(NAME slm-ime-config-test COMMAND slm-ime-config-test)

# Turning the IME off commits the reading shown: a fcitx5 instance with its test frontend and test keyboard runs the
# engine built here, found by the configuration files of the addon copied under test-data
find_package(Fcitx5Module REQUIRED COMPONENTS TestFrontend)
configure_file(src/main/cpp/llm-ime-addon.conf ${CMAKE_BINARY_DIR}/test-data/addon/llm-ime.conf COPYONLY)
configure_file(src/main/cpp/llm-ime.conf ${CMAKE_BINARY_DIR}/test-data/inputmethod/llm-ime.conf COPYONLY)
add_executable(switch-commit-test src/test/cpp/switch-commit-test.cpp)
target_link_libraries(switch-commit-test PRIVATE Fcitx5::Core Fcitx5::Module::TestFrontend)
target_compile_definitions(switch-commit-test PRIVATE TEST_BINARY_DIR="${CMAKE_BINARY_DIR}")
add_dependencies(switch-commit-test llm-ime)
add_test(NAME switch-commit-test COMMAND switch-commit-test)

# End-to-end tests of the keys: the engine linked with a converter that answers from the script of the test, in a
# test addon of its own (e2e-data names it as llm-ime)
add_library(slm-ime-script SHARED src/test/cpp/conversion-script.cpp)
target_link_libraries(slm-ime-script PUBLIC nlohmann_json::nlohmann_json)
add_library(llm-ime-scripted MODULE src/main/cpp/llm-ime-engine.cpp src/test/cpp/scripted-conversion.cpp)
target_include_directories(llm-ime-scripted PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp)
target_link_libraries(llm-ime-scripted PRIVATE Fcitx5::Core slm-ime-script)
target_compile_definitions(llm-ime-scripted PRIVATE FCITX_GETTEXT_DOMAIN="fcitx5-slm-ime"
    FCITX_INSTALL_LOCALEDIR="${CMAKE_INSTALL_FULL_LOCALEDIR}" SLM_IME_KEYS_PATH="slm-ime-keys"
    SLM_IME_DICTIONARY_PATH="slm-ime-dictionary" SLM_IME_WORDS_DIR="${CMAKE_CURRENT_SOURCE_DIR}/src/main/data")
set_target_properties(llm-ime-scripted PROPERTIES PREFIX "" LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/lib")
file(READ src/main/cpp/llm-ime-addon.conf E2E_ADDON_CONF)
string(REPLACE "Library=llm-ime" "Library=llm-ime-scripted" E2E_ADDON_CONF "${E2E_ADDON_CONF}")
file(WRITE ${CMAKE_BINARY_DIR}/e2e-data/addon/llm-ime.conf "${E2E_ADDON_CONF}")
configure_file(src/main/cpp/llm-ime.conf ${CMAKE_BINARY_DIR}/e2e-data/inputmethod/llm-ime.conf COPYONLY)
add_executable(engine-e2e-test src/test/cpp/engine-e2e-test.cpp)
target_link_libraries(engine-e2e-test PRIVATE Fcitx5::Core Fcitx5::Module::TestFrontend slm-ime-script)
target_compile_definitions(engine-e2e-test PRIVATE TEST_BINARY_DIR="${CMAKE_BINARY_DIR}")
add_dependencies(engine-e2e-test llm-ime-scripted)
foreach(scenario take-back-then-escape
        take-back-model-conversion
        resize-bunsetsu-fails
        resize-rest-mismatches
        resize-single-kanji-fails
        resize-model-conversion
        digit-after-conversion
        digit-while-choosing
        number-keeps-symbols
        english-word-kept
        english-candidate
        next-page-before-list
        late-prefetch
        retype-same-reading
        take-back-in-private-field
        release-while-waiting
        space-without-reading
        backspace-kana
        left-inside-kana
        delete-inside-kana
        backspace-inside-kana
        live-conversion-on
        live-conversion-off)
    add_test(NAME e2e-${scenario} COMMAND engine-e2e-test ${scenario})
    set_tests_properties(e2e-${scenario} PROPERTIES TIMEOUT 60)
endforeach()

# The same keys when the system gives no more threads: the engine converts all the same and can end
add_library(no-threads MODULE src/test/cpp/no-threads.cpp)
foreach(scenario take-back-model-conversion resize-model-conversion)
    add_test(NAME no-threads-${scenario} COMMAND engine-e2e-test ${scenario})
    set_tests_properties(no-threads-${scenario} PROPERTIES TIMEOUT 20 ENVIRONMENT LD_PRELOAD=$<TARGET_FILE:no-threads>)
endforeach()

# The conversion without the model: readings, the ends put back, Anthy (tests of the Java conversion server of
# version 1)
add_executable(conversion-test src/test/cpp/conversion-test.cpp)
target_link_libraries(conversion-test PRIVATE slm-ime-conversion)
add_test(NAME conversion-test COMMAND conversion-test)
add_executable(dictionary-window-test src/test/cpp/dictionary-window-test.cpp)
target_link_libraries(dictionary-window-test PRIVATE slm-ime-userdict)
add_test(NAME dictionary-window-test COMMAND dictionary-window-test)
add_executable(hints-test src/test/cpp/hints-test.cpp)
find_package(Threads REQUIRED)
target_link_libraries(hints-test PRIVATE slm-ime-conversion Threads::Threads)
add_test(NAME hints-test COMMAND hints-test ${CMAKE_CURRENT_SOURCE_DIR}/src/test/cpp/data/hints)

# A damaged weights file is refused, never read past its end (a tiny model is written by the test)
add_executable(weights-test src/test/cpp/weights-test.cpp)
target_link_libraries(weights-test PRIVATE slm-ime-model)
add_test(NAME weights-test COMMAND weights-test WORKING_DIRECTORY ${CMAKE_CURRENT_BINARY_DIR})

# The live conversion and Space ask for the same reading: the model runs once for both (a tiny model is written)
add_executable(recent-answers-test src/test/cpp/recent-answers-test.cpp)
target_link_libraries(recent-answers-test PRIVATE slm-ime-conversion)
add_test(NAME recent-answers-test COMMAND recent-answers-test WORKING_DIRECTORY ${CMAKE_CURRENT_BINARY_DIR})

# The model against the answers of PyTorch (needs SLM_IME_WEIGHTS and SLM_IME_GOLDEN; skipped without them)
add_executable(model-check src/test/cpp/model-check.cpp)
target_link_libraries(model-check PRIVATE slm-ime-model)
add_test(NAME model-check COMMAND model-check)
set_tests_properties(model-check PROPERTIES SKIP_RETURN_CODE 77)

# A file of earlier choices left by an older version changes nothing (a tiny model is written by the test)
add_executable(history-unused-test src/test/cpp/history-unused-test.cpp src/main/cpp/local-conversion.cpp)
target_include_directories(history-unused-test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp)
target_link_libraries(history-unused-test PRIVATE slm-ime-conversion Fcitx5::Utils)
add_test(NAME history-unused-test COMMAND history-unused-test WORKING_DIRECTORY ${CMAKE_CURRENT_BINARY_DIR})

# Answers requests with the C++ conversion, to compare them with those of the server of version 1
add_executable(conversion-dump src/test/cpp/conversion-dump.cpp)
target_link_libraries(conversion-dump PRIVATE slm-ime-conversion)

# Types into the installed engine; built on request by the release program, never packaged
add_executable(release-typing EXCLUDE_FROM_ALL src/test/cpp/release-typing.cpp)
target_link_libraries(release-typing PRIVATE Fcitx5::Core Fcitx5::Module::TestFrontend)
