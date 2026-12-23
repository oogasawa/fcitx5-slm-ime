Name:           fcitx5-slm-ime-model-wikipedia-fineweb2
Version:        1
Release:        1%{?dist}
Summary:        Conversion model of fcitx5-slm-ime trained on Wikipedia and web pages
License:        CC-BY-SA-4.0
URL:            https://github.com/oogasawa/fcitx5-slm-ime
# model.safetensors and tokenizer.json at the top of the archive
Source0:        %{name}-%{version}.tar.gz
Source1:        LICENSE-model.txt
Source2:        MODEL_CARD.md
BuildArch:      noarch

Provides:       fcitx5-slm-ime-model
Conflicts:      fcitx5-slm-ime-model
Obsoletes:      slm-ime-model

%description
Weights and tokenizer of a character-level Transformer encoder-decoder with about 72.6 million parameters, trained on
pairs of a reading and kanji-kana text made from the Japanese Wikipedia and FineWeb-2 web pages.
It is an unofficial alternative to fcitx5-slm-ime-model-wikipedia.

%prep
%setup -q -c
cp %{SOURCE1} %{SOURCE2} .

%install
install -D -m 644 model.safetensors %{buildroot}%{_datadir}/slm-ime/model/model.safetensors
install -D -m 644 tokenizer.json %{buildroot}%{_datadir}/slm-ime/model/tokenizer.json

%files
%license LICENSE-model.txt
%doc MODEL_CARD.md
%{_datadir}/slm-ime/model/

%changelog
* Wed Dec 23 2026 Osamu Ogasawara <osamu.ogasawara@gmail.com> - 1-1
- First weights under this name
