// Tests of the configuration in three groups: every operation in exactly one group, the keys of a profile put into
// the groups and recognized again, and the keys kept through a save and a load.
#include "slm-ime-config.h"

#include <fcitx-config/rawconfig.h>

#include <cstdio>

using namespace llmime;

static int failures = 0;

static void check(const char *what, bool ok) {
    if (!ok) {
        std::printf("FAIL %s\n", what);
        failures++;
    }
}

int main() {
    SlmImeConfig config;
    for (size_t i = 0; i < actionInfos().size(); i++) {
        int found = (config.typingKeys->option(i) != nullptr) + (config.convertingKeys->option(i) != nullptr) +
                    (config.bothKeys->option(i) != nullptr);
        if (found != 1) {
            std::printf("FAIL %s is in %d groups\n", actionInfos()[i].name, found);
            failures++;
        }
    }
    check("a new configuration has the keys of Default", configHasKeysOf(config, KeyProfile::Default));
    check("and not those of ATOK", !configHasKeysOf(config, KeyProfile::ATOK));

    configTakeKeysOf(config, KeyProfile::ATOK);
    check("the keys of ATOK are put into the groups", configHasKeysOf(config, KeyProfile::ATOK));
    check("the keys of ATOK for the next bunsetsu", configKeys(config, static_cast<size_t>(Action::NextSegment)) ==
                                                        keyList({"Shift+Right"}));

    fcitx::RawConfig raw;
    config.save(raw);
    check("the groups are saved under their names", raw.get("TypingKeys/Convert") && raw.get("ConvertingKeys/NextSegment") &&
                                                        raw.get("KeysInBoth/TakeBack"));
    SlmImeConfig loaded;
    loaded.load(raw);
    check("the keys come back after a save and a load", configHasKeysOf(loaded, KeyProfile::ATOK));

    // A file that names a profile and keeps the keys of another (or none): the engine takes the keys of the profile
    SlmImeConfig named;
    named.profile.setValue(KeyProfile::MSIME);
    SlmImeConfig msime;
    msime.profile.setValue(KeyProfile::MSIME);
    configTakeKeysOf(msime, KeyProfile::MSIME);
    check("the keys in effect are those of the named profile", keysInEffect(named) == keysInEffect(msime));
    SlmImeConfig custom;
    custom.profile.setValue(KeyProfile::Custom);
    configTakeKeysOf(custom, KeyProfile::ATOK);
    SlmImeConfig atok;
    atok.profile.setValue(KeyProfile::ATOK);
    configTakeKeysOf(atok, KeyProfile::ATOK);
    check("the keys of a custom profile are those of the file", keysInEffect(custom) == keysInEffect(atok));

    // The switch of the live conversion: on in a new configuration and in a file written before it existed
    check("the live conversion is on by default", *config.liveConversion);
    SlmImeConfig off;
    off.liveConversion.setValue(false);
    fcitx::RawConfig rawOff;
    off.save(rawOff);
    check("the live conversion is saved under its name",
          rawOff.valueByPath("LiveConversion") != nullptr && *rawOff.valueByPath("LiveConversion") == "False");
    SlmImeConfig loadedOff;
    loadedOff.load(rawOff);
    check("the live conversion stays off after a save and a load", !*loadedOff.liveConversion);
    fcitx::RawConfig older;
    older.setValueByPath("LiveConversionPauseMs", "500");
    SlmImeConfig loadedOlder;
    loadedOlder.load(older);
    check("a file without the switch leaves it on", *loadedOlder.liveConversion);

    if (failures == 0) {
        std::printf("slm-ime-config-test: all passed\n");
    }
    return failures == 0 ? 0 : 1;
}
