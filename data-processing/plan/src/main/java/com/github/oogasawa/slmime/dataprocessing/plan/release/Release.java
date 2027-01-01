package com.github.oogasawa.slmime.dataprocessing.plan.release;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Makes the release packages of a tag and checks them, in six steps that each stop at a failure:
 * {@link #step1()} takes the source of the tag, {@link #step2()} builds and tests the engine in every
 * {@link ReleaseTarget}, {@link #step3()} builds the model packages, {@link #step4()} installs the built
 * files in new containers and types, {@link #step5()} upgrades from the previous release, and
 * {@link #step6()} writes the report that the {@code publish} command reads.
 *
 * <p>The work directory holds {@code input/} (given:
 * {@code standard/{<weights>,tokenizer.json}}), {@code out/} (the files to publish) and {@code log/}.
 *
 * <p>The tag chooses the {@link ReleaseLine}. A build of 1.5 takes the packaging of the model packages and the typing
 * program from the {@code HEAD} of the repository (the {@code 1.x} branch has neither), and needs the packages of 2.5
 * for Debian 13 amd64 in {@code input/version2.5/} to check the move from 1.5 to 2.5.
 *
 * <p>{@link ReleaseMain} calls the steps one after the other on one thread. Inside a step, the job of every target
 * runs in the actor of the target, and the containers are shared between the steps through {@link #installed}. The
 * containers are made with {@link BuildHost}, and {@link #close()} deletes them.
 */
public class Release implements AutoCloseable {

    /** A job of one target, run by the actor of the target; the actor runs one job at a time. */
    private static final class Worker {

        /** The target of this worker. */
        private final ReleaseTarget target;

        /**
         * Makes the worker of a target.
         *
         * @param target the target
         */
        Worker(ReleaseTarget target) {
            this.target = target;
        }

        /**
         * Runs a job for the target and records how long it took.
         *
         * @param job the job
         * @return {@code null} if it succeeded, otherwise the target and the message of the failure
         */
        String run(Consumer<ReleaseTarget> job) {
            long start = System.nanoTime();
            try {
                job.accept(target);
                LOG.info(() -> target.id() + ": done in " + Duration.ofNanos(System.nanoTime() - start).toSeconds()
                        + " s");
                return null;
            } catch (RuntimeException e) {
                LOG.log(Level.SEVERE, target.id() + ": failed", e);
                return target.id() + ": " + e.getMessage();
            } finally {
                seconds = Duration.ofNanos(System.nanoTime() - start).toSeconds();
            }
        }

        /** The seconds that the last job took. */
        private long seconds;

        /**
         * Returns the seconds that the last job took.
         *
         * @return the seconds
         */
        long seconds() {
            return seconds;
        }
    }

    /** The text that the typing of {@link #READING} has to commit. */
    static final String EXPECTED_COMMIT = "今日はいい天気です";

    /** The reading that is typed to check an installed model. */
    static final String READING = "kyouhaiitenkidesu";

    /** The name of the report file in the work directory. */
    static final String REPORT = "release-report.tsv";

    /** The address of the machine GB10, which builds the targets for aarch64. */
    private static final String GB10_ADDRESS = "192.168.5.18";

    /** The log of the steps. */
    private static final Logger LOG = Logger.getLogger(Release.class.getName());

    /** The address of GraalVM CE, the JDK that the 1.5 server is built with and whose runtime its package carries. */
    private static final String JDK_URL =
            "https://github.com/graalvm/graalvm-ce-builds/releases/download/jdk-25.0.2/";

    /** The JDK for x86_64, with its SHA-256. */
    private static final ReleaseTarget.Asset JDK_AMD64 = new ReleaseTarget.Asset(
            "graalvm-community-jdk-25.0.2_linux-x64_bin.tar.gz",
            "e0be791c8fda4d03b6b0a0cb824fef3149736170057b3a515252b44419606af0");

    /** The JDK for aarch64, with its SHA-256. */
    private static final ReleaseTarget.Asset JDK_ARM64 = new ReleaseTarget.Asset(
            "graalvm-community-jdk-25.0.2_linux-aarch64_bin.tar.gz",
            "b4580d9f223d0a4b3a1757e58b18ff4c1db950e67e105fc5cb741457d2384a71");

    /** The model of the packages: its directory below {@code input/} and {@code packaging/model/}. */
    private static final String MODEL = "standard";

    /** The SHA-256 of every input; an empty one is of a file that is not made yet, and a build that needs it stops. */
    private static final Map<String, String> INPUT_SHA256 = Map.of(
            "standard/model.pt", "bf74e179abd96e19ec036f60cd68bf7de01f75ed1d87c9233db33f2753e94983",
            "standard/model.safetensors", "7b75be5ed27bd5b108232adc641570aa9caf48ee34fead23e26f5c16e984ae52",
            "standard/tokenizer.json", "7ad5fd1d3f9d6ef570109e81df782825836b744c64ed4721f117853759b43f3e");

    /** The repository that the tag is read from. */
    private final Path repo;

    /** The tag to build. */
    private final String tag;

    /** The line of the tag. */
    private final ReleaseLine line;

    /** The work directory. */
    private final Path work;

    /**
     * Whether this build only adds a model to the published release of its line ({@code build-model}): the
     * engine is built from {@link ReleaseLine#modelUpdateSource()} to check the model with, the model packaging is
     * taken from {@code HEAD}, and step 5 upgrades from the model {@code 1-1} of the same release.
     */
    private final boolean modelOnly;

    /** The time of this run in base 36, which keeps the container names of two runs apart. */
    private final String run = Long.toString(System.currentTimeMillis() / 1000, 36);

    /** The containers of step 4, which step 5 upgrades. */
    private final Map<ReleaseTarget, BuildHost> installed = new ConcurrentHashMap<>();

    /** Every container that was started; {@link #close()} deletes them. Guarded by itself. */
    private final List<BuildHost> hosts = new ArrayList<>();

    /** The rows of the report, tab separated; written by {@link #step6()}. Guarded by itself. */
    private final List<String> rows = java.util.Collections.synchronizedList(new ArrayList<>());

    /**
     * Prepares a build.
     *
     * @param repo the repository that the tag is in
     * @param tag  the tag to build
     * @param work the work directory; it is made if it does not exist
     * @throws IllegalStateException    if the tag belongs to no {@link ReleaseLine}
     * @throws java.io.UncheckedIOException if a directory cannot be made
     */
    public Release(Path repo, String tag, Path work) {
        this(repo, tag, work, false);
    }

    /**
     * Prepares a build, or a model update of the published release of a line.
     *
     * @param repo      the repository that the tag is in
     * @param tag       the tag to build
     * @param work      the work directory; it is made if it does not exist
     * @param modelOnly whether only the model of the release {@link ReleaseLine#modelReleaseTag()} is updated
     * @throws IllegalStateException    if the tag belongs to no {@link ReleaseLine}, or a model update names
     *                                  another tag than the published release of its line
     * @throws java.io.UncheckedIOException if a directory cannot be made
     */
    public Release(Path repo, String tag, Path work, boolean modelOnly) {
        this.repo = repo.toAbsolutePath();
        this.tag = tag;
        this.line = ReleaseLine.of(tag);
        this.work = work.toAbsolutePath();
        this.modelOnly = modelOnly;
        if (modelOnly && !tag.equals(line.modelReleaseTag())) {
            throw new IllegalStateException("a model update adds to " + line.modelReleaseTag() + ", not to " + tag);
        }
        try {
            Files.createDirectories(this.work.resolve("out"));
            Files.createDirectories(this.work.resolve("log"));
            Files.createDirectories(this.work.resolve("typing"));
            Files.createDirectories(this.work.resolve("previous"));
            Files.createDirectories(this.work.resolve("jdk"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Checks that every input of a line has a checksum to be compared with.
     *
     * @param line the line
     * @throws IllegalStateException naming the inputs whose checksum is not known yet
     */
    static void checkKnownChecksums(ReleaseLine line) {
        checkKnownChecksums(line, INPUT_SHA256);
    }

    /**
     * As {@link #checkKnownChecksums(ReleaseLine)}, with a given table of checksums.
     *
     * @param line      the line
     * @param checksums the SHA-256 by the name of an input
     * @throws IllegalStateException naming the inputs whose checksum is empty or missing
     */
    static void checkKnownChecksums(ReleaseLine line, Map<String, String> checksums) {
        List<String> unknown = inputNames(line).stream().filter(n -> checksums.getOrDefault(n, "").isEmpty())
                .toList();
        if (!unknown.isEmpty()) {
            throw new IllegalStateException("the sha256 of " + String.join(" and ", unknown)
                    + " is not known yet: write it in Release.INPUT_SHA256");
        }
    }

    /**
     * Returns the packages of 2.5 for Debian 13 amd64 that the move from 1.5 is checked with: the engine and the
     * standard model.
     *
     * @param directory {@code input/version2.5} of the work directory
     * @return the two files
     * @throws IllegalStateException if one of them is not there
     */
    static List<Path> checkSwitchPackages(Path directory) {
        List<Path> found = new ArrayList<>();
        for (String pattern : List.of("fcitx5-slm-ime_2\\..*\\.deb13_amd64\\.deb",
                "fcitx5-slm-ime-model_.*_all\\.deb")) {
            try (Stream<Path> files = Files.isDirectory(directory) ? Files.list(directory) : Stream.empty()) {
                List<Path> matches = files.filter(f -> f.getFileName().toString().matches(pattern)).toList();
                if (matches.size() != 1) {
                    throw new IllegalStateException("the check of the move to 2.5 needs one file matching " + pattern
                            + " in " + directory + ", found " + matches.size()
                            + ": build 2.5 first and copy its packages there");
                }
                found.add(matches.get(0));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return found;
    }

    /**
     * Checks that the tag, the Debian changelog and the Fedora spec name one version.
     *
     * @param tag       the tag
     * @param changelog the text of {@code debian/changelog}
     * @param spec      the Fedora spec, or {@code null} for a line without RPM packages
     * @return the version as the packages write it ({@code -} of the tag is {@code ~})
     * @throws IllegalStateException if they differ
     */
    static String checkVersions(String tag, String changelog, String spec) {
        if (!tag.startsWith("v")) {
            throw new IllegalStateException("version mismatch: the tag '" + tag + "' does not start with v");
        }
        String version = tag.substring(1).replace('-', '~');
        Matcher deb = Pattern.compile("\\A\\S+ \\((\\S+)-[^-\\s]+\\)").matcher(changelog);
        String debVersion = deb.find() ? deb.group(1) : "(none)";
        String rpmVersion = version;
        if (spec != null) {
            Matcher rpm = Pattern.compile("(?m)^Version:\\s*(\\S+)").matcher(spec);
            rpmVersion = rpm.find() ? rpm.group(1) : "(none)";
        }
        if (!version.equals(debVersion) || !version.equals(rpmVersion)) {
            throw new IllegalStateException("version mismatch: tag " + tag + " means " + version
                    + ", debian/changelog has " + debVersion
                    + (spec == null ? "" : ", the Fedora spec has " + rpmVersion));
        }
        return version;
    }

    /**
     * Returns the names of the inputs that a line needs.
     *
     * @param line the line
     * @return the names relative to {@code input/}
     */
    private static List<String> inputNames(ReleaseLine line) {
        return List.of(MODEL + "/" + line.modelFile(), MODEL + "/tokenizer.json");
    }

    /**
     * Returns the SHA-256 of a file.
     *
     * @param file the file
     * @return the checksum in lower-case hexadecimal
     * @throws java.io.UncheckedIOException if the file cannot be read
     */
    static String sha256(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[1 << 16];
            for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                digest.update(buffer, 0, n);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Builds the model package as deb in one container of Debian 13 amd64 (2.5). */
    private void buildModelDebs() {
        BuildHost host = newHost(ReleaseTarget.DEBIAN13_AMD64, "models-deb", ReleaseTarget.DEBIAN13_AMD64.image());
        sendSource(host);
        sendModel(host);
        StringBuilder script = new StringBuilder(debBuildDependencies()).append("mkdir -p /work/out\n");
        script.append("(cd packaging/model/").append(MODEL).append(" && MODEL_DIR=/work/models/").append(MODEL)
                .append(" dpkg-buildpackage -b -us -uc && cp ../*.deb /work/out/)\n");
        host.script(script.toString());
        fetchPackages(host, "cd /work/out && ls fcitx5-slm-ime-model*_all.deb");
        rows.add("check\tpackages\tmodel-deb\tok");
    }

    /**
     * Builds the engine of a target and the typing program, and keeps the typing program for step 4.
     *
     * @param target the target
     * @param image  the image of the container
     * @throws IllegalStateException if the container is not the environment of the target
     */
    private void buildEngine(ReleaseTarget target, String image) {
        BuildHost host = newHost(target, "build", image);
        target.checkEnvironment(host.script("cat /etc/os-release"), host.script("uname -m"));
        sendSource(host);
        if (line == ReleaseLine.VERSION_1_5) {
            buildServerDebs(target, host);
        } else if (target.format() == ReleaseTarget.Format.DEB) {
            host.script(debBuildDependencies()
                    + "DEB_BUILD_OPTIONS=parallel=4 packaging/debian/build-release.sh " + target.suffix()
                    + " /work/out\n");
            fetchPackages(host, "cd /work/out && ls fcitx5-slm-ime_*.deb");
        } else {
            host.script(rpmTree() + """
                    dnf install -y -q rpm-build
                    dnf builddep -y -q packaging/fedora/fcitx5-slm-ime.spec
                    version=$(sed -n 's/^Version:[[:space:]]*//p' packaging/fedora/fcitx5-slm-ime.spec)
                    cp -a /work/src /work/fcitx5-slm-ime-$version
                    tar -C /work -czf /work/rpm/SOURCES/fcitx5-slm-ime-$version.tar.gz fcitx5-slm-ime-$version
                    rpmbuild -bb --define "_topdir /work/rpm" --define "_smp_build_ncpus 4" \
                        packaging/fedora/fcitx5-slm-ime.spec
                    """);
            fetchPackages(host, "cd /work/rpm/RPMS && ls x86_64/fcitx5-slm-ime-[0-9]*.rpm",
                    "/work/rpm/RPMS");
        }
        // The typing program and the test frontend of fcitx5 that it loads; neither goes into a package.
        host.script((line == ReleaseLine.VERSION_1_5 ? """
                mkdir -p /work/typing-src
                cp /work/src/engine/src/test/cpp/release-typing.cpp /work/typing-src/
                printf '%s\n' 'cmake_minimum_required(VERSION 3.16)' 'project(release-typing CXX)' \
                    'set(CMAKE_CXX_STANDARD 20)' 'find_package(Fcitx5Core REQUIRED)' \
                    'find_package(Fcitx5Module REQUIRED COMPONENTS TestFrontend)' \
                    'add_executable(release-typing release-typing.cpp)' \
                    'target_link_libraries(release-typing PRIVATE Fcitx5::Core Fcitx5::Module::TestFrontend)' \
                    > /work/typing-src/CMakeLists.txt
                cmake -S /work/typing-src -B /work/typing -DCMAKE_BUILD_TYPE=Release > /dev/null
                cmake --build /work/typing -j4
                """ : """
                cd /work/src
                cmake -S engine -B /work/typing -DCMAKE_BUILD_TYPE=Release > /dev/null
                cmake --build /work/typing --target release-typing -j4
                """) + """
                files=$(find /usr -name '*testfrontend*' \\( -name '*.so' -o -name 'testfrontend.conf' \\))
                test -n "$files"
                tar -cf /work/typing.tar /work/typing/release-typing $files
                """);
        host.fetch("/work/typing.tar", typing(target));
        rows.add("check\t" + target.id() + "\tbuild\tok");
        rows.add("image\t" + target.id() + "\t" + image);
    }

    /** Builds the model package as RPM in one container of Fedora 44 (2.5). */
    private void buildModelRpms() {
        BuildHost host = newHost(ReleaseTarget.FEDORA44_X86_64, "models-rpm",
                ReleaseTarget.FEDORA44_X86_64.image());
        sendSource(host);
        sendModel(host);
        StringBuilder script = new StringBuilder(rpmTree()).append("dnf install -y -q rpm-build\n");
        String name = line.modelPackage();
        script.append("v=$(sed -n 's/^Version:[[:space:]]*//p' packaging/model/").append(MODEL).append('/')
                .append(name).append(".spec)\n")
                .append("tar -C /work/models/").append(MODEL).append(" -czf /work/rpm/SOURCES/").append(name)
                .append("-$v.tar.gz model.safetensors tokenizer.json\n")
                .append("cp LICENSE-model.txt MODEL_CARD.md /work/rpm/SOURCES/\n")
                .append("rpmbuild -bb --define \"_topdir /work/rpm\" packaging/model/").append(MODEL)
                .append('/').append(name).append(".spec\n");
        host.script(script.toString());
        fetchPackages(host, "cd /work/rpm/RPMS && ls noarch/fcitx5-slm-ime-model-*.rpm", "/work/rpm/RPMS");
        rows.add("check\tpackages\tmodel-rpm\tok");
    }

    /**
     * Builds the packages of 1.5: the engine and the server from one build with the version of the distribution.
     *
     * @param target the target
     * @param host   the container of the target
     */
    private void buildServerDebs(ReleaseTarget target, BuildHost host) {
        ReleaseTarget.Asset jdk = target.arch().equals("arm64") ? JDK_ARM64 : JDK_AMD64;
        host.send(download(JDK_URL, jdk, "jdk"), "/work/jdk.tar.gz");
        String build = """
                export DEBIAN_FRONTEND=noninteractive
                apt-get update -q
                apt-get install -y -q --no-install-recommends build-essential dpkg-dev maven ca-certificates
                cd /work/src
                apt-get build-dep -y -q ./
                mkdir -p /opt/jdk
                tar -xzf /work/jdk.tar.gz -C /opt/jdk --strip-components=1
                export JAVA_HOME=/opt/jdk PATH=/opt/jdk/bin:$PATH PYTORCH_FLAVOR=cpu
                # DJL publishes PyTorch for Linux on aarch64 only as the precxx11 build
                if [ "$(uname -m)" = aarch64 ]; then export PYTORCH_FLAVOR=cpu-precxx11; fi
                mvn -B install
                # DJL downloads the native libraries of PyTorch when the engine is first loaded
                jar=$(ls engine/target/slm-ime-server-*-shaded.jar)
                printf 'ai.djl.engine.Engine.getInstance()\n/exit\n' \
                    | jshell --execution local -J-DOPT_OUT_TRACKING=true --class-path "$jar" -q
                test -n "$(find "$HOME/.djl.ai/pytorch" -name 'libtorch_cpu.so')"
                export DEB_BUILD_OPTIONS=parallel=4 JLINK_JDK=/opt/jdk
                packaging/debian/build-release.sh %s /work/out
                """.formatted(target.suffix());
        host.script(build);
        fetchPackages(host, "cd /work/out && ls fcitx5-slm-ime_*.deb slm-ime-server_*.deb");
    }

    /** Builds the TorchScript model package as deb in one container of Debian 13 amd64 (1.5). */
    private void buildTorchScriptModelDebs() {
        BuildHost host = newHost(ReleaseTarget.DEBIAN13_AMD64, "models-deb", ReleaseTarget.DEBIAN13_AMD64.image());
        sendSource(host);
        sendModel(host);
        StringBuilder script = new StringBuilder("""
                export DEBIAN_FRONTEND=noninteractive
                apt-get update -q
                apt-get install -y -q --no-install-recommends build-essential dpkg-dev debhelper
                cd /work/src
                """);
        script.append("(cd packaging/model/").append(MODEL).append("-torchscript && MODEL_DIR=/work/models/")
                .append(MODEL).append(" dpkg-buildpackage -b -us -uc && mkdir -p /work/out && cp ../*.deb ")
                .append("/work/out/)\n");
        host.script(script.toString());
        fetchPackages(host, "cd /work/out && ls fcitx5-slm-ime-model*_all.deb");
        rows.add("check\tpackages\tmodel-deb\tok");
    }

    /** Deletes every container that was started; one that cannot be deleted is logged and the rest go on. */
    @Override
    public void close() {
        List<BuildHost> all;
        synchronized (hosts) {
            all = new ArrayList<>(hosts);
            hosts.clear();
        }
        for (BuildHost host : all) {
            try {
                host.close();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "could not delete " + host.name(), e);
            }
        }
    }

    /**
     * Returns the commands that install what the Debian build needs.
     *
     * @return a shell script, which ends in the source directory
     */
    private String debBuildDependencies() {
        return """
                export DEBIAN_FRONTEND=noninteractive
                apt-get update -q
                apt-get install -y -q --no-install-recommends build-essential dpkg-dev
                cd /work/src
                apt-get build-dep -y -q ./
                """;
    }

    /**
     * Downloads a file once and checks its SHA-256; a file that is already there with the right checksum is kept.
     *
     * @param url       the address of the directory of the file
     * @param asset     the file name and the expected checksum
     * @param directory the directory below the work directory
     * @return the local file
     * @throws IllegalStateException if the status is not 200 or the checksum differs
     */
    private Path download(String url, ReleaseTarget.Asset asset, String directory) {
        Path file = work.resolve(directory).resolve(asset.name());
        synchronized (asset.name().intern()) {
            if (!Files.exists(file) || !sha256(file).equals(asset.sha256())) {
                try (HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()) {
                    HttpRequest request = HttpRequest.newBuilder(URI.create(url + asset.name())).build();
                    HttpResponse<Path> response = client.send(request, HttpResponse.BodyHandlers.ofFile(file));
                    if (response.statusCode() != 200 || !sha256(file).equals(asset.sha256())) {
                        throw new IllegalStateException("could not download " + asset.name() + ": status "
                                + response.statusCode());
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
        }
        return file;
    }

    /**
     * Fetches the packages that a command lists in {@code /work/out} of the container.
     *
     * @param host the container
     * @param list the command that lists the file names
     */
    private void fetchPackages(BuildHost host, String list) {
        fetchPackages(host, list, "/work/out");
    }

    /**
     * Fetches the packages that a command lists into {@code out/}. The {@code ~} of a file name becomes {@code .}, as
     * GitHub does with asset names.
     *
     * @param host      the container
     * @param list      the command that lists the file names
     * @param directory the directory of the container that the names are relative to
     */
    private void fetchPackages(BuildHost host, String list, String directory) {
        for (String name : host.script(list).lines().filter(l -> l.endsWith(".deb") || l.endsWith(".rpm")).toList()) {
            String base = name.substring(name.lastIndexOf('/') + 1);
            host.fetch(directory + "/" + name, work.resolve("out").resolve(base.replace('~', '.')));
        }
    }

    /**
     * Returns an input file.
     *
     * @param name the name below {@code input/}
     * @return the path
     */
    private Path input(String name) {
        return work.resolve("input").resolve(name);
    }

    /**
     * Sends package files to a container and installs them with one command.
     *
     * @param target    the target
     * @param host      the container
     * @param directory the directory of the container that the files are sent to
     * @param packages  the files
     */
    private void install(ReleaseTarget target, BuildHost host, String directory, List<Path> packages) {
        StringBuilder names = new StringBuilder();
        for (Path file : packages) {
            String remote = directory + "/" + file.getFileName();
            host.send(file, remote);
            names.append(" '").append(remote).append('\'');
        }
        if (target.format() == ReleaseTarget.Format.DEB) {
            host.script("export DEBIAN_FRONTEND=noninteractive\napt-get update -q\napt-get install -y" + names);
        } else {
            host.script("dnf install -y" + names);
        }
    }

    /**
     * Starts a new container for a target; it is deleted by {@link #close()}.
     *
     * @param target  the target
     * @param purpose a word that is part of the container name
     * @param image   the image
     * @return the container: a pod on W206 or a docker container on GB10
     */
    private BuildHost newHost(ReleaseTarget target, String purpose, String image) {
        String name = ("slmime-rel-" + purpose + "-" + target.id() + "-" + run).replace('.', '-').replace('_', '-');
        Path log = work.resolve("log").resolve(name + ".log");
        BuildHost host = target.host() == ReleaseTarget.Host.W206 ? new BuildHost.Pod(name, log)
                : new BuildHost.Docker(GB10_ADDRESS, name, log);
        synchronized (hosts) {
            hosts.add(host);
        }
        host.start(image);
        return host;
    }

    /**
     * Finds the built files in {@code out/} by their names.
     *
     * @param patterns regular expressions that the whole file name has to match
     * @return one file for each pattern, in the order of the patterns
     * @throws IllegalStateException if a pattern matches no file or more than one
     */
    private List<Path> outputs(String... patterns) {
        List<Path> found = new ArrayList<>();
        for (String pattern : patterns) {
            Pattern regex = Pattern.compile(pattern);
            try (Stream<Path> files = Files.list(work.resolve("out"))) {
                List<Path> matches = files.filter(f -> regex.matcher(f.getFileName().toString()).matches()).toList();
                if (matches.size() != 1) {
                    throw new IllegalStateException("expected one file matching " + pattern + " in out/, found "
                            + matches.size());
                }
                found.add(matches.get(0));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return found;
    }

    /**
     * Returns the built files that an installation of a target takes: engine, the server of 1.5 and the
     * model.
     *
     * @param target the target
     * @return the files
     */
    private List<Path> packagesOf(ReleaseTarget target) {
        boolean deb = target.format() == ReleaseTarget.Format.DEB;
        String built = "_.*\\." + Pattern.quote(target.suffix()) + "_" + target.arch() + "\\.deb";
        List<String> patterns = new ArrayList<>(deb
                ? List.of("fcitx5-slm-ime" + built)
                : List.of("fcitx5-slm-ime-[0-9].*\\.rpm"));
        if (line == ReleaseLine.VERSION_1_5) {
            patterns.add("slm-ime-server" + built);
        }
        patterns.add(line.modelPackage() + (deb ? "_.*_all\\.deb" : "-[0-9].*\\.rpm"));
        return outputs(patterns.toArray(new String[0]));
    }

    /**
     * Runs the job of every target of the line at the same time, each in the actor of the target, and reports all
     * failures together.
     *
     * @param step the name of the step, which is part of the report rows
     * @param job  the job
     * @throws IllegalStateException if a job failed, after all jobs ended
     */
    private void parallel(String step, Consumer<ReleaseTarget> job) {
        ActorSystem system = new ActorSystem("release-" + step, 2);
        try {
            Map<ReleaseTarget, ActorRef<Worker>> workers = new TreeMap<>();
            Map<ReleaseTarget, CompletableFuture<String>> results = new TreeMap<>();
            for (ReleaseTarget target : line.targets()) {
                ActorRef<Worker> worker = system.actorOf(target.id(), new Worker(target));
                workers.put(target, worker);
                results.put(target, worker.ask(w -> w.run(job)));
            }
            List<String> failures = results.values().stream().map(CompletableFuture::join)
                    .filter(f -> f != null).toList();
            workers.forEach((target, worker) -> rows.add("time\t" + target.id() + "\t" + step + "\t"
                    + worker.ask(Worker::seconds).join()));
            if (!failures.isEmpty()) {
                throw new IllegalStateException(step + " failed:\n" + String.join("\n", failures));
            }
        } finally {
            system.terminate();
        }
    }

    /**
     * Returns the commands that make the RPM source directory.
     *
     * @return a shell script, which ends in the source directory
     */
    private String rpmTree() {
        return "mkdir -p /work/rpm/SOURCES\ncd /work/src\n";
    }

    /**
     * Sends the weights and the tokenizer of the model to a container.
     *
     * @param host the container
     */
    private void sendModel(BuildHost host) {
        for (String file : List.of(line.modelFile(), "tokenizer.json")) {
            host.send(input(MODEL + "/" + file), "/work/models/" + MODEL + "/" + file);
        }
    }

    /**
     * Sends the source of the tag to a container and unpacks it; for 1.5 and for a model update also the packaging
     * files of {@code HEAD}.
     *
     * @param host the container
     */
    private void sendSource(BuildHost host) {
        host.send(work.resolve("source.tar"), "/work/source.tar");
        host.script("tar -xf /work/source.tar -C /work\n");
        if (line == ReleaseLine.VERSION_1_5 || modelOnly) {
            host.send(work.resolve("tools.tar"), "/work/tools.tar");
            // the model packaging of HEAD replaces the one of the source, not only its files of the same name
            host.script((modelOnly ? "rm -rf /work/src/packaging/model\n" : "")
                    + "tar -xf /work/tools.tar -C /work/src\n");
        }
    }

    /**
     * Takes the source of the tag and checks that the tag and the package files name one version. It also empties
     * {@code out/}, deletes the old report and checks the SHA-256 of the inputs.
     *
     * @throws IllegalStateException if a check fails
     */
    public void step1() {
        boolean server = line == ReleaseLine.VERSION_1_5;
        String source = modelOnly ? line.modelUpdateSource() : tag;
        String version = checkVersions(tag, git("show", source + ":debian/changelog"),
                server ? null : git("show", source + ":packaging/fedora/fcitx5-slm-ime.spec"));
        checkKnownChecksums(line);
        inputNames(line).forEach(this::requireInput);
        git("archive", "--prefix=src/", "-o", work.resolve("source.tar").toString(), source);
        if (server) {
            checkSwitchPackages(input("version2.5"));
        }
        if (server || modelOnly) {
            List<String> tools = new ArrayList<>(List.of("archive", "-o", work.resolve("tools.tar").toString(),
                    "HEAD", "packaging/model"));
            if (server) {
                tools.addAll(List.of("packaging/debian/build-release.sh", "engine/src/test/cpp/release-typing.cpp"));
            }
            if (modelOnly) {
                // the RPM of the model carries these two files of the repository root
                tools.addAll(List.of("MODEL_CARD.md", "LICENSE-model.txt"));
            }
            git(tools.toArray(new String[0]));
            rows.add("packaging\t" + git("rev-parse", "HEAD").strip());
        }
        if (modelOnly) {
            rows.add("mode\tmodel\t" + source + "\t" + git("rev-list", "-n1", source).strip());
        }
        try {
            Files.deleteIfExists(work.resolve(REPORT));
            try (Stream<Path> old = Files.list(work.resolve("out"))) {
                for (Path file : old.toList()) {
                    Files.delete(file);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        rows.add("tag\t" + tag + "\t" + git("rev-list", "-n1", tag).strip() + "\t" + version);
    }

    /**
     * Builds the engine and runs its tests in a new container of every target.
     *
     * @throws IllegalStateException if a target failed
     */
    public void step2() {
        parallel("step2", target -> step2(target, target.image()));
    }

    /**
     * Builds the engine for one target in a container of an image; stops if the image is not the environment of the
     * target.
     *
     * @param target the target
     * @param image  the image
     * @throws IllegalStateException if the container is not the environment of the target
     */
    public void step2(ReleaseTarget target, String image) {
        buildEngine(target, image);
    }

    /**
     * Builds the model package: for 2.5 once as deb and once as RPM, for 1.5 as deb.
     *
     * @throws IllegalStateException if an input is missing or a build failed
     */
    public void step3() {
        inputNames(line).forEach(this::requireInput);
        if (line == ReleaseLine.VERSION_1_5) {
            buildTorchScriptModelDebs();
            return;
        }
        CompletableFuture<Void> debs = CompletableFuture.runAsync(this::buildModelDebs);
        CompletableFuture<Void> rpms = CompletableFuture.runAsync(this::buildModelRpms);
        CompletableFuture.allOf(debs, rpms).join();
    }

    /**
     * Installs the built files in a new container of every target, starts fcitx5 and types.
     *
     * @throws IllegalStateException if a target failed
     */
    public void step4() {
        parallel("step4", target -> step4(target, packagesOf(target)));
    }

    /**
     * Installs the given package files in a new container of a target and types; the container is kept for step 5.
     *
     * @param target   the target
     * @param packages the package files
     * @throws IllegalStateException if the container is not the environment of the target or the typing fails
     */
    public void step4(ReleaseTarget target, List<Path> packages) {
        BuildHost host = newHost(target, "install", target.image());
        target.checkEnvironment(host.script("cat /etc/os-release"), host.script("uname -m"));
        install(target, host, "/work/new", packages);
        rows.add("check\t" + target.id() + "\tinstall\tok");
        host.send(typing(target), "/work/typing.tar");
        // The config of the test frontend is in the testing directory of fcitx5, which fcitx5 does not search.
        host.script("tar -xf /work/typing.tar -C /\n"
                + "cp /usr/share/fcitx5/testing/addon/testfrontend.conf /usr/share/fcitx5/addon/\n");
        type(host, line);
        rows.add("check\t" + target.id() + "\ttyping\tok");
        installed.put(target, host);
    }

    /**
     * In the containers of step 4: upgrades from the previous release.
     *
     * @throws IllegalStateException if a target failed or has no container
     */
    public void step5() {
        parallel("step5", this::upgrade);
    }

    /**
     * Writes {@code SHA256SUMS} and {@code release-report.tsv}.
     *
     * @throws java.io.UncheckedIOException if a file cannot be written
     */
    public void step6() {
        try (Stream<Path> files = Files.list(work.resolve("out"))) {
            StringBuilder sums = new StringBuilder();
            for (Path file : files.filter(f -> !f.getFileName().toString().equals("SHA256SUMS")).sorted().toList()) {
                String sum = sha256(file);
                sums.append(sum).append("  ").append(file.getFileName()).append('\n');
                rows.add("file\t" + file.getFileName() + "\t" + sum + "\t" + Files.size(file));
            }
            Files.writeString(work.resolve("out").resolve("SHA256SUMS"), sums, StandardCharsets.UTF_8);
            synchronized (rows) {
                Files.write(work.resolve(REPORT), rows, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Runs {@code git} in the repository.
     *
     * @param arguments the arguments after {@code -C repo}
     * @return the standard output
     * @throws IllegalStateException if git exits with a status other than 0
     */
    private String git(String... arguments) {
        List<String> command = new ArrayList<>(List.of("git", "-C", repo.toString()));
        command.addAll(List.of(arguments));
        try {
            Path errors = Files.createTempFile("release-git-", ".err");
            Process process = new ProcessBuilder(command).redirectError(errors.toFile()).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int status = process.waitFor();
            String error = Files.readString(errors);
            Files.delete(errors);
            if (status != 0) {
                throw new IllegalStateException("git " + String.join(" ", arguments) + " failed: " + error);
            }
            return output;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * Checks that an input exists and has the known SHA-256.
     *
     * @param name the name below {@code input/}
     * @throws IllegalStateException if it does not
     */
    private void requireInput(String name) {
        if (!Files.isRegularFile(input(name)) || !sha256(input(name)).equals(INPUT_SHA256.get(name))) {
            throw new IllegalStateException("input/" + name + " is missing or its sha256 is not "
                    + INPUT_SHA256.get(name));
        }
    }

    /**
     * Types {@link #READING} in a container and checks the model that was used. The engine of 1.5 asks the conversion
     * server, which is started for the typing and stopped after it. The wait for the server is at most 180 s and the
     * typing is stopped after 120 s; both are chosen by hand and no measurement is recorded.
     *
     * @param host          the container
     * @param installedLine the line of the installed engine
     * @throws IllegalStateException if the installed model is another one or the commit is not
     *                               {@link #EXPECTED_COMMIT}
     */
    private void type(BuildHost host, ReleaseLine installedLine) {
        String server = installedLine != ReleaseLine.VERSION_1_5 ? "" : """
                slm-ime-server > /work/server.log 2>&1 &
                server=$!
                trap 'kill $server 2> /dev/null; wait $server || true' EXIT
                for i in $(seq 180); do
                    (exec 3<> /dev/tcp/127.0.0.1/8190) 2> /dev/null && break
                    kill -0 $server || { cat /work/server.log >&2; exit 1; }
                    sleep 1
                done
                """;
        String output = host.script("""
                echo "model $(sha256sum /usr/share/slm-ime/model/%s | cut -c1-64)"
                export LANG=C.UTF-8 HOME=$(mktemp -d)
                %stimeout 120 /work/typing/release-typing %s
                """.formatted(installedLine.modelFile(), server, READING));
        String sum = INPUT_SHA256.get(MODEL + "/" + installedLine.modelFile());
        if (output.lines().noneMatch(("model " + sum)::equals)) {
            throw new IllegalStateException("the installed model is not " + MODEL + ":\n" + output);
        }
        if (output.lines().noneMatch(("committed: " + EXPECTED_COMMIT)::equals)) {
            throw new IllegalStateException("typing " + READING + " did not commit " + EXPECTED_COMMIT + ":\n"
                    + output);
        }
    }

    /**
     * Returns the tar with the typing program of a target.
     *
     * @param target the target
     * @return the file below {@code typing/}
     */
    private Path typing(ReleaseTarget target) {
        return work.resolve("typing").resolve(target.id() + ".tar");
    }

    /**
     * Checks the move from 1.5 to 2.5: the engine of 2.5 takes the server out and its model package takes the one of
     * 1.5 out.
     *
     * @param target the target
     * @param host   the container, with 1.5 installed
     */
    private void switchToVersion25(ReleaseTarget target, BuildHost host) {
        install(target, host, "/work/version2.5", checkSwitchPackages(input("version2.5")));
        host.script("""
                for package in slm-ime-server fcitx5-slm-ime-model-torchscript; do
                    # "! command" does not stop a script under "set -e", so the failure is made explicit
                    if dpkg-query -W -f='${Status}' $package 2> /dev/null | grep -q 'ok installed'; then
                        echo "$package is still installed" >&2
                        exit 1
                    fi
                done
                """);
        type(host, ReleaseLine.VERSION_2_5);
        rows.add("check\t" + target.id() + "\t" + ReleaseLine.SWITCH_CHECK + "\tok");
    }

    /**
     * Upgrades the container of a target from the previous release to the built files; for a model update, from the
     * model {@code 1-1} of the same release.
     *
     * @param target the target
     * @throws IllegalStateException if step 4 left no container for the target or a check fails
     */
    private void upgrade(ReleaseTarget target) {
        BuildHost host = installed.get(target);
        if (host == null) {
            throw new IllegalStateException("step4 has no container for " + target.id());
        }
        List<Path> previous = new ArrayList<>((modelOnly ? line.modelUpdatePrevious(target) : line.previous(target))
                .stream().map(asset -> download(modelOnly ? ReleaseLine.releaseUrl(tag) : line.previousUrl(), asset,
                        "previous"))
                .toList());
        if (modelOnly && line == ReleaseLine.VERSION_1_5) {
            // 1.5 has no published engine: the built engine and server are installed with the model 1-1
            List<Path> built = packagesOf(target);
            previous.addAll(0, built.subList(0, built.size() - 1));
        }
        boolean deb = target.format() == ReleaseTarget.Format.DEB;
        String purge = line == ReleaseLine.VERSION_1_5 ? "'fcitx5-slm-ime*' 'slm-ime-*'" : "'fcitx5-slm-ime*'";
        host.script(deb
                ? "DEBIAN_FRONTEND=noninteractive apt-get purge -y " + purge + "\n"
                : "dnf remove -y " + purge + "\n");
        install(target, host, "/work/previous", previous);
        install(target, host, "/work/new", packagesOf(target));
        host.script(deb
                ? "! dpkg-query -W -f='${Status}' slm-ime-model 2>/dev/null | grep -q 'ok installed'\n"
                : "! rpm -q slm-ime-model\n");
        // 2.5.0 had a table of words in a package of its own; it is not distributed any more
        host.script("test ! -e /usr/share/slm-ime/hard_words.tsv\n");
        type(host, line);
        rows.add("check\t" + target.id() + "\tupgrade\tok");

        if (line == ReleaseLine.VERSION_1_5 && target == ReleaseLine.SWITCH_TARGET) {
            switchToVersion25(target, host);
        }
    }
}
