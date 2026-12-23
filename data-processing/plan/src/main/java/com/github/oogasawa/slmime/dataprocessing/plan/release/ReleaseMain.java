package com.github.oogasawa.slmime.dataprocessing.plan.release;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * The commands of the release program.
 *
 * <pre>
 * ReleaseMain build TAG WORK_DIR    make and check the packages of a tag (run in the repository)
 * ReleaseMain publish WORK_DIR      create a draft on GitHub Releases from a successful build
 * </pre>
 */
public final class ReleaseMain {

    private static final Logger LOG = Logger.getLogger(ReleaseMain.class.getName());

    private ReleaseMain() {
    }

    /** Runs the six steps and deletes the containers, whatever the result. */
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

    public static void main(String[] args) {
        if (args.length == 3 && args[0].equals("build")) {
            build(Path.of(""), args[1], Path.of(args[2]));
        } else if (args.length == 2 && args[0].equals("publish")) {
            publish(Path.of(args[1]), ReleaseMain::run);
        } else {
            LOG.severe("usage: ReleaseMain build TAG WORK_DIR | publish WORK_DIR");
            System.exit(2);
        }
    }

    /**
     * Creates a draft release with the files of a build, only if the report has every check as succeeded and every
     * file still has the reported checksum.
     *
     * @param work   the work directory of the build
     * @param runner runs the {@code gh} command
     * @throws IllegalStateException otherwise; nothing is uploaded then
     */
    static void publish(Path work, Consumer<List<String>> runner) {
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
        for (String[] row : rows) {
            if (row[0].equals("tag")) {
                tag = row[1];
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
        for (String required : requiredChecks()) {
            if (!passed.contains(required)) {
                problems.add("missing check: " + required);
            }
        }
        /* an engine package per target, two models twice, the data package twice */
        int expected = ReleaseTarget.values().length + 6;
        if (files.size() != expected) {
            problems.add("the report has " + files.size() + " files, expected " + expected);
        }
        if (tag == null) {
            problems.add("the report names no tag");
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("not publishing:\n" + String.join("\n", problems));
        }
        List<String> command = new ArrayList<>(List.of("gh", "release", "create", tag, "--draft", "--verify-tag",
                "--title", tag, "--notes", "Packages built and checked by the release program."));
        command.addAll(files);
        command.add(work.resolve("out").resolve("SHA256SUMS").toString());
        runner.accept(command);
    }

    static List<String> requiredChecks() {
        List<String> checks = new ArrayList<>(List.of("packages model-deb", "packages model-rpm"));
        for (ReleaseTarget target : ReleaseTarget.values()) {
            for (String check : List.of("build", "install", "typing", "upgrade", "swap")) {
                checks.add(target.id() + " " + check);
            }
        }
        return checks;
    }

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
