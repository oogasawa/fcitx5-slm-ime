// slm-ime-dictionary: the editor of the user dictionary of SLM IME. fcitx5-configtool starts it from the
// configuration of SLM IME.
#include "userdict/dictionary-window.h"

#include <QApplication>
#include <clocale>
#include <libintl.h>

int main(int argc, char **argv) {
    std::setlocale(LC_ALL, "");
    bindtextdomain("fcitx5-slm-ime", FCITX_INSTALL_LOCALEDIR);
    bind_textdomain_codeset("fcitx5-slm-ime", "UTF-8");
    QApplication app(argc, argv);
    llmime::DictionaryWindow window(llmime::userDictionaryPath(), llmime::hardWordsPath());
    window.show();
    return app.exec();
}
