package com.github.oogasawa.slmime.dataprocessing.plan.data;

import java.nio.file.Path;
import java.util.List;

/**
 * Form (3), the bunsetsu data: a set of chunk files in which an LLM has written the readings and the bunsetsu
 * boundaries.
 *
 * @param chunks the paths of the chunk files, such as {@code ROOT/wikipedia/3-bunsetsu/strategy1-wiki_0000010_pairs.tsv}
 */
public record BunsetsuChunks(List<Path> chunks) {
}
