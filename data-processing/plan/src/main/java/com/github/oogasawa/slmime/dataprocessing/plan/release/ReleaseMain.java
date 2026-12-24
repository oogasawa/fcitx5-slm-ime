package com.github.oogasawa.slmime.dataprocessing.plan.release;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * The commands of the release program.
 *
 * <pre>
 * ReleaseMain build TAG WORK_DIR    make and check the packages of a tag (run in the repository)
 * ReleaseMain publish WORK_DIR      create a draft on GitHub Releases from a successful build
 * </pre>
 *
 * <p>It runs on one thread. {@code build} uses {@link Release}; {@code publish} uses {@link ReleaseLine} and the
 * {@code gh} command.</p>
 */
public final class ReleaseMain {

    /** The log of the commands. */
    private static final Logger LOG = Logger.getLogger(ReleaseMain.class.getName());

    /** Not instantiated; the class only has static members. */
    private ReleaseMain() {
    }

    /**
     * Runs the six steps of {@link Release} and deletes the containers, whatever the result.
     *
     * @param repo the repository that the tag is in
     * @param tag  the tag to build
     * @param work the work directory; the report and the packages are written below it
     */
    static void build(Path repo, String tag, Path work) {
        try (Release release = new Release(repo, tag, work)) {
            release.step1();
            release.step2();
            release.step3();
            release.step4();
            release.step5();
            release.step6();
        }
        LOG.info(() -> "report: " + work.toAbsolutePath().resolve(Release.REPORT));
    }

    /**
     * Runs a command; ends the process with status 2 if the arguments are none of the two forms.
     *
     * @param args {@code build TAG WORK_DIR} or {@code publish WORK_DIR}
     */
    public static void main(String[] args) {
        if (args.length == 3 && args[0].equals("build")) {
            build(Path.of(""), args[1], Path.of(args[2]));
        } else if (args.length == 2 && args[0].equals("publish")) {
            publish(Path.of(args[1]), ReleaseMain::run, ReleaseMain::remoteCommit);
        } else {
            LOG.severe("usage: ReleaseMain build TAG WORK_DIR | publish WORK_DIR");
            System.exit(2);
        }
    }

    /**
     * Creates a draft release with the files of a build, only if the report has every check that the
     * {@link ReleaseLine} of its tag requires as succeeded and every file still has the reported checksum. A release
     * of 1.5 is not marked as the latest one. It also stops if the tag no longer names the commit that the report
     * says the packages were built from.
     *
     * @param work      the work directory of the build
     * @param runner    runs the {@code gh} command
     * @param tagCommit returns the commit that a tag names now, on the remote that {@code gh} publishes from
     * @throws IllegalStateException otherwise; nothing is uploaded then
     */
    static void publish(Path work, Consumer<List<String>> runner, Function<String, String> tagCommit) {
        List<String[]> rows;
        Path report = work.resolve(Release.REPORT);
        try {
            if (!Files.isRegularFile(report)) {
                throw new IllegalStateException("not publishing: there is no " + report);
            }
            rows = Files.readAllLines(report).stream().map(line -> line.split("\t")).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<String> problems = new ArrayList<>();
        Set<String> passed = new HashSet<>();
        List<String> files = new ArrayList<>();
        String tag = null;
        String builtCommit = null;
        for (String[] row : rows) {
            if (row[0].equals("tag")) {
                tag = row[1];
                builtCommit = row[2];
            } else if (row[0].equals("check")) {
                if (row[3].equals("ok")) {
                    passed.add(row[1] + " " + row[2]);
                } else {
                    problems.add("failed check: " + row[1] + " " + row[2]);
                }
            } else if (row[0].equals("file")) {
                Path file = work.resolve("out").resolve(row[1]);
                if (!Files.isRegularFile(file) || !Release.sha256(file).equals(row[2])) {
                    problems.add("file missing or changed since the checks: " + row[1]);
                }
                files.add(file.toString());
            }
        }
        if (tag == null) {
            problems.add("the report names no tag");
        } else {
            String current = tagCommit.apply(tag);
            if (!builtCommit.equals(current)) {
                problems.add("the tag " + tag + " names commit " + current + " now, but the packages were built from "
                        + builtCommit);
            }
            ReleaseLine line = ReleaseLine.of(tag);
            for (String required : line.requiredChecks()) {
                if (!passed.contains(required)) {
                    problems.add("missing check: " + required);
                }
            }
            if (files.size() != line.expectedFiles()) {
                problems.add("the report has " + files.size() + " files, expected " + line.expectedFiles());
            }
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("not publishing:\n" + String.join("\n", problems));
        }
        List<String> command = new ArrayList<>(List.of("gh", "release", "create", tag, "--draft", "--verify-tag",
                "--title", tag, "--notes", "Packages built and checked by the release program."));
        if (ReleaseLine.of(tag) == ReleaseLine.VERSION_1_5) {
            command.add("--latest=false");
        }
        command.addAll(files);
        command.add(work.resolve("out").resolve("SHA256SUMS").toString());
        runner.accept(command);
    }

    /**
     * Returns the commit that a tag names on the remote {@code origin}; the peeled one for an annotated tag.
     *
     * @param tag the tag
     * @return the commit, or {@code none} if the remote has no such tag
     * @throws IllegalStateException if {@code git ls-remote} fails
     */
    private static String remoteCommit(String tag) {
        try {
            Process process = new ProcessBuilder("git", "ls-remote", "origin", "refs/tags/" + tag,
                    "refs/tags/" + tag + "^{}").redirectError(ProcessBuilder.Redirect.INHERIT).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (process.waitFor() != 0) {
                throw new IllegalStateException("git ls-remote failed for " + tag);
            }
            String commit = "none";
            for (String line : output.split("\n")) {
                String[] columns = line.split("\t");
                if (columns.length == 2 && (columns[1].equals("refs/tags/" + tag + "^{}")
                        || (columns[1].equals("refs/tags/" + tag) && commit.equals("none")))) {
                    commit = columns[0];
                }
            }
            return commit;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * Runs a command with the output of this process and waits for it.
     *
     * @param command the command and its arguments
     * @throws IllegalStateException if it exits with a status other than 0
     */
    private static void run(List<String> command) {
        try {
            if (new ProcessBuilder(command).inheritIO().start().waitFor() != 0) {
                throw new IllegalStateException("gh failed");
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
