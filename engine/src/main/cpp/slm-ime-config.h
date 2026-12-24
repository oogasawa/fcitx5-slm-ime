#pragma once
// The configuration of the engine, shown by fcitx5-configtool and kept in conf/llm-ime.conf: the key binding
// profile and the keys of every operation, in three groups. The keys shown are always the keys in effect: choosing a
// profile puts its keys (src/main/cpp/key-actions.h) into the lists, and changing a key in a list makes the profile
// Custom (the engine does both when the configuration is saved). The labels are English; po/ has their translations.
// SLM_IME_DICTIONARY_PATH is the installed slm-ime-dictionary, the editor of the user dictionary.
// SLM_IME_KEYS_PATH is the installed slm-ime-keys, which shows the keys of every profile.
#include "key-actions.h"

#include <fcitx-config/configuration.h>
#include <fcitx-config/enum.h>
#include <fcitx-config/option.h>
#include <fcitx-utils/i18n.h>
#include <fcitx-utils/key.h>

#include <memory>
#include <vector>

namespace llmime {

// The names of KeyProfile in the configuration file, and their translated labels in the configuration tool.
FCITX_CONFIG_ENUM_NAME_WITH_I18N(KeyProfile, N_("Default"), N_("MS-IME"), N_("ATOK"), N_("Custom"));

// The fcitx5 keys written by the strings of `keys` (for example "Control+Return").
inline fcitx::KeyList keyList(const std::vector<std::string> &keys) {
    fcitx::KeyList list;
    for (const auto &k : keys) {
        list.emplace_back(k);
    }
    return list;
}

// The keys of the operations of one group of actionGroup() (while typing, while converting, in both), one option per
// operation, in the order of actionInfos(). They start as the keys of the Default profile. The configuration tool
// shows each group under its own heading.
template <int Group>
class SlmImeKeyGroup : public fcitx::Configuration {
    // The index in actionInfos() of each option, and the options themselves (parallel to it)
    std::vector<size_t> indexes_;
    std::vector<std::unique_ptr<fcitx::KeyListOption>> keys_;
public:
    // Makes one key list option for each operation of this group, set to its Default profile keys.
    SlmImeKeyGroup() {
        const auto &infos = actionInfos();
        for (size_t i = 0; i < infos.size(); i++) {
            if (actionGroup(infos[i].action) == Group) {
                indexes_.push_back(i);
                keys_.push_back(std::make_unique<fcitx::KeyListOption>(
                    this, infos[i].name, _(infos[i].label), keyList(infos[i].defaultKeys),
                    fcitx::KeyListConstrain(fcitx::KeyConstrainFlag::AllowModifierLess)));
            }
        }
    }
    // Copies by making the options first, then copying their values (the options hold a pointer to this object).
    SlmImeKeyGroup(const SlmImeKeyGroup &other) : SlmImeKeyGroup() { copyHelper(other); }
    // Copies the values of the options of `other`.
    SlmImeKeyGroup &operator=(const SlmImeKeyGroup &other) {
        copyHelper(other);
        return *this;
    }
    // Whether the options of both have the same values.
    bool operator==(const SlmImeKeyGroup &other) const { return compareHelper(other); }

