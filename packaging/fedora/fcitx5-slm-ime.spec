# The CMake project is in engine/
%global _vpath_srcdir engine

Name:           fcitx5-slm-ime
Version:        2.5.0
Release:        1%{?dist}
Summary:        Japanese input method for fcitx5 based on a small Transformer model

License:        Apache-2.0
URL:            https://github.com/oogasawa/fcitx5-slm-ime
Source0:        %{url}/archive/v%{version}/%{name}-%{version}.tar.gz
# The table of hard words (hard_words.tsv), from the release of the same version
Source1:        %{url}/releases/download/v%{version}/fcitx5-slm-ime-data-%{version}.tar.gz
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
Requires:       fcitx5-slm-ime-data = %{version}-%{release}
# the model: the standard one, or another package that provides this name (packaging/model/)
Requires:       fcitx5-slm-ime-model
Recommends:     xdg-utils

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

%package data
Summary:        Table of hard words for the user dictionary of fcitx5-slm-ime
License:        CC-BY-SA-4.0
BuildArch:      noarch

%description data
Words that the conversion model of fcitx5-slm-ime rarely writes by itself, among them medical terms. The dictionary
editor slm-ime-dictionary shows the table, and the user takes words from it into the user dictionary.

%prep
%autosetup -n %{name}-%{version}
mkdir -p data-release
tar -xf %{SOURCE1} -C data-release

%build
%cmake
%cmake_build

%install
%cmake_install
install -D -m 644 data-release/hard_words.tsv %{buildroot}%{_datadir}/slm-ime/hard_words.tsv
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

%files data
%license LICENSE-model.txt
%dir %{_datadir}/slm-ime
%{_datadir}/slm-ime/hard_words.tsv

%changelog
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
