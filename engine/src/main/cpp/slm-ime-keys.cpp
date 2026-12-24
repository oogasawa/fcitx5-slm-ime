/**
 * @file
 * slm-ime-keys: shows the key bindings of SLM IME in a browser, the keys in effect and those of the Default, MS-IME
 * and ATOK profiles. fcitx5-configtool starts it from the button in the configuration of SLM IME. The configuration
 * is read as the engine reads it (conf/llm-ime.conf); the page is written to $XDG_RUNTIME_DIR (or a new directory
 * under /tmp), readable by the user only, and opened with xdg-open. With --stdout the page is printed instead.
 */
#include "key-table.h"
#include "slm-ime-config.h"

#include <fcitx-config/iniparser.h>
#include <fcitx-utils/i18n.h>
#include <fcitx-utils/key.h>

#include <clocale>
#include <cstdio>
#include <cerrno>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <string>
#include <sys/stat.h>
#include <unistd.h>

using namespace llmime;

/**
 * Reads the configuration, builds the page and writes it to a file for xdg-open (or to stdout with --stdout).
 *
 * @param argc the number of arguments
 * @param argv the arguments; only {@code --stdout} as the first one is used
 * @return 0 after the page was printed; 1 if the directory or the file could not be made, or xdg-open could not be
 *         started (xdg-open replaces the process when it starts, so the success of it is its own)
 */
int main(int argc, char **argv) {
    std::setlocale(LC_ALL, "");
    fcitx::registerDomain(FCITX_GETTEXT_DOMAIN, FCITX_INSTALL_LOCALEDIR);
    fcitx::registerDomain("fcitx5", FCITX_INSTALL_LOCALEDIR);  // the names of the keys

    SlmImeConfig config;
    fcitx::readAsIni(config, "conf/llm-ime.conf");
    const std::vector<std::vector<std::string>> inEffect = keysInEffect(config);

    KeyTableText text;
    text.title = _("Key bindings of SLM IME");
    text.operation = _("Operation");
    text.inEffect = _("Keys in effect");
    text.current = _(" (in effect)");
    text.typing = _("While typing the reading");
    text.converting = _("While converting");
    text.both = _("In both");
    text.translate = [](const char *s) { return std::string(_(s)); };
    std::string html = keyTableHtml(text, inEffect, *config.profile, [](const std::string &key) {
        return fcitx::Key(key).toString(fcitx::KeyStringFormat::Localized);
    });

    if (argc > 1 && std::strcmp(argv[1], "--stdout") == 0) {
        std::fputs(html.c_str(), stdout);
        return 0;
    }
    // The page goes to $XDG_RUNTIME_DIR, readable by the user only. A session without it (a desktop started without
    // a login manager) gets a new directory of its own under /tmp, also readable by the user only.
    std::string dir;
    const char *runtime = std::getenv("XDG_RUNTIME_DIR");
    if (runtime != nullptr && *runtime != '\0') {
        dir = runtime;
    } else {
        char tmpl[] = "/tmp/slm-ime-keys-XXXXXX";
        if (mkdtemp(tmpl) == nullptr) {
            std::fprintf(stderr, "slm-ime-keys: cannot make a directory under /tmp: %s\n", std::strerror(errno));
            return 1;
        }
        dir = tmpl;
    }
    std::string path = dir + "/slm-ime-keys.html";
    int fd = open(path.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC | O_NOFOLLOW, 0600);
    bool written = fd >= 0 && write(fd, html.data(), html.size()) == static_cast<ssize_t>(html.size());
    if (fd >= 0 && close(fd) != 0) {
        written = false;
    }
    if (!written) {
        if (fd >= 0) {
            unlink(path.c_str());  // no half a page is left behind
        }
        std::fprintf(stderr, "slm-ime-keys: cannot write %s\n", path.c_str());
        return 1;
    }
    execlp("xdg-open", "xdg-open", path.c_str(), static_cast<char *>(nullptr));
    std::fprintf(stderr, "slm-ime-keys: cannot start xdg-open: %s\n", std::strerror(errno));
    return 1;
}
