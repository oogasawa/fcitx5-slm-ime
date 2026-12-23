package com.github.oogasawa.slmime.dataprocessing.plan.release;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The three stops that need no container: versions, environment and publishing with missing checks. */
class ReleaseTest {

    private static final String CHANGELOG = "fcitx5-slm-ime (2.5.0~SNAPSHOT-1) UNRELEASED; urgency=medium\n";

    private static final String SPEC = "Name: fcitx5-slm-ime\nVersion:        2.5.0~SNAPSHOT\n";

    @TempDir
    Path work;

    private List<String> report() throws IOException {
        Files.createDirectories(work.resolve("out"));
        List<String> rows = new ArrayList<>(List.of("tag\tv9.9.9\tabc\t9.9.9"));
        for (String check : ReleaseMain.requiredChecks()) {
            rows.add("check\t" + check.replace(' ', '\t') + "\tok");
        }
        for (int i = 0; i < ReleaseTarget.values().length + 6; i++) {
            Path file = work.resolve("out").resolve("package" + i + ".deb");
            Files.writeString(file, "content " + i);
            rows.add("file\t" + file.getFileName() + "\t" + Release.sha256(file) + "\t9");
        }
        return rows;
    }

    private String stopped(List<String> rows) throws IOException {
        Files.write(work.resolve(Release.REPORT), rows);
        List<List<String>> commands = new ArrayList<>();
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> ReleaseMain.publish(work, commands::add));
        assertTrue(commands.isEmpty(), "nothing may be uploaded");
        return e.getMessage();
    }

    @Test
    void publishStopsOnAChangedFile() throws IOException {
        List<String> rows = report();
        Files.writeString(work.resolve("out").resolve("package0.deb"), "changed");
        assertTrue(stopped(rows).contains("file missing or changed since the checks: package0.deb"));
    }

    @Test
    void publishStopsOnAFailedCheck() throws IOException {
        List<String> rows = report();
        rows.replaceAll(r -> r.equals("check\tdebian13-amd64\ttyping\tok")
                ? "check\tdebian13-amd64\ttyping\tfailed" : r);
        assertTrue(stopped(rows).contains("failed check: debian13-amd64 typing"));
    }

    @Test
    void publishStopsOnAMissingCheck() throws IOException {
        List<String> rows = report();
        rows.remove("check\tfedora44-x86_64\tswap\tok");
        assertTrue(stopped(rows).contains("missing check: fedora44-x86_64 swap"));
    }

    @Test
    void publishStopsWithoutAReport() {
        List<List<String>> commands = new ArrayList<>();
        assertThrows(IllegalStateException.class, () -> ReleaseMain.publish(work, commands::add));
        assertTrue(commands.isEmpty());
    }

    @Test
    void publishCreatesADraftWhenEveryCheckSucceeded() throws IOException {
        Files.write(work.resolve(Release.REPORT), report());
        List<List<String>> commands = new ArrayList<>();
        ReleaseMain.publish(work, commands::add);
        assertEquals(1, commands.size());
        assertTrue(commands.get(0).containsAll(List.of("gh", "release", "create", "v9.9.9", "--draft")));
    }

    @Test
    void stopsOnAnEnvironmentOtherThanTheTarget() {
        ReleaseTarget target = ReleaseTarget.DEBIAN13_AMD64;
        target.checkEnvironment("ID=debian\nVERSION_ID=\"13\"\n", "x86_64\n");
        /* debian:sid has no VERSION_ID */
        assertThrows(IllegalStateException.class,
                () -> target.checkEnvironment("ID=debian\nVERSION_CODENAME=forky\n", "x86_64"));
        assertThrows(IllegalStateException.class,
                () -> target.checkEnvironment("ID=debian\nVERSION_ID=\"13\"\n", "aarch64"));
        assertThrows(IllegalStateException.class,
                () -> target.checkEnvironment("ID=ubuntu\nVERSION_ID=\"24.04\"\n", "x86_64"));
    }

    @Test
    void stopsOnAVersionMismatch() {
        assertEquals("2.5.0~SNAPSHOT", Release.checkVersions("v2.5.0-SNAPSHOT", CHANGELOG, SPEC));
        assertThrows(IllegalStateException.class, () -> Release.checkVersions("v2.5.0", CHANGELOG, SPEC));
        assertThrows(IllegalStateException.class, () -> Release.checkVersions("v2.5.0-SNAPSHOT", CHANGELOG,
                SPEC.replace("2.5.0~SNAPSHOT", "2.1.0")));
    }
}
