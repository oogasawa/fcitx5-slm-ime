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
    /** Creates the operation; it keeps no state. */
    public CompareSystemsOp() {
    }

    /**
     * Converts the rows of a TSV file with Anthy ({@code eval/eval_anthy.py}).
     *
     * @param rest the arguments after {@code anthy}
     * @param out  receives the results
     * @param err  receives the messages
     * @return the exit status of {@link EvalTsv#evaluate}
     * @throws IOException when Anthy or a file cannot be used
     */
    private static int anthy(String[] rest, PrintStream out, PrintStream err) throws IOException {
        EvalTsv.Options o = EvalTsv.parse(rest, false);
        try (Anthy anthy = new Anthy()) {
            return EvalTsv.evaluate(o, anthy::convert, out, err, () -> { });
        }
    }

    /**
     * Converts the rows of a TSV file with a running {@code mozc_server} ({@code eval/eval_mozc.py}). One session is
     * used and reset after every conversion. Without {@code --socket} the server's socket is searched for, up to 10
     * seconds.
     * Chosen by hand; no measurement is recorded.
     *
     * @param rest the arguments after {@code mozc}
     * @param out  receives the results
     * @param err  receives the messages
     * @return the exit status of {@link EvalTsv#evaluate}, or 1 when no session can be created
     * @throws Exception when the server or a file cannot be used
     */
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

    /**
     * Checks that there are enough arguments.
     *
     * @param rest the arguments after the sub-command
     * @param n    the number of arguments that are needed at least
     * @throws IllegalArgumentException when there are fewer than {@code n}
     */
    private static void needArgs(String[] rest, int n) {
        if (rest.length < n) {
            throw new IllegalArgumentException("not enough arguments");
        }
    }

    /**
     * Returns the first 40 characters of a string in single quotes with NUL written as {@code \x00}, as the Python
     * program prints a socket path (an abstract socket name starts with NUL). The length 40 is that of the Python
     * program.
     *
     * @param s the string
     * @return the quoted text
     */
    private static String repr40(String s) {
        String cut = s.substring(0, Math.min(40, s.length())).replace("\0", "\\x00");
        return "'" + cut + "'";
    }

    /**
     * Runs the sub-command given by the first argument.
     *
     * @param args the sub-command followed by its arguments
     * @return the exit status of the sub-command, or 2 when no or an unknown sub-command is given
     * @throws IllegalArgumentException when {@code systems} or {@code cut} gets fewer than two arguments
     * @throws Exception                when a converter or a file cannot be used
     */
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

    /**
     * Runs {@code compare_systems.py} or {@code compare_cut.py}: Anthy is loaded first (an import in Python), then Mozc
     * is found. Each Mozc conversion uses a session of its own.
     *
     * @param rest    the arguments after the sub-command
     * @param systems true for {@code systems}, false for {@code cut}
     * @param out     receives the results
     * @param err     receives the messages
     * @return the exit status of {@link Comparison}
     * @throws Exception when a converter or a file cannot be used
     */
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
