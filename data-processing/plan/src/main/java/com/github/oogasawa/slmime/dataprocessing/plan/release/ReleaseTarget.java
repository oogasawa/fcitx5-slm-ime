package com.github.oogasawa.slmime.dataprocessing.plan.release;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * The environments that release packages are made for. This is the only place that decides them: the image with its
 * digest, what {@code /etc/os-release} and {@code uname -m} have to say in a container of it, the machine that runs
 * the container, and the packages of the previous release that an installation is upgraded from.
 */
public enum ReleaseTarget {

    /** Ubuntu 24.04 on x86_64. */
    UBUNTU2404_AMD64("ubuntu24.04-amd64", Images.UBUNTU_2404, "ubuntu", "24.04", "x86_64", Format.DEB, Host.W206,
            "ubuntu24.04", Previous.UBUNTU_AMD64, Previous.MODEL_DEB),
    /** Ubuntu 24.04 on aarch64. */
    UBUNTU2404_ARM64("ubuntu24.04-arm64", Images.UBUNTU_2404, "ubuntu", "24.04", "aarch64", Format.DEB, Host.GB10,
            "ubuntu24.04", Previous.UBUNTU_ARM64, Previous.MODEL_DEB),
    /** Debian 13 on x86_64. */
    DEBIAN13_AMD64("debian13-amd64", Images.DEBIAN_13, "debian", "13", "x86_64", Format.DEB, Host.W206,
            "deb13", Previous.DEBIAN_AMD64, Previous.MODEL_DEB),
    /** Debian 13 on aarch64. */
    DEBIAN13_ARM64("debian13-arm64", Images.DEBIAN_13, "debian", "13", "aarch64", Format.DEB, Host.GB10,
            "deb13", Previous.DEBIAN_ARM64, Previous.MODEL_DEB),
    /** Fedora 44 on x86_64. */
    FEDORA44_X86_64("fedora44-x86_64", Images.FEDORA_44, "fedora", "44", "x86_64", Format.RPM, Host.W206,
            "fc44", Previous.FEDORA, Previous.MODEL_RPM);

    /** The package format of a target. */
    public enum Format {
        /** Debian packages ({@code .deb}). */
        DEB,
        /** RPM packages ({@code .rpm}). */
        RPM
    }

    /** The machine whose containers a target is built and checked in. */
    public enum Host {
        /** The cluster W206; a container is a pod. */
        W206,
        /** The machine GB10 (aarch64); a container is a docker container. */
        GB10
    }

    /**
     * A file of the previous release.
     *
     * @param name   the asset name on GitHub Releases
     * @param sha256 its checksum
     */
    public record Asset(String name, String sha256) {
    }

    /** The base images, each pinned by its digest so that a build starts from the same system every time. */
    private static final class Images {
        /** Debian 13. */
        static final String DEBIAN_13 =
                "debian:13@sha256:db311a288aef4e4e0a3c2c1de9a948150774c7a16ac449fc117c899faff8902c";
        /** Fedora 44. */
        static final String FEDORA_44 =
                "fedora:44@sha256:15da97ed9aa94dd3d92c3925eb89520f6c80e07ea7ee24cba848d1f8b6912b3e";
        /** Ubuntu 24.04. */
        static final String UBUNTU_2404 =
                "ubuntu:24.04@sha256:541f4bc68ba6724c7bbf055e3f8e9fd1be134f690a5521a22e7904249ed82f09";
    }

    /** The files of release 2.5.1 that installations are upgraded from, with the SHA-256 of each. */
    private static final class Previous {
        /** The engine package for Debian 13 on x86_64. */
        static final Asset DEBIAN_AMD64 = new Asset("fcitx5-slm-ime_2.5.1-1.deb13_amd64.deb",
                "3b8656c102ad16289faec51531ef330b4b4b85c216988d5b065eedad68d4ffc0");
        /** The engine package for Debian 13 on aarch64. */
        static final Asset DEBIAN_ARM64 = new Asset("fcitx5-slm-ime_2.5.1-1.deb13_arm64.deb",
                "1d88f52326ddf07614eadfc5eb96ff41ed05fa28a0004115f7099403bec9a1b5");
        /** The engine package for Fedora 44 on x86_64. */
        static final Asset FEDORA = new Asset("fcitx5-slm-ime-2.5.1-1.fc44.x86_64.rpm",
                "814446af1d81d3c7a691710579b46e2cffe5a7bdba5cd7f771320e3d3a2d6458");
        /** The model package for Debian and Ubuntu. */
        static final Asset MODEL_DEB = new Asset("fcitx5-slm-ime-model_1-1_all.deb",
                "5d283fdcffabea9dde0c291a43c1c4ae5ae9d66105821a725bad575c1f0aa830");
        /** The model package for Fedora. */
        static final Asset MODEL_RPM = new Asset("fcitx5-slm-ime-model-1-1.fc44.noarch.rpm",
                "1dc534389dc443a2690c79bdbdae64489bd0ff1a61d893e43c93092e3d33d354");
        /** The engine package for Ubuntu 24.04 on x86_64. */
        static final Asset UBUNTU_AMD64 = new Asset("fcitx5-slm-ime_2.5.1-1.ubuntu24.04_amd64.deb",
                "df64803a047a33d7b606282a56f597f3f7d36d29d5326020b302b52b03a4d9f1");
        /** The engine package for Ubuntu 24.04 on aarch64. */
        static final Asset UBUNTU_ARM64 = new Asset("fcitx5-slm-ime_2.5.1-1.ubuntu24.04_arm64.deb",
                "ca2ca821216afaaa9f60589cba78d7f918b83b297a8a67b99b967458f5ec354a");
    }

