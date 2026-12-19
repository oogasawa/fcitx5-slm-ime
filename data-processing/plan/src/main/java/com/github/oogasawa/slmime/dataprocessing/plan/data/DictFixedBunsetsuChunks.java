package com.github.oogasawa.slmime.dataprocessing.plan.data;

import java.nio.file.Path;
import java.util.List;

/**
 * Form (4), the dictionary-fixed bunsetsu data: a set of chunk files of the bunsetsu data whose obvious errors were
 * fixed with dictionaries.
 *
 * @param chunks the paths of the chunk files, such as
 *               {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy1-wiki_0000010_pairs.tsv}
 */
public record DictFixedBunsetsuChunks(List<Path> chunks) {
}
