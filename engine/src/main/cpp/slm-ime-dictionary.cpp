/**
 * @file
 * slm-ime-dictionary: the editor of the user dictionary of SLM IME. fcitx5-configtool starts it from the
 * configuration of SLM IME.
 */
#include "userdict/dictionary-window.h"

#include <QApplication>
#include <clocale>
#include <libintl.h>

/**
 * Opens the window of the user dictionary and runs the Qt event loop until it is closed.
 *
 * @param argc the number of arguments, passed to Qt
 * @param argv the arguments, passed to Qt
 * @return the exit code of the event loop
 */
int main(int argc, char **argv) {
    std::setlocale(LC_ALL, "");
    bindtextdomain("fcitx5-slm-ime", FCITX_INSTALL_LOCALEDIR);
    bind_textdomain_codeset("fcitx5-slm-ime", "UTF-8");
    QApplication app(argc, argv);
    llmime::DictionaryWindow window(llmime::userDictionaryPath(), llmime::hardWordsPath());
    window.show();
    return app.exec();
}
