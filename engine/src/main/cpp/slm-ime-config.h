#pragma once
/**
 * @file
 * The configuration of the engine, shown by fcitx5-configtool and kept in conf/llm-ime.conf: the key binding
 * profile and the keys of every operation, in three groups. The keys shown are always the keys in effect: choosing a
 * profile puts its keys (src/main/cpp/key-actions.h) into the lists, and changing a key in a list makes the profile
 * Custom (the engine does both when the configuration is saved). The labels are English; po/ has their translations.
 * SLM_IME_DICTIONARY_PATH is the installed slm-ime-dictionary, the editor of the user dictionary.
 * SLM_IME_KEYS_PATH is the installed slm-ime-keys, which shows the keys of every profile.
 *
 * The configuration is read and written on the thread of fcitx5 that handles the configuration; the functions here
 * only read or copy it.
 */
#include "key-actions.h"

#include <fcitx-config/configuration.h>
#include <fcitx-config/enum.h>
#include <fcitx-config/option.h>
#include <fcitx-utils/i18n.h>
#include <fcitx-utils/key.h>

#include <memory>
#include <vector>

namespace llmime {

/**
 * The names of {@link llmime::KeyProfile} in the configuration file, and their translated labels in the configuration
 * tool.
 */
FCITX_CONFIG_ENUM_NAME_WITH_I18N(KeyProfile, N_("Default"), N_("MS-IME"), N_("ATOK"), N_("Custom"));

/**
 * Makes fcitx5 keys from their strings.
 *
 * @param keys the keys as fcitx5 writes them, for example "Control+Return"; a string that fcitx5 does not understand
 *        gives an invalid key in the list
 * @return the keys, in the same order
 */
inline fcitx::KeyList keyList(const std::vector<std::string> &keys) {
    fcitx::KeyList list;
    for (const auto &k : keys) {
        list.emplace_back(k);
    }
    return list;
}

/**
 * The keys of the operations of one group of {@link llmime::actionGroup} (while typing, while converting, in both),
 * one option per operation, in the order of {@link llmime::actionInfos}. They start as the keys of the Default
 * profile. The configuration tool shows each group under its own heading.
 *
 * @tparam Group the group, 0 while typing the reading, 1 while converting, 2 in both
 */
template <int Group>
class SlmImeKeyGroup : public fcitx::Configuration {
    /** The index in {@link llmime::actionInfos} of each option. */
    std::vector<size_t> indexes_;
    /** The options, parallel to {@code indexes_}. */
    std::vector<std::unique_ptr<fcitx::KeyListOption>> keys_;
public:
    /**
     * Makes one key list option for each operation of this group, set to its Default profile keys.
     */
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
    /**
     * Copies by making the options first, then copying their values (the options hold a pointer to this object).
     *
     * @param other the group to copy the values of
     */
    SlmImeKeyGroup(const SlmImeKeyGroup &other) : SlmImeKeyGroup() { copyHelper(other); }
    /**
     * Copies the values of the options of another group.
     *
     * @param other the group to copy the values of
     * @return this group
     */
    SlmImeKeyGroup &operator=(const SlmImeKeyGroup &other) {
        copyHelper(other);
        return *this;
    }
    /**
     * Tells whether the options of both groups have the same values.
     *
     * @param other the group to compare with
     * @return true if every option has the same keys in both
     */
    bool operator==(const SlmImeKeyGroup &other) const { return compareHelper(other); }

