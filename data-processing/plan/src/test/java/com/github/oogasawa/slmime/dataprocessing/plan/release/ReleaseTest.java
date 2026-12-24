package com.github.oogasawa.slmime.dataprocessing.plan.release;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What needs no container: the two release lines, and the stops before and after the builds. */
class ReleaseTest {

    private static final String CHANGELOG = "fcitx5-slm-ime (2.5.0~SNAPSHOT-1) UNRELEASED; urgency=medium\n";

    private static final String SPEC = "Name: fcitx5-slm-ime\nVersion:        2.5.0~SNAPSHOT\n";

    @TempDir
    Path work;

    private List<String> report() throws IOException {
        return report("v2.5.0", ReleaseLine.VERSION_2_5);
    }

    private List<String> report(String tag, ReleaseLine line) throws IOException {
        Files.createDirectories(work.resolve("out"));
        List<String> rows = new ArrayList<>(List.of("tag\t" + tag + "\tabc\t" + tag.substring(1)));
        for (String check : line.requiredChecks()) {
            rows.add("check\t" + check.replace(' ', '\t') + "\tok");
        }
        for (int i = 0; i < line.expectedFiles(); i++) {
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
                () -> ReleaseMain.publish(work, commands::add, tag -> "abc"));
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
    void publishStopsWhenTheTagWasMovedAfterTheBuild() throws IOException {
        Files.write(work.resolve(Release.REPORT), report());
        List<List<String>> commands = new ArrayList<>();
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> ReleaseMain.publish(work, commands::add, tag -> "def"));
        assertTrue(commands.isEmpty(), "nothing may be uploaded");
        assertTrue(e.getMessage().contains("abc") && e.getMessage().contains("def"), e.getMessage());
    }

    @Test
    void publishStopsWithoutAReport() {
        List<List<String>> commands = new ArrayList<>();
        assertThrows(IllegalStateException.class, () -> ReleaseMain.publish(work, commands::add, tag -> "abc"));
        assertTrue(commands.isEmpty());
    }

    @Test
    void publishCreatesADraftWhenEveryCheckSucceeded() throws IOException {
        Files.write(work.resolve(Release.REPORT), report());
        List<List<String>> commands = new ArrayList<>();
        ReleaseMain.publish(work, commands::add, tag -> "abc");
        assertEquals(1, commands.size());
        assertTrue(commands.get(0).containsAll(List.of("gh", "release", "create", "v2.5.0", "--draft")));
        assertFalse(commands.get(0).contains("--latest=false"));
    }

    @Test
    void publishOfVersion15IsNotTheLatestRelease() throws IOException {
        Files.write(work.resolve(Release.REPORT), report("v1.5.0", ReleaseLine.VERSION_1_5));
        List<List<String>> commands = new ArrayList<>();
        ReleaseMain.publish(work, commands::add, tag -> "abc");
        assertEquals(1, commands.size());
        assertTrue(commands.get(0).containsAll(List.of("v1.5.0", "--draft", "--latest=false")));
    }

    @Test
    void publishOfVersion15NeedsTheMoveToVersion25() throws IOException {
        List<String> rows = report("v1.5.0", ReleaseLine.VERSION_1_5);
        assertTrue(rows.remove("check\tdebian13-amd64\tto-2.5\tok"));
        assertTrue(stopped(rows).contains("missing check: debian13-amd64 to-2.5"));
    }

    @Test
    void theTagChoosesTheReleaseLine() {
        assertEquals(ReleaseLine.VERSION_1_5, ReleaseLine.of("v1.5.0"));
        assertEquals(ReleaseLine.VERSION_2_5, ReleaseLine.of("v2.5.0-SNAPSHOT"));
        assertThrows(IllegalStateException.class, () -> ReleaseLine.of("v3.0.0"));
        assertThrows(IllegalStateException.class, () -> ReleaseLine.of("1.5.0"));
    }

