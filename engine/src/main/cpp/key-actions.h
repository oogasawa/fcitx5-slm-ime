#pragma once
/**
 * @file
 * The operations of the engine that keys are bound to, and the keys of each key binding profile. Kept apart from the
 * engine so that the profiles can be tested without fcitx5 (src/test/cpp/key-actions-test.cpp).
 *
 * The keys are written as fcitx5 writes them in its configuration (Key::toString), for example "Control+Return".
 * The MS-IME and ATOK profiles follow the key binding styles of those input methods as the style files of
 * fcitx5-anthy (msime.sty, atok.sty) describe them, for the operations this engine has.
 *
 * The table and the functions are read-only after start-up, so any thread may use them.
 */
#include <string>
#include <vector>

namespace llmime {

/**
 * The operations of the engine that a key can be bound to, grouped as {@link llmime::actionGroup} groups them: while
 * typing the reading, while converting, and in both.
 *
 * The order of the groups is relied on by {@link llmime::actionGroup}: new values must go into the group they belong
 * to.
 */
enum class Action {
    // While typing the reading
    /** Starts the conversion of the reading. */
    Convert,
    /** Commits the reading as it is, or the conversion. */
    Commit,
    /** Forgets the reading. */
    Cancel,
    /** Deletes the kana before the cursor. */
    Backspace,
    /** Deletes the kana after the cursor. */
    Delete,
    /** Moves the cursor one kana to the left. */
    CaretLeft,
    /** Moves the cursor one kana to the right. */
    CaretRight,
    /** Moves the cursor to the start of the reading. */
    CaretFirst,
    /** Moves the cursor to the end of the reading; the last operation of the group typing the reading. */
    CaretLast,
    // While converting
    /** Leaves the conversion and goes back to the reading. */
    BackToReading,
    /** Selects the next candidate of the active bunsetsu. */
    NextCandidate,
    /** Selects the previous candidate of the active bunsetsu. */
    PrevCandidate,
    /** Selects the first candidate of the next page of the candidate list. */
    NextPage,
    /** Selects the first candidate of the page before. */
    PrevPage,
    /** Shows the candidates of one kanji only, and goes back to all of them. */
    SingleKanji,
    /** Makes the next bunsetsu active. */
    NextSegment,
    /** Makes the previous bunsetsu active. */
    PrevSegment,
    /** Makes the first bunsetsu active. */
    FirstSegment,
    /** Makes the last bunsetsu active. */
    LastSegment,
    /** Moves the border after the active bunsetsu one kana to the right. */
    ExpandSegment,
    /** Moves the border after the active bunsetsu one kana to the left; the last operation of the group converting. */
    ShrinkSegment,
    // In both
    /** Converts the whole reading with the model only, as one candidate. */
    ModelConvert,
    /** Shows the active bunsetsu (the whole reading while typing) in hiragana. */
    ToHiragana,
    /** Shows the active bunsetsu (the whole reading while typing) in katakana. */
    ToKatakana,
    /** Shows the active bunsetsu (the whole reading while typing) in half-width katakana. */
    ToHalfKatakana,
    /** Shows the active bunsetsu (the whole reading while typing) as the typed letters, full-width. */
    ToWideLatin,
    /** Shows the active bunsetsu (the whole reading while typing) as the typed letters. */
    ToLatin,
    /** Right after a commit: takes the commit back and shows the conversion again. */
    TakeBack,
};

/**
 * The key binding profiles: three with fixed keys, and Custom for keys the user changed in the configuration.
 */
enum class KeyProfile {
    /** The keys of this engine's own default profile. */
    Default,
    /** The keys that follow the key binding style of MS-IME. */
    MSIME,
    /** The keys that follow the key binding style of ATOK. */
    ATOK,
    /** The keys the user set in the configuration; {@link llmime::profileKeys} has none for it. */
    Custom
};

/**
 * The modes in which an operation is looked for; the values are bits and are combined with {@code |}.
 */
enum ActionModes {
    /** While the user types the reading, before the conversion starts. */
    kTyping = 1,
    /** While the reading is converted and the candidates can be chosen. */
    kConverting = 2,
};

/**
 * What is known about one operation: its names, the modes it works in, and its keys in each fixed profile.
 */
struct ActionInfo {
    /** The operation. */
    Action action;
    /** The name of the option in the configuration file. */
    const char *name;
    /** The label in the configuration tool and in the table of the keys, in English; it is translated when shown. */
    const char *label;
    /** The modes in which the operation works: {@code kTyping}, {@code kConverting}, or both ORed. */
    int modes;
    /** The keys of {@code KeyProfile::Default}, as fcitx5 writes them. */
    std::vector<std::string> defaultKeys;
    /** The keys of {@code KeyProfile::MSIME}, as fcitx5 writes them. */
    std::vector<std::string> msimeKeys;
    /** The keys of {@code KeyProfile::ATOK}, as fcitx5 writes them. */
    std::vector<std::string> atokKeys;
};

/**
 * Gives the group of an operation, as the configuration tool and the table of the keys show them.
 *
 * @param action the operation
 * @return 0 while typing the reading, 1 while converting, 2 in both (the groups of {@link llmime::Action})
 */
inline int actionGroup(Action action) {
    if (action <= Action::CaretLast) {
        return 0;
    }
    return action <= Action::ShrinkSegment ? 1 : 2;
}

/**
 * Gives every operation, in the order of the configuration tool.
 *
 * In each mode one key starts at most one operation (the test checks it), so the order does not decide anything.
 *
 * @return the table, built on the first call and kept until the program ends; the reference stays valid
 */
inline const std::vector<ActionInfo> &actionInfos() {
    static const std::vector<ActionInfo> infos = {
        {Action::Convert, "Convert", "Convert", kTyping,
         {"space"}, {"space", "Shift+space", "Henkan"}, {"space", "Henkan"}},
        {Action::Commit, "Commit", "Commit", kTyping | kConverting,
         {"Return"}, {"Return"}, {"Return", "Control+m"}},
        {Action::Cancel, "Cancel", "Cancel the reading", kTyping,
         {"Escape"}, {"Escape"}, {"Escape"}},
        {Action::Backspace, "Backspace", "Delete the character before the cursor", kTyping,
         {"BackSpace"}, {"BackSpace", "Control+h"}, {"BackSpace", "Control+h"}},
        {Action::Delete, "Delete", "Delete the character after the cursor", kTyping,
         {"Delete"}, {"Delete", "Control+g"}, {"Delete", "Control+g"}},
        {Action::CaretLeft, "CaretLeft", "Move the cursor left", kTyping,
         {"Left"}, {"Left", "Shift+Left"}, {"Left", "Control+k"}},
        {Action::CaretRight, "CaretRight", "Move the cursor right", kTyping,
         {"Right"}, {"Right", "Shift+Right"}, {"Right", "Control+l"}},
        {Action::CaretFirst, "CaretFirst", "Move the cursor to the start", kTyping,
         {"Home"}, {"Home", "Control+Left"}, {"Home", "Control+Left"}},
        {Action::CaretLast, "CaretLast", "Move the cursor to the end", kTyping,
         {"End"}, {"End", "Control+Right"}, {"End", "Control+Right"}},
        {Action::BackToReading, "BackToReading", "Back to the reading", kConverting,
         {"Escape"}, {"Escape", "BackSpace"}, {"Escape", "BackSpace"}},
        {Action::NextCandidate, "NextCandidate", "Next candidate", kConverting,
         {"space", "Down"}, {"space", "Tab", "Henkan", "Down"}, {"space", "Tab", "Henkan"}},
        {Action::PrevCandidate, "PrevCandidate", "Previous candidate", kConverting,
         {"Up"}, {"Up", "Shift+space", "Shift+Henkan"}, {"Up"}},
        {Action::NextPage, "NextPage", "Next page of candidates", kConverting,
         {"Next"}, {"Next"}, {"Next"}},
        {Action::PrevPage, "PrevPage", "Previous page of candidates", kConverting,
         {"Page_Up"}, {"Page_Up"}, {"Page_Up"}},
        {Action::SingleKanji, "SingleKanji", "Candidates of one kanji", kConverting,
         {"F5"}, {"F5"}, {"F5"}},
        {Action::NextSegment, "NextSegment", "Next bunsetsu", kConverting,
         {"Right"}, {"Right", "Control+d"}, {"Shift+Right"}},
        {Action::PrevSegment, "PrevSegment", "Previous bunsetsu", kConverting,
         {"Left"}, {"Left", "Control+s"}, {"Shift+Left"}},
        {Action::FirstSegment, "FirstSegment", "First bunsetsu", kConverting,
         {"Home"}, {"Home", "Control+Left"}, {"Control+Left"}},
        {Action::LastSegment, "LastSegment", "Last bunsetsu", kConverting,
         {"End"}, {"End", "Control+Right"}, {"Control+Right"}},
        {Action::ExpandSegment, "ExpandSegment", "Make the bunsetsu longer", kConverting,
         {"Shift+Right"}, {"Shift+Right", "Control+l"}, {"Right", "Control+l"}},
        {Action::ShrinkSegment, "ShrinkSegment", "Make the bunsetsu shorter", kConverting,
         {"Shift+Left"}, {"Shift+Left", "Control+e"}, {"Left", "Control+k"}},
        {Action::ModelConvert, "ModelConvert", "Convert the whole reading with the model only",
         kTyping | kConverting, {"Control+Return"}, {"Control+Return"}, {"Control+Return"}},
        {Action::ToHiragana, "ToHiragana", "Hiragana", kTyping | kConverting,
         {"F6"}, {"F6", "Control+u"}, {"F6", "Control+u"}},
        {Action::ToKatakana, "ToKatakana", "Katakana", kTyping | kConverting,
         {"F7"}, {"F7", "Control+i"}, {"F7", "Control+i"}},
        {Action::ToHalfKatakana, "ToHalfKatakana", "Half-width katakana", kTyping | kConverting,
         {"F8"}, {"F8", "Control+o"}, {"F8", "Control+o"}},
        {Action::ToWideLatin, "ToWideLatin", "Full-width alphabet", kTyping | kConverting,
         {"F9"}, {"F9", "Control+p"}, {"F9", "Control+p"}},
        {Action::ToLatin, "ToLatin", "Alphabet", kTyping | kConverting,
         {"F10"}, {"F10", "Control+t"}, {"F10", "Control+at"}},
        {Action::TakeBack, "TakeBack", "Take the last commit back", kTyping | kConverting,
         {"Control+Shift+Insert"}, {"Control+Shift+Insert"}, {"Control+Shift+Insert"}},
    };
    return infos;
}

/**
 * Gives the keys of an operation in a profile.
 *
 * @param info the operation
 * @param profile the profile; {@code KeyProfile::Custom} has no keys of its own, because they are in the
 *        configuration
 * @return the keys, as fcitx5 writes them; empty for {@code KeyProfile::Custom}. The reference stays valid as long as
 *         {@code info} does.
 */
inline const std::vector<std::string> &profileKeys(const ActionInfo &info, KeyProfile profile) {
    static const std::vector<std::string> none;
    switch (profile) {
    case KeyProfile::Default:
        return info.defaultKeys;
    case KeyProfile::MSIME:
        return info.msimeKeys;
    case KeyProfile::ATOK:
        return info.atokKeys;
    case KeyProfile::Custom:
        break;
    }
    return none;
}
} // namespace llmime
