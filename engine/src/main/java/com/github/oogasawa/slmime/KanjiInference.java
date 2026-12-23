package com.github.oogasawa.slmime;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.logging.Logger;

/**
 * The entry of the jar. {@code --server PORT} runs the conversion server; other arguments are readings, converted and
 * written to the standard output.
 *
 * <p>The model is {@code model.safetensors} and the tokenizer {@code tokenizer.json} in {@code -Dmodel.dir}
 * ({@code -Dtokenizer} names another tokenizer). The words given to the model as hints are those of the user dictionary,
 * {@code $XDG_DATA_HOME/slm-ime/user_dictionary.tsv} ({@code SLM_IME_HINTS} names another table), as in the engine of
 * version 2.</p>
 */
public final class KanjiInference {

    private static final Logger log = Logger.getLogger(KanjiInference.class.getName());

    private KanjiInference() {
    }

    private static Path hintsTable() {
        String table = System.getenv("SLM_IME_HINTS");
        if (table != null && !table.isEmpty()) {
            return Paths.get(table);
        }
        String data = System.getenv("XDG_DATA_HOME");
        if (data == null || data.isEmpty()) {
            data = System.getProperty("user.home") + "/.local/share";
        }
        return Paths.get(data, "slm-ime", "user_dictionary.tsv");
    }

    public static void main(String[] args) throws Exception {
        // DJL reports its use to AWS when it loads an engine; an input method must not connect to the outside.
        System.setProperty("OPT_OUT_TRACKING", "true");
        Path modelDir = Paths.get(System.getProperty("model.dir", "model"));
        Path tokenizer = Paths.get(System.getProperty("tokenizer", modelDir.resolve("tokenizer.json").toString()));
        Path weights = modelDir.resolve("model.safetensors");
        if (args.length >= 2 && "--server".equals(args[0])) {
            new KanjiServer(weights, tokenizer, hintsTable()).startAndBlock(Integer.parseInt(args[1]));
            return;
        }
        if (args.length == 0) {
            log.severe("usage: --server PORT | READING...");
            System.exit(2);
        }
        try (KanjiModel model = new KanjiModel(weights, tokenizer, hintsTable())) {
            for (String reading : args) {
                System.out.println(model.translate(reading, ""));
            }
        }
    }
}
