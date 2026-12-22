package com.github.oogasawa.slmime.dataprocessing.prod;

import com.github.oogasawa.slmime.dataprocessing.prod.comparesystems.Anthy;
import com.github.oogasawa.slmime.dataprocessing.prod.comparesystems.Comparison;
import com.github.oogasawa.slmime.dataprocessing.prod.comparesystems.EvalTsv;
import com.github.oogasawa.slmime.dataprocessing.prod.comparesystems.MozcClient;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Compare models, Mozc and Anthy. The first argument picks the Python program that is replaced:
 * <ul>
 *   <li>{@code systems}: eval/compare_systems.py</li>
 *   <li>{@code cut}: eval/compare_cut.py</li>
 *   <li>{@code mozc}: eval/eval_mozc.py</li>
 *   <li>{@code anthy}: eval/eval_anthy.py</li>
 * </ul>
 * The remaining arguments are the ones of that Python program. {@code mozc} and {@code anthy} also take
 * {@code --ms-out FILE}, which writes the wall-clock milliseconds of every conversion call (one line per sample;
 * for Mozc including the session reset), so that {@code score-conversions --times} can fill {@code ms_per_row}.
 */
public final class CompareSystemsOp implements Operation {
    private static int anthy(String[] rest, PrintStream out, PrintStream err) throws IOException {
        EvalTsv.Options o = EvalTsv.parse(rest, false);
        try (Anthy anthy = new Anthy()) {
            return EvalTsv.evaluate(o, anthy::convert, out, err, () -> { });
        }
    }

    private static int mozc(String[] rest, PrintStream out, PrintStream err) throws Exception {
        EvalTsv.Options o = EvalTsv.parse(rest, true);
        String socketPath = o.socket != null ? o.socket : MozcClient.findSocket(10.0);
        err.print("Connecting to mozc_server: " + repr40(socketPath) + "\n");
        MozcClient client = new MozcClient(socketPath);
        long session = client.createSession();
        err.print("Session ID: " + Long.toUnsignedString(session) + "\n");
        if (session == 0) {
            err.print("ERROR: Failed to create session (session_id=0)\n");
            return 1;
        }
        int rc = EvalTsv.evaluate(o, kana -> {
            String hypothesis = client.convertKana(session, kana);
            client.resetSession(session);
            return hypothesis;
        }, out, err, () -> client.deleteSession(session));
        return rc;
    }

    @Override public String name() { return "compare-systems"; }

    private static void needArgs(String[] rest, int n) {
        if (rest.length < n) {
            throw new IllegalArgumentException("not enough arguments");
        }
    }

    private static String repr40(String s) {
        String cut = s.substring(0, Math.min(40, s.length())).replace("\0", "\\x00");
        return "'" + cut + "'";
    }

    @Override public int run(String[] args) throws Exception {
        if (args.length == 0) {
            System.err.println("usage: compare-systems " + usage());
            return 2;
        }
        String[] rest = Arrays.copyOfRange(args, 1, args.length);
        PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), false, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8);
        try {
            return switch (args[0]) {
                case "systems" -> {
                    needArgs(rest, 2);
                    yield withEngines(rest, true, out, err);
                }
                case "cut" -> {
                    needArgs(rest, 2);
                    yield withEngines(rest, false, out, err);
                }
                case "mozc" -> mozc(rest, out, err);
                case "anthy" -> anthy(rest, out, err);
                default -> {
                    err.print("compare-systems: unknown sub-command " + args[0] + "\n");
                    yield 2;
                }
            };
        } finally {
            out.flush();
        }
    }

    @Override public String usage() {
        return "systems <test.tsv> <model-hypotheses.tsv> [per-sentence-output.tsv] | "
                + "cut <with_context.tsv> <per-sentence-output.tsv> <name>=<hypotheses.tsv>[:reading|:empty] ... | "
                + "mozc <tsv> [--limit N] [--socket PATH] [--output FILE] [--ms-out FILE] | "
                + "anthy <tsv> [--limit N] [--output FILE] [--ms-out FILE]";
    }

    /** compare_systems.py and compare_cut.py: Anthy is loaded first (an import in Python), then Mozc is found. */
    private static int withEngines(String[] rest, boolean systems, PrintStream out, PrintStream err) throws Exception {
        try (Anthy anthy = new Anthy()) {
            MozcClient mozc = new MozcClient(MozcClient.findSocket(10.0));
            Comparison.Converter mozcKana = text -> {
                long session = mozc.createSession();
                try {
                    return mozc.convertKana(session, text);
                } finally {
                    mozc.deleteSession(session);
                }
            };
            Comparison.Converter anthyKana = anthy::convert;
            return systems ? Comparison.systems(rest, mozcKana, anthyKana, out, err)
                    : Comparison.cut(rest, mozcKana, anthyKana, out, err);
        }
    }
}
