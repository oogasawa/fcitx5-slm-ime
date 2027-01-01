Name:           fcitx5-slm-ime-model
Version:        2
Release:        1%{?dist}
Summary:        Conversion model of fcitx5-slm-ime trained on Wikipedia
License:        CC-BY-SA-4.0
URL:            https://github.com/oogasawa/fcitx5-slm-ime
# model.safetensors and tokenizer.json at the top of the archive
Source0:        %{name}-%{version}.tar.gz
Source1:        LICENSE-model.txt
Source2:        MODEL_CARD.md
BuildArch:      noarch

Conflicts:      fcitx5-slm-ime-model-extended
Obsoletes:      slm-ime-model

%description
Weights and tokenizer of a character-level Transformer encoder-decoder with about 70.9 million parameters, trained on
pairs of a reading and kanji-kana text made from the Japanese Wikipedia.
It is the standard model of fcitx5-slm-ime.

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
* Fri Jan 01 2027 Osamu Ogasawara <osamu.ogasawara@gmail.com> - 2-1
- New weights: wikipedia-29M, about 70.9 million parameters, trained on 28.7 million pairs

* Wed Dec 23 2026 Osamu Ogasawara <osamu.ogasawara@gmail.com> - 1-1
- First weights under this name