    // The option of the operation at `index` in actionInfos(); null for an operation of another group.
    fcitx::KeyListOption *option(size_t index) const {
        for (size_t k = 0; k < indexes_.size(); k++) {
            if (indexes_[k] == index) {
                return keys_[k].get();
            }
        }
        return nullptr;
    }
    // The name of the type in the configuration description; defined for each Group below.
    const char *typeName() const override;
};
// The type names of the three groups.
template <> inline const char *SlmImeKeyGroup<0>::typeName() const { return "SlmImeKeyGroup0"; }
template <> inline const char *SlmImeKeyGroup<1>::typeName() const { return "SlmImeKeyGroup1"; }
template <> inline const char *SlmImeKeyGroup<2>::typeName() const { return "SlmImeKeyGroup2"; }
// The same names for the fcitx5 configuration type machinery.
FCITX_SPECIALIZE_TYPENAME(SlmImeKeyGroup<0>, "SlmImeKeyGroup0")
FCITX_SPECIALIZE_TYPENAME(SlmImeKeyGroup<1>, "SlmImeKeyGroup1")
FCITX_SPECIALIZE_TYPENAME(SlmImeKeyGroup<2>, "SlmImeKeyGroup2")

// The whole configuration of the engine: key profile, the keys of the three groups, the user dictionary editor, and
// live conversion.
FCITX_CONFIGURATION(
    SlmImeConfig,
    // The key binding profile; saving the configuration puts its keys into the lists below
    fcitx::OptionWithAnnotation<KeyProfile, KeyProfileI18NAnnotation> profile{
        this, "KeyProfile", _("Key binding profile (press OK to put its keys into the lists below)"),
        KeyProfile::Default};
    // A button that opens the table of the keys of every profile in a browser (slm-ime-keys)
    fcitx::ExternalOption keyTable{this, "KeyTable", _("Table of the keys of every profile (opens in a browser)"),
                                   SLM_IME_KEYS_PATH};
    // A button that opens the editor of the user dictionary (slm-ime-dictionary): words given to the model as hints
    fcitx::ExternalOption userDictionary{this, "UserDictionary", _("Edit the user dictionary (words given to the model)"),
                                         SLM_IME_DICTIONARY_PATH};
    // The keys of the operations, one list for each group of actionGroup()
    fcitx::Option<SlmImeKeyGroup<0>> typingKeys{
        this, "TypingKeys", _("Keys while typing the reading (changing one makes the profile Custom)")};
    fcitx::Option<SlmImeKeyGroup<1>> convertingKeys{this, "ConvertingKeys", _("Keys while converting")};
    fcitx::Option<SlmImeKeyGroup<2>> bothKeys{this, "KeysInBoth", _("Keys in both")};
    // Live conversion: the reading converted and shown in its place when a punctuation mark is typed and, unless 0, at
    // this many characters and at each as many more
    fcitx::Option<int, fcitx::IntConstrain> liveConversionChars{
        this, "LiveConversionChars",
        _("Show the reading converted also once it has this many characters, and at each as many more (0: only at a punctuation mark and a pause)"), 0,
        fcitx::IntConstrain(0, 1000)};
    // and when the user has stopped typing for this long
    fcitx::Option<int, fcitx::IntConstrain> liveConversionPauseMs{
        this, "LiveConversionPauseMs",
        _("Show the reading converted when no key has been typed for this many milliseconds (0: never)"), 1000,
        fcitx::IntConstrain(0, 60000)};);

// The keys in effect of the operation at `index` in actionInfos().
inline fcitx::KeyList configKeys(const SlmImeConfig &config, size_t index) {
    switch (actionGroup(actionInfos()[index].action)) {
    case 0:
        return config.typingKeys->option(index)->value();
    case 1:
        return config.convertingKeys->option(index)->value();
    default:
        return config.bothKeys->option(index)->value();
    }
}

// Whether every operation has the keys of `profile` (Custom has none of its own).
inline bool configHasKeysOf(const SlmImeConfig &config, KeyProfile profile) {
    for (size_t i = 0; i < actionInfos().size(); i++) {
        if (configKeys(config, i) != keyList(profileKeys(actionInfos()[i], profile))) {
            return false;
        }
    }
    return true;
}

// The keys each operation has for the engine, in the order of actionInfos(), as the names fcitx5 gives the keys: the
// keys of the named profile, which the engine puts in place of those of the file, or for Custom those of the file.
inline std::vector<std::vector<std::string>> keysInEffect(const SlmImeConfig &config) {
    const KeyProfile profile = *config.profile;
    std::vector<std::vector<std::string>> inEffect;
    for (size_t i = 0; i < actionInfos().size(); i++) {
        std::vector<std::string> keys;
        const fcitx::KeyList used =
            profile == KeyProfile::Custom ? configKeys(config, i) : keyList(profileKeys(actionInfos()[i], profile));
        for (const auto &key : used) {
            keys.push_back(key.toString());
        }
        inEffect.push_back(keys);
    }
    return inEffect;
}

// Puts the keys of `profile` into every operation.
inline void configTakeKeysOf(SlmImeConfig &config, KeyProfile profile) {
    SlmImeKeyGroup<0> typing = *config.typingKeys;
    SlmImeKeyGroup<1> converting = *config.convertingKeys;
    SlmImeKeyGroup<2> both = *config.bothKeys;
    for (size_t i = 0; i < actionInfos().size(); i++) {
        fcitx::KeyList keys = keyList(profileKeys(actionInfos()[i], profile));
        for (fcitx::KeyListOption *option : {typing.option(i), converting.option(i), both.option(i)}) {
            if (option != nullptr) {
                option->setValue(keys);
            }
        }
    }
    config.typingKeys.setValue(typing);
    config.convertingKeys.setValue(converting);
    config.bothKeys.setValue(both);
}
} // namespace llmime
