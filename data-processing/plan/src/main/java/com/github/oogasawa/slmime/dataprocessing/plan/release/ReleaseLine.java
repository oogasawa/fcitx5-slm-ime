package com.github.oogasawa.slmime.dataprocessing.plan.release;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A line of releases, chosen by the tag: 1.5 (a conversion server in Java computes a TorchScript model) or 2.5 (the
 * engine computes a safetensors model). What differs between the lines is decided here.
 *
 * <p>{@link Release} and {@link ReleaseMain} ask it for the files and the checks of a release. The constants are
 * fixed and the methods keep no state, so any thread may use it.</p>
 */
public enum ReleaseLine {

    /** The tags {@code v1.*}: a conversion server in Java computes a TorchScript model. */
    VERSION_1_5("v1.", "v1.3.0", "model.pt", "-torchscript"),
    /** The tags {@code v2.*}: the engine computes a safetensors model itself. */
    VERSION_2_5("v2.", "v2.1.0", "model.safetensors", "");

    /** The check of 1.5 that an installation moves to 2.5 with its model; on {@link #SWITCH_TARGET} only. */
    static final String SWITCH_CHECK = "to-2.5";

    /** The only target on which {@link #SWITCH_CHECK} is run. Chosen by hand; no measurement is recorded. */
    static final ReleaseTarget SWITCH_TARGET = ReleaseTarget.DEBIAN13_AMD64;

    /** The address of the downloads of the releases; the tag and the file name follow. */
    private static final String RELEASES = "https://github.com/oogasawa/fcitx5-slm-ime/releases/download/";

    /** The beginning of the tags of this line. */
    private final String tagPrefix;

    /** The tag of the release that an installation is upgraded from. */
    private final String previousTag;

    /** The name of the weights file that a model package installs. */
    private final String modelFile;

    /** The end of the name of a model package. */
    private final String modelSuffix;

    /**
     * Defines a line.
     *
     * @param tagPrefix   the beginning of the tags of the line
     * @param previousTag the tag of the release that an installation is upgraded from
     * @param modelFile   the name of the weights file that a model package installs
     * @param modelSuffix the end of the name of a model package
     */
    ReleaseLine(String tagPrefix, String previousTag, String modelFile, String modelSuffix) {
        this.tagPrefix = tagPrefix;
        this.previousTag = previousTag;
        this.modelFile = modelFile;
        this.modelSuffix = modelSuffix;
    }

    /**
     * Returns the line of a tag.
     *
     * @param tag the tag, such as {@code v2.5.0}
     * @return the line whose prefix the tag has
     * @throws IllegalStateException if the tag belongs to no line
     */
    static ReleaseLine of(String tag) {
        return Arrays.stream(values()).filter(line -> tag.startsWith(line.tagPrefix)).findFirst()
                .orElseThrow(() -> new IllegalStateException("the tag '" + tag
                        + "' is neither of version 1.5 (v1.x) nor of version 2.5 (v2.x)"));
    }

    /**
     * The number of files of a release: the packages of every target and the model packages, which are the
     * same for all targets of a format.
     *
     * @return the number of files
     */
    int expectedFiles() {
        // 1.5: engine and server per target, model; 2.5: engine per target, model as deb and as RPM
        return this == VERSION_1_5 ? targets().size() * 2 + 1 : targets().size() + 2;
    }

    /**
     * Returns the name of the weights file that a model package installs.
     *
     * @return the file name
     */
    String modelFile() {
        return modelFile;
    }

    /**
     * Returns the package name of the model.
     *
     * @return the package name
     */
    String modelPackage() {
        return "fcitx5-slm-ime-model" + modelSuffix;
    }

    /**
     * Returns the published files that an installation of a target is upgraded from.
     *
     * @param target the target
     * @return for 2.5 the engine and the model of the target; for 1.5 the engine, the server and the model of the
     *         release 1.3.0, with their SHA-256
     */
    List<ReleaseTarget.Asset> previous(ReleaseTarget target) {
        if (this == VERSION_2_5) {
            return List.of(target.previousEngine(), target.previousModel());
        }
        boolean arm = target.arch().equals("arm64");
        return List.of(
                arm ? new ReleaseTarget.Asset("fcitx5-slm-ime_1.3.0_arm64.deb",
                        "efef0bc344b346973ab13a3be383b6f0ab1745e4c18568c3384dd913e9aba778")
                        : new ReleaseTarget.Asset("fcitx5-slm-ime_1.3.0_amd64.deb",
                                "abdcc928a58df664237d5b5f13750e875c76330f5eb55bb12fb006c631393cb2"),
                arm ? new ReleaseTarget.Asset("slm-ime-server_1.3.0_arm64.deb",
                        "7cb8ad5bebc0364e19fa5c80021980d7d2af8fb40a748371d528048356c0c05f")
                        : new ReleaseTarget.Asset("slm-ime-server_1.3.0_amd64.deb",
                                "7e5f58359c9bfa61ff5a2a4ee2bc1e38300c9dcb198f6efc0e37ba7b323e0aa9"),
                new ReleaseTarget.Asset("slm-ime-model_1.3.0_all.deb",
                        "bd360caa35c84c7a00fa5805e4811e6b8d4c0b183200ec9892bb31b638815597"));
    }