    /**
     * Gives the option of an operation.
     *
     * @param index the index of the operation in {@link llmime::actionInfos}
     * @return the option, owned by this group; null for an operation of another group
     */
    fcitx::KeyListOption *option(size_t index) const {
        for (size_t k = 0; k < indexes_.size(); k++) {
            if (indexes_[k] == index) {
                return keys_[k].get();
            }
        }
        return nullptr;
    }
    /**
     * Gives the name of the type in the configuration description; defined for each Group below.
     *
     * @return the name, for example "SlmImeKeyGroup0"
     */
    const char *typeName() const override;
};
/**
 * Gives the type name of the group while typing the reading.
 *
 * @return {@code "SlmImeKeyGroup0"}
 */
template <> inline const char *SlmImeKeyGroup<0>::typeName() const { return "SlmImeKeyGroup0"; }
/**
 * Gives the type name of the group while converting.
 *
 * @return {@code "SlmImeKeyGroup1"}
 */
template <> inline const char *SlmImeKeyGroup<1>::typeName() const { return "SlmImeKeyGroup1"; }
/**
 * Gives the type name of the group of the operations in both.
 *
 * @return {@code "SlmImeKeyGroup2"}
 */
template <> inline const char *SlmImeKeyGroup<2>::typeName() const { return "SlmImeKeyGroup2"; }
// The same names for the fcitx5 configuration type machinery.
FCITX_SPECIALIZE_TYPENAME(SlmImeKeyGroup<0>, "SlmImeKeyGroup0")
FCITX_SPECIALIZE_TYPENAME(SlmImeKeyGroup<1>, "SlmImeKeyGroup1")
FCITX_SPECIALIZE_TYPENAME(SlmImeKeyGroup<2>, "SlmImeKeyGroup2")

/**
 * The whole configuration of the engine: key profile, the keys of the three groups, the user dictionary editor, and
 * live conversion.
 *
 * The options, in order: {@code profile} (key "KeyProfile"; saving the configuration puts its keys into the lists),
 * {@code keyTable} (a button that opens the table of the keys of every profile in a browser, slm-ime-keys),
 * {@code userDictionary} (a button that opens the editor of the user dictionary, slm-ime-dictionary: words given to
 * the model as hints), {@code typingKeys}, {@code convertingKeys} and {@code bothKeys} (the keys of the three
 * groups), {@code liveConversion}, {@code liveConversionChars} and {@code liveConversionPauseMs}.
 *
 * {@code liveConversion} (key "LiveConversion", default true): whether the reading is converted and shown in its place
 * while the user types. False turns the live conversion off altogether, also the one at a punctuation mark: the
 * reading stays in kana until the convert key is pressed, and the two options below have no effect.
 *
 * {@code liveConversionChars} (key "LiveConversionChars", from 0 to 1000, default 0): the reading is converted and
 * shown in its place once it has this many characters and at each as many more; 0 turns this off, so that only a
 * punctuation mark and a pause ask for a conversion. The default is 0 because the model takes a conversion at a time,
 * and a conversion asked for every few characters keeps it busy while the user types and makes the convert key wait.
 * The upper bound 1000 is chosen by hand; no measurement is recorded.
 *
 * {@code liveConversionPauseMs} (key "LiveConversionPauseMs", from 0 to 60000, default 1000): the milliseconds with no
 * key typed after which the reading is converted and shown; 0 turns this off. A smaller value shows the conversion
 * sooner and asks the model more often; a larger one waits longer. The default 1000 and the upper bound 60000 are
 * chosen by hand; no measurement is recorded.
 */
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
    // Live conversion: the reading converted and shown in its place while the user types, when a punctuation mark is
    // typed and at the two moments below; off, the reading stays in kana until the convert key
    fcitx::Option<bool> liveConversion{
        this, "LiveConversion", _("Show the reading converted while typing, before the convert key is pressed"), true};
    // Unless 0, at this many characters and at each as many more
    fcitx::Option<int, fcitx::IntConstrain> liveConversionChars{
        this, "LiveConversionChars",
        _("Show the reading converted also once it has this many characters, and at each as many more (0: only at a punctuation mark and a pause)"), 0,
        fcitx::IntConstrain(0, 1000)};
    // and when the user has stopped typing for this long
    fcitx::Option<int, fcitx::IntConstrain> liveConversionPauseMs{
        this, "LiveConversionPauseMs",
        _("Show the reading converted when no key has been typed for this many milliseconds (0: never)"), 1000,
        fcitx::IntConstrain(0, 60000)};);

/**
 * Gives the keys in effect of an operation in the configuration, as the lists of the three groups hold them.
 *
 * @param config the configuration
 * @param index the index of the operation in {@link llmime::actionInfos}; it must be less than the number of operations
 * @return the keys of the list of the group of the operation
 */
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

/**
 * Tells whether every operation has the keys of a profile in the lists of the configuration.
 *
 * @param config the configuration
 * @param profile the profile to compare with; {@code KeyProfile::Custom} has no keys of its own, so only an empty
 *        list of every operation matches it
 * @return true if every operation has the same keys as in the profile, in the same order
 */
inline bool configHasKeysOf(const SlmImeConfig &config, KeyProfile profile) {
    for (size_t i = 0; i < actionInfos().size(); i++) {
        if (configKeys(config, i) != keyList(profileKeys(actionInfos()[i], profile))) {
            return false;
        }
    }
    return true;
}

/**
 * Gives the keys each operation has for the engine, as the names fcitx5 gives the keys.
 *
 * These are the keys of the named profile, which the engine puts in place of those of the file, or for Custom those of
 * the file.
 *
 * @param config the configuration
 * @return one list of key names per operation, in the order of {@link llmime::actionInfos}
 */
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

/**
 * Puts the keys of a profile into every operation of the configuration.
 *
 * @param config the configuration, changed in place
 * @param profile the profile to take the keys of; {@code KeyProfile::Custom} has none, so every list becomes empty
 */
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