    /** The name of the target in file names and reports. */
    private final String id;

    /** The container image with its digest. */
    private final String image;

    /** The value of {@code ID} in {@code /etc/os-release}. */
    private final String osId;

    /** The value of {@code VERSION_ID} in {@code /etc/os-release}. */
    private final String versionId;

    /** The output of {@code uname -m}. */
    private final String machine;

    /** The package format. */
    private final Format format;

    /** The machine that runs the container. */
    private final Host host;

    /** The part of a package release that names the distribution, such as {@code fc44}. */
    private final String suffix;

    /** The engine package that an installation is upgraded from. */
    private final Asset previousEngine;

    /** The model package that an installation is upgraded from. */
    private final Asset previousModel;

    /**
     * Defines a target.
     *
     * @param id             the name of the target
     * @param image          the container image with its digest
     * @param osId           the expected {@code ID} of {@code /etc/os-release}
     * @param versionId      the expected {@code VERSION_ID} of {@code /etc/os-release}
     * @param machine        the expected output of {@code uname -m}
     * @param format         the package format
     * @param host           the machine that runs the container
     * @param suffix         the part of a package release that names the distribution
     * @param previousEngine the engine package that an installation is upgraded from
     * @param previousModel  the model package that an installation is upgraded from
     */
    ReleaseTarget(String id, String image, String osId, String versionId, String machine, Format format, Host host,
            String suffix, Asset previousEngine, Asset previousModel) {
        this.id = id;
        this.image = image;
        this.osId = osId;
        this.versionId = versionId;
        this.machine = machine;
        this.format = format;
        this.host = host;
        this.suffix = suffix;
        this.previousEngine = previousEngine;
        this.previousModel = previousModel;
    }

    /**
     * Stops if a container is not the environment of this target.
     *
     * @param osRelease the text of {@code /etc/os-release}
     * @param unameM    the output of {@code uname -m}
     * @throws IllegalStateException if ID, VERSION_ID or the machine differ
     */
    public void checkEnvironment(String osRelease, String unameM) {
        Map<String, String> fields = osRelease.lines()
                .filter(line -> line.contains("="))
                .collect(Collectors.toMap(line -> line.substring(0, line.indexOf('=')),
                        line -> line.substring(line.indexOf('=') + 1).replace("\"", ""), (a, b) -> b));
        String actualId = fields.getOrDefault("ID", "(none)");
        String actualVersion = fields.getOrDefault("VERSION_ID", "(none)");
        if (!osId.equals(actualId) || !versionId.equals(actualVersion) || !machine.equals(unameM.strip())) {
            throw new IllegalStateException("environment mismatch for target " + id + ": expected ID=" + osId
                    + " VERSION_ID=" + versionId + " machine=" + machine + ", but the container has ID=" + actualId
                    + " VERSION_ID=" + actualVersion + " machine=" + unameM.strip());
        }
    }

    /**
     * Returns the package format.
     *
     * @return the format
     */
    public Format format() {
        return format;
    }

    /**
     * Returns the machine that runs the container of this target.
     *
     * @return the host
     */
    public Host host() {
        return host;
    }

    /**
     * Returns the name of this target in file names and reports.
     *
     * @return the name
     */
    public String id() {
        return id;
    }

    /**
     * Returns the container image of this target.
     *
     * @return the image with its digest
     */
    public String image() {
        return image;
    }

    /**
     * Returns the architecture as Debian names it.
     *
     * @return {@code arm64} or {@code amd64}
     */
    public String arch() {
        return machine.equals("aarch64") ? "arm64" : "amd64";
    }

    /**
     * Returns the engine package that an installation is upgraded from.
     *
     * @return the file
     */
    public Asset previousEngine() {
        return previousEngine;
    }

    /**
     * Returns the model package that an installation is upgraded from.
     *
     * @return the file
     */
    public Asset previousModel() {
        return previousModel;
    }

    /**
     * Returns the part of a package release that names the distribution.
     *
     * @return the suffix, such as {@code fc44}
     */
    public String suffix() {
        return suffix;
    }
}