    /**
     * Returns the one published release of this line that a model update ({@code build-model}) adds a model to.
     *
     * @return {@code v2.5.1} for 2.5, {@code v1.5.0} for 1.5
     */
    String modelReleaseTag() {
        return this == VERSION_2_5 ? "v2.5.1" : "v1.5.0";
    }

    /**
     * Returns the commit that the engine of a model update is built from, as a name that {@code git} resolves.
     * The engine packages of 1.5.0 were withdrawn on 2026-12-27 and users build 1.5 from the {@code 1.x} branch,
     * so 1.5 takes the head of that branch; 2.5 takes its tag, whose packages are published.
     *
     * @return the revision
     */
    String modelUpdateSource() {
        return this == VERSION_2_5 ? modelReleaseTag() : "origin/1.x";
    }

    /**
     * Returns the published files of {@link #modelReleaseTag()} that a model update starts the upgrade from, with
     * the SHA-256 of its {@code SHA256SUMS}. For 2.5 the engine of the target and the model {@code 1-1}; for 1.5
     * the model {@code 1-1} only, because 1.5 has no published engine.
     *
     * @param target the target
     * @return the files
     */
    List<ReleaseTarget.Asset> modelUpdatePrevious(ReleaseTarget target) {
        if (this == VERSION_1_5) {
            return List.of(new ReleaseTarget.Asset("fcitx5-slm-ime-model-torchscript_1-1_all.deb",
                    "73995e97e497a49e9d8357eb707729e8eda1666b795a564c4a887c86d604ee19"));
        }
        ReleaseTarget.Asset engine = switch (target) {
            case UBUNTU2404_AMD64 -> new ReleaseTarget.Asset("fcitx5-slm-ime_2.5.1-1.ubuntu24.04_amd64.deb",
                    "df64803a047a33d7b606282a56f597f3f7d36d29d5326020b302b52b03a4d9f1");
            case UBUNTU2404_ARM64 -> new ReleaseTarget.Asset("fcitx5-slm-ime_2.5.1-1.ubuntu24.04_arm64.deb",
                    "ca2ca821216afaaa9f60589cba78d7f918b83b297a8a67b99b967458f5ec354a");
            case DEBIAN13_AMD64 -> new ReleaseTarget.Asset("fcitx5-slm-ime_2.5.1-1.deb13_amd64.deb",
                    "3b8656c102ad16289faec51531ef330b4b4b85c216988d5b065eedad68d4ffc0");
            case DEBIAN13_ARM64 -> new ReleaseTarget.Asset("fcitx5-slm-ime_2.5.1-1.deb13_arm64.deb",
                    "1d88f52326ddf07614eadfc5eb96ff41ed05fa28a0004115f7099403bec9a1b5");
            case FEDORA44_X86_64 -> new ReleaseTarget.Asset("fcitx5-slm-ime-2.5.1-1.fc44.x86_64.rpm",
                    "814446af1d81d3c7a691710579b46e2cffe5a7bdba5cd7f771320e3d3a2d6458");
        };
        ReleaseTarget.Asset model = target.format() == ReleaseTarget.Format.DEB
                ? new ReleaseTarget.Asset("fcitx5-slm-ime-model_1-1_all.deb",
                        "5d283fdcffabea9dde0c291a43c1c4ae5ae9d66105821a725bad575c1f0aa830")
                : new ReleaseTarget.Asset("fcitx5-slm-ime-model-1-1.fc44.noarch.rpm",
                        "1dc534389dc443a2690c79bdbdae64489bd0ff1a61d893e43c93092e3d33d354");
        return List.of(engine, model);
    }

    /**
     * Returns the pattern of the names of the model packages that a model update publishes.
     *
     * @return a regular expression for the whole file name: deb and RPM for 2.5, deb for 1.5
     */
    String modelPackagePattern() {
        String deb = Pattern.quote(modelPackage()) + "_.*_all\\.deb";
        return this == VERSION_2_5 ? deb + "|" + Pattern.quote(modelPackage()) + "-[0-9].*\\.rpm"
                : deb;
    }

    /**
     * Returns the address of the files of a published release.
     *
     * @param tag the tag of the release
     * @return the address, ending with a slash
     */
    static String releaseUrl(String tag) {
        return RELEASES + tag + "/";
    }

    /**
     * Returns the address of the files of the release that an installation is upgraded from.
     *
     * @return the address, ending with a slash
     */
    String previousUrl() {
        return RELEASES + previousTag + "/";
    }

    /**
     * Returns the checks that a build of this line has to have passed before it is published.
     *
     * @return the checks, each as the target or package name, a space and the check name
     */
    List<String> requiredChecks() {
        List<String> checks = new ArrayList<>(List.of("packages model-deb"));
        if (this == VERSION_2_5) {
            checks.add("packages model-rpm");
        }
        for (ReleaseTarget target : targets()) {
            for (String check : List.of("build", "install", "typing", "upgrade")) {
                checks.add(target.id() + " " + check);
            }
        }
        if (this == VERSION_1_5) {
            checks.add(SWITCH_TARGET.id() + " " + SWITCH_CHECK);
        }
        return checks;
    }

    /**
     * Returns the targets of this line; 1.5 has Debian packages only.
     *
     * @return the targets
     */
    List<ReleaseTarget> targets() {
        return Arrays.stream(ReleaseTarget.values())
                .filter(t -> this == VERSION_2_5 || t.format() == ReleaseTarget.Format.DEB)
                .toList();
    }
}
