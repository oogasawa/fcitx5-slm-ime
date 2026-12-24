#pragma once
/**
 * @file
 * Finds the reading (the hiragana the user typed) of each bunsetsu in the model's output.
 *
 * The model turns きかいがくしゅうのあるごりずむ into 機械学習|の|アルゴリズム but does not say which part of the
 * typed text each bunsetsu comes from. The kana in the output (の, アルゴリズム) occur in the typed text, so they
 * fix the positions; a run of kanji takes as many typed characters as are left between them. The cheapest such
 * alignment is found by dynamic programming. When no alignment is cheap enough (the typed text and the output
 * disagree), the typed text is cut in proportion to the length of the output pieces.
 *
 * The functions keep no state, so any thread may call them. They are used by {@code Converter}, by the hint
 * substitution and by the check that puts back the characters the model left out.
 */
#include <limits>
#include <string>
#include <vector>

namespace llmime::conversion {

/**
 * Returns what it costs to explain {@code text} as the conversion of the whole of {@code reading}: near 0 when every
 * kana of the text is where the reading has it and every run of kanji takes about as many characters as it usually
 * does; infinity when the text cannot account for the reading.
 *
 * A kana of the text that differs from the reading's character at its place costs a fixed amount instead of making
 * the explanation fail. No explanation exists when the reading has too few characters for the text (each kanji
 * takes at least one) or too many (a run of kanji takes at most five for each kanji). The time grows with the number
 * of tokens of the text times the length of the reading times the longest run of kanji.
 *
 * @param reading the hiragana the user typed; may be empty
 * @param text the model's answer for it, without the bunsetsu separator; may be empty
 * @return the cost, 0 or more; {@code std::numeric_limits<double>::infinity()} when there is no explanation
 */
double alignmentCost(const std::u32string &reading, const std::u32string &text);

/**
 * Cuts {@code reading} into one piece per element of {@code segments}, in order, so that the pieces joined give
 * {@code reading} back.
 *
 * @param reading the hiragana the user typed; may be empty
 * @param segments the bunsetsu of the model's output, without the separator
 * @return one piece per element of {@code segments}; empty when {@code segments} is empty; the whole
 *         {@code reading} when there is one segment. A piece is empty when its segment is empty or the reading is
 *         used up. When the reading and the segments disagree too much (the cost is over 1.5 for each token), the
 *         pieces are cut in proportion to the lengths of the segments.
 */
std::vector<std::u32string> alignReadings(const std::u32string &reading, const std::vector<std::u32string> &segments);
} // namespace llmime::conversion
