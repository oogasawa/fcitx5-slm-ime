cmake_minimum_required(VERSION 3.16)
project(fcitx5-llm-ime VERSION 1.5.0 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)  # the fcitx5 headers of Fedora 44 and Debian sid use std::span
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Without a build type the compiler gets no optimisation, so Release is the default
if(NOT CMAKE_BUILD_TYPE AND NOT CMAKE_CONFIGURATION_TYPES)
    set(CMAKE_BUILD_TYPE Release CACHE STRING "Build type" FORCE)
endif()

find_package(PkgConfig REQUIRED)
find_package(Fcitx5Core REQUIRED)
find_package(Fcitx5Module REQUIRED COMPONENTS Notifications)
find_package(nlohmann_json 3.2 REQUIRED)
find_package(CURL REQUIRED)

# fcitx5 addon install directory
include(GNUInstallDirs)
# Use fcitx5 macro to get addon install dir
set(FCITX_INSTALL_PKGDATADIR "${CMAKE_INSTALL_PREFIX}/share/fcitx5")
set(FCITX_INSTALL_ADDONDIR "${FCITX_INSTALL_PKGDATADIR}/addon")
set(FCITX_INSTALL_LIBDIR "${CMAKE_INSTALL_PREFIX}/${CMAKE_INSTALL_LIBDIR}/fcitx5")

add_library(llm-ime MODULE
    src/main/cpp/llm-ime-engine.cpp
    src/main/cpp/local-conversion.cpp
    src/main/cpp/http-client.cpp
)

target_link_libraries(llm-ime
    Fcitx5::Core
    CURL::libcurl
    nlohmann_json::nlohmann_json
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

# Tests that need no fcitx5: the cursor of the reading
enable_testing()
add_executable(romaji-test src/test/cpp/romaji-test.cpp)
target_include_directories(romaji-test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp)
add_test(NAME romaji-test COMMAND romaji-test)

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

# The server is absent, slow or answers wrongly: the engine keeps working
add_executable(engine-server-test src/test/cpp/engine-server-test.cpp src/main/cpp/local-conversion.cpp
                                  src/main/cpp/http-client.cpp)
target_include_directories(engine-server-test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp)
target_link_libraries(engine-server-test PRIVATE Fcitx5::Core Fcitx5::Module::TestFrontend CURL::libcurl
                                                 nlohmann_json::nlohmann_json)
target_compile_definitions(engine-server-test PRIVATE TEST_BINARY_DIR="${CMAKE_BINARY_DIR}")
add_dependencies(engine-server-test llm-ime)
add_test(NAME engine-server-test COMMAND engine-server-test)
set_tests_properties(engine-server-test PROPERTIES TIMEOUT 120)

add_executable(dictionary-window-test src/test/cpp/dictionary-window-test.cpp)
target_link_libraries(dictionary-window-test PRIVATE slm-ime-userdict)
add_test(NAME dictionary-window-test COMMAND dictionary-window-test)
# Types into the installed engine; built on request by the release program, never packaged
add_executable(release-typing EXCLUDE_FROM_ALL src/test/cpp/release-typing.cpp)
target_link_libraries(release-typing PRIVATE Fcitx5::Core Fcitx5::Module::TestFrontend)