    @Test
    void eachLineHasItsTargetsAndPackages() {
        assertEquals(List.of(ReleaseTarget.UBUNTU2404_AMD64, ReleaseTarget.UBUNTU2404_ARM64,
                ReleaseTarget.DEBIAN13_AMD64, ReleaseTarget.DEBIAN13_ARM64), ReleaseLine.VERSION_1_5.targets());
        assertEquals(List.of(ReleaseTarget.values()), ReleaseLine.VERSION_2_5.targets());
        assertEquals(List.of("amd64", "arm64", "amd64", "arm64", "amd64"),
                ReleaseLine.VERSION_2_5.targets().stream().map(ReleaseTarget::arch).toList());
        assertEquals("fcitx5-slm-ime-model-torchscript", ReleaseLine.VERSION_1_5.modelPackage("standard"));
        assertEquals("fcitx5-slm-ime-model-extended-torchscript",
                ReleaseLine.VERSION_1_5.modelPackage("extended"));
        assertEquals("fcitx5-slm-ime-model", ReleaseLine.VERSION_2_5.modelPackage("standard"));
        assertEquals("fcitx5-slm-ime-model-extended", ReleaseLine.VERSION_2_5.modelPackage("extended"));
        assertEquals("model.pt", ReleaseLine.VERSION_1_5.modelFile());
        assertEquals("model.safetensors", ReleaseLine.VERSION_2_5.modelFile());
        assertEquals(11, ReleaseLine.VERSION_1_5.expectedFiles());
        assertEquals(12, ReleaseLine.VERSION_2_5.expectedFiles());
        assertFalse(ReleaseLine.VERSION_1_5.requiredChecks().contains("packages model-rpm"));
        assertTrue(ReleaseLine.VERSION_2_5.requiredChecks().contains("packages model-rpm"));
        assertFalse(ReleaseLine.VERSION_2_5.requiredChecks().contains("debian13-amd64 to-2.5"));
    }

    @Test
    void version15IsUpgradedFromThePublished130() {
        List<String> names = ReleaseLine.VERSION_1_5.previous(ReleaseTarget.UBUNTU2404_ARM64).stream()
                .map(ReleaseTarget.Asset::name).toList();
        assertEquals(List.of("fcitx5-slm-ime_1.3.0_arm64.deb", "slm-ime-server_1.3.0_arm64.deb",
                "slm-ime-model_1.3.0_all.deb"), names);
        assertTrue(ReleaseLine.VERSION_1_5.previousUrl().endsWith("/v1.3.0/"));
    }

    @Test
    void stopsWhileTheChecksumOfAModelIsNotKnown() {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> Release
                .checkKnownChecksums(ReleaseLine.VERSION_1_5, Map.of("hard_words.tsv", "0", "standard/tokenizer.json",
                        "0", "extended/tokenizer.json", "0", "standard/model.pt", "")));
        assertTrue(e.getMessage().contains("standard/model.pt and extended/model.pt is not known yet"));
        Release.checkKnownChecksums(ReleaseLine.VERSION_1_5);
        Release.checkKnownChecksums(ReleaseLine.VERSION_2_5);
    }

    @Test
    void stopsWithoutThePackagesOfVersion25() throws IOException {
        Path directory = work.resolve("version2.5");
        assertThrows(IllegalStateException.class, () -> Release.checkSwitchPackages(directory));
        Files.createDirectories(directory);
        Files.createFile(directory.resolve("fcitx5-slm-ime_2.5.0-1.deb13_amd64.deb"));
        Files.createFile(directory.resolve("fcitx5-slm-ime-data_2.5.0-1_all.deb"));
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> Release.checkSwitchPackages(directory));
        assertTrue(e.getMessage().contains("build 2.5 first"));
        Files.createFile(directory.resolve("fcitx5-slm-ime-model_1-1_all.deb"));
        assertEquals(3, Release.checkSwitchPackages(directory).size());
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
        assertEquals("1.5.0", Release.checkVersions("v1.5.0", "fcitx5-slm-ime (1.5.0-1) x\n", null));
        assertThrows(IllegalStateException.class,
                () -> Release.checkVersions("v1.5.0", "fcitx5-slm-ime (1.3.0-1) x\n", null));
    }
}
