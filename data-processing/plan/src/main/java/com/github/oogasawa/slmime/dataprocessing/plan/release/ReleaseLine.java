package com.github.oogasawa.slmime.dataprocessing.plan.release;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A line of releases, chosen by the tag: 1.5 (a conversion server in Java computes a TorchScript model) or 2.5 (the
 * engine computes a safetensors model). What differs between the lines is decided here.
 */
public enum ReleaseLine {

    VERSION_1_5("v1.", "v1.3.0", "model.pt", "-torchscript"),
    VERSION_2_5("v2.", "v2.1.0", "model.safetensors", "");

    /** The check of 1.5 that an installation moves to 2.5 with its model; on {@link #SWITCH_TARGET} only. */
    static final String SWITCH_CHECK = "to-2.5";

    static final ReleaseTarget SWITCH_TARGET = ReleaseTarget.DEBIAN13_AMD64;

    private static final String RELEASES = "https://github.com/oogasawa/fcitx5-slm-ime/releases/download/";

    private final String tagPrefix;

    private final String previousTag;

    private final String modelFile;

    private final String modelSuffix;

    ReleaseLine(String tagPrefix, String previousTag, String modelFile, String modelSuffix) {
        this.tagPrefix = tagPrefix;
        this.previousTag = previousTag;
        this.modelFile = modelFile;
        this.modelSuffix = modelSuffix;
    }

    /**
     * Returns the line of a tag.
     *
     * @throws IllegalStateException if the tag belongs to no line
     */
    static ReleaseLine of(String tag) {
        return Arrays.stream(values()).filter(line -> tag.startsWith(line.tagPrefix)).findFirst()
                .orElseThrow(() -> new IllegalStateException("the tag '" + tag
                        + "' is neither of version 1.5 (v1.x) nor of version 2.5 (v2.x)"));
    }

    /**
     * The number of files of a release: the packages of every target and the data and model packages, which are the
     * same for all targets of a format.
     */
    int expectedFiles() {
        /*
         * 1.5: engine and server per target, data, two models; 2.5: engine per target, data and two models twice, and
         * the tar of the data that Source1 of the Fedora spec points to
         */
        return this == VERSION_1_5 ? targets().size() * 2 + 3 : targets().size() + 7;
    }

    /** The file with the weights that a model package installs. */
    String modelFile() {
        return modelFile;
    }

    /** The package name of a model ({@code standard} or {@code extended}). */
    String modelPackage(String model) {
        return "fcitx5-slm-ime-model" + (model.equals("standard") ? "" : "-" + model) + modelSuffix;
    }

    /** The published files that an installation of a target is upgraded from. */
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

    String previousUrl() {
        return RELEASES + previousTag + "/";
    }

    /** The checks that a build of this line has to have passed before it is published. */
    List<String> requiredChecks() {
        List<String> checks = new ArrayList<>(List.of("packages model-deb"));
        if (this == VERSION_2_5) {
            checks.add("packages model-rpm");
        }
        for (ReleaseTarget target : targets()) {
            for (String check : List.of("build", "install", "typing", "upgrade", "swap")) {
                checks.add(target.id() + " " + check);
            }
        }
        if (this == VERSION_1_5) {
            checks.add(SWITCH_TARGET.id() + " " + SWITCH_CHECK);
        }
        return checks;
    }

    /** 1.5 has Debian packages only. */
    List<ReleaseTarget> targets() {
        return Arrays.stream(ReleaseTarget.values())
                .filter(t -> this == VERSION_2_5 || t.format() == ReleaseTarget.Format.DEB)
                .toList();
    }
}
