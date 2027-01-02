# The CMake project is in engine/
%global _vpath_srcdir engine

Name:           fcitx5-slm-ime
Version:        2.6.0
Release:        1%{?dist}
Summary:        Japanese input method for fcitx5 based on a small Transformer model

License:        Apache-2.0
URL:            https://github.com/oogasawa/fcitx5-slm-ime
Source0:        %{url}/archive/v%{version}/%{name}-%{version}.tar.gz
# Tested on little-endian machines only; the engine is written to read the weights on big-endian ones too
ExclusiveArch:  x86_64 aarch64

BuildRequires:  cmake
BuildRequires:  gcc-c++
BuildRequires:  gettext
BuildRequires:  pkgconfig(Fcitx5Core)
BuildRequires:  fcitx5-devel
# switch-commit-test (%check) runs a fcitx5 instance with the test addons
BuildRequires:  fcitx5
BuildRequires:  eigen3-devel
BuildRequires:  json-devel
BuildRequires:  anthy-unicode-devel
BuildRequires:  cmake(Qt5Widgets)
BuildRequires:  cmake(Qt5DBus)
Requires:       fcitx5
# the model: the standard one, or another package that provides this name (packaging/model/)
Requires:       fcitx5-slm-ime-model
Recommends:     xdg-utils
# a table of words that only the dictionary editor of 2.5.0 showed
Obsoletes:      fcitx5-slm-ime-data < 2.5.1

%description
A Japanese kana-to-kanji input method editor (IME) powered by a small language
model (SLM): a character-level Transformer (encoder-decoder) that converts
hiragana into kanji-kana text, with about 62.5 million parameters. The model
is small enough to run on the CPU of an ordinary laptop or mini PC alone; no
GPU is needed. It runs on Linux, on top of fcitx5.

Conventional Japanese input methods first cut the typed hiragana into words
with a morphological analyzer, and choose the kanji using that cut. However, a
correct cut requires understanding the meaning of the whole sentence, and
understanding the meaning of the whole sentence requires a correct cut: there
is a circular dependency.

This program avoids this problem by using a small language model directly: the
small language model reads the typed hiragana and writes the kanji-kana text
together with the phrasal unit (bunsetsu) boundaries in one pass, with no
separate morphological analyzer.

%prep
%autosetup -n %{name}-%{version}

%build
%cmake
%cmake_build

%install
%cmake_install
%find_lang %{name}

%check
%ctest

%files -f %{name}.lang
%license LICENSE
%doc README.md
%{_bindir}/slm-ime-dictionary
%{_bindir}/slm-ime-keys
%{_libdir}/fcitx5/llm-ime.so
%{_datadir}/fcitx5/addon/llm-ime.conf
%{_datadir}/fcitx5/inputmethod/llm-ime.conf
%license engine/src/main/data/english-words.copyright
%{_datadir}/fcitx5-slm-ime/

%changelog
* Sat Jan 02 2027 Osamu Ogasawara <osamu.ogasawara@gmail.com> - 2.6.0-1
- Numbers and English words typed inside a Japanese reading stay as typed: 3.14, 1,000, 2027-01-01, UTF-8, printf
- An English word that is all kana when typed, like make, is offered as a candidate after the kana conversion
- A number typed right after a conversion starts the next reading, until a key such as Space or an arrow is pressed
- z/ types the middle dot
- The list of English words comes from the Debian package wamerican

* Sun Dec 27 2026 Osamu Ogasawara <osamu.ogasawara@gmail.com> - 2.5.1-1
- The package fcitx5-slm-ime-data and its table of words are removed, with the button of the dictionary editor for it

* Fri Dec 25 2026 Osamu Ogasawara <osamu.ogasawara@gmail.com> - 2.5.0-1
- A user dictionary, read by the model as hints and put in by rule where it cannot copy them
- The history of the choices of the user is removed
- Live conversion leaves the last phrasal unit in kana
- The model is in packages of its own, model.safetensors in place of slm-ime-weights.bin
- The table of hard words is in fcitx5-slm-ime-data
- The window of the user dictionary loads words from a file and writes them to a file
- When the words of the user dictionary are too long for the input of the model, those that fit are used
- The live conversion can be turned off in the configuration
- Backspace deletes a kana, and the cursor moves by whole kana
- Space goes to the application when there is no reading
- A text committed in a password or sensitive field is not kept
- Long runs of digits keep their number of digits and do not stop the conversion

* Tue Nov 03 2026 Osamu Ogasawara <osamu.ogasawara@gmail.com> - 2.1.0-1
- The candidate list opens once the model's candidates are in it and keeps its order
- Page_Down and Page_Up turn the pages; number keys choose on the page shown
- F5 shows the candidates of one kanji
- Dictionary candidates that keep a cut-off small kana are no longer offered
- Digits and punctuation typed twice stay as they are in the reading

* Mon Nov 02 2026 Osamu Ogasawara <osamu.ogasawara@gmail.com> - 2.0.1-1
- A letter typed during a conversion commits it and starts the next reading

* Sat Oct 31 2026 Osamu Ogasawara <osamu.ogasawara@gmail.com> - 2.0.0-1
- First package for Fedora
