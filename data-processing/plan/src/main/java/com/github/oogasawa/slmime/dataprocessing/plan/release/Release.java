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
 * {@link ReleaseTarget}, {@link #step3()} builds the model and data packages, {@link #step4()} installs the built
 * files in new containers and types, {@link #step5()} upgrades from the previous release and swaps the models, and
 * {@link #step6()} writes the report that the {@code publish} command reads.
 *
 * <p>The work directory holds {@code input/} (given: {@code hard_words.tsv} and
 * {@code <model>/{model.safetensors,tokenizer.json}}), {@code out/} (the files to publish) and {@code log/}.
 */
public class Release implements AutoCloseable {

    /** A job of one target, run by the actor of the target. */
    private static final class Worker {

        private final ReleaseTarget target;

        Worker(ReleaseTarget target) {
            this.target = target;
        }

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

        private long seconds;

        long seconds() {
            return seconds;
        }
    }

    static final String EXPECTED_COMMIT = "今日はいい天気です";

    static final String READING = "kyouhaiitenkidesu";

    static final String REPORT = "release-report.tsv";

    private static final String GB10_ADDRESS = "192.168.5.18";

    private static final Logger LOG = Logger.getLogger(Release.class.getName());

    private static final String PREVIOUS_URL = "https://github.com/oogasawa/fcitx5-slm-ime/releases/download/v2.1.0/";

    private static final List<String> MODELS = List.of("standard", "extended");

    private static final Map<String, String> INPUT_SHA256 = Map.of(
            "hard_words.tsv", "2c73976e1fab76b4e953a8ecce43aa1cdf49d91d3fcd9aa55af369d685e58e44",
            "standard/model.safetensors", "a7ad35c0e6ccb9757cddeb8f21bfd1b050929f2e1c111a345c60f864cf822c6f",
            "standard/tokenizer.json", "38456e4c648264aad9e9aa26794dfc2273bb877efe9f38a5771f44e1c62b6981",
            "extended/model.safetensors", "f989bd2c6e85b3ae2a40234b07275b9f27f2f3654c6416950cd5445a5a245cae",
            "extended/tokenizer.json", "d86e3b3786b9732245f582fd67f3d54757751ae94865f7155f6da5729ee6cfaa");

    private final Path repo;

    private final String tag;

    private final Path work;

    private final String run = Long.toString(System.currentTimeMillis() / 1000, 36);

    private final Map<ReleaseTarget, BuildHost> installed = new ConcurrentHashMap<>();

    private final List<BuildHost> hosts = new ArrayList<>();

    private final List<String> rows = java.util.Collections.synchronizedList(new ArrayList<>());

    public Release(Path repo, String tag, Path work) {
        this.repo = repo.toAbsolutePath();
        this.tag = tag;
        this.work = work.toAbsolutePath();
        try {
            Files.createDirectories(this.work.resolve("out"));
            Files.createDirectories(this.work.resolve("log"));
            Files.createDirectories(this.work.resolve("typing"));
            Files.createDirectories(this.work.resolve("previous"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Checks that the tag, the Debian changelog and the Fedora spec name one version.
     *
     * @return the version as the packages write it ({@code -} of the tag is {@code ~})
     * @throws IllegalStateException if they differ
     */
    static String checkVersions(String tag, String changelog, String spec) {
        if (!tag.startsWith("v")) {
            throw new IllegalStateException("version mismatch: the tag '" + tag + "' does not start with v");
        }
        String version = tag.substring(1).replace('-', '~');
        Matcher deb = Pattern.compile("\\A\\S+ \\((\\S+)-[^-\\s]+\\)").matcher(changelog);
        Matcher rpm = Pattern.compile("(?m)^Version:\\s*(\\S+)").matcher(spec);
        String debVersion = deb.find() ? deb.group(1) : "(none)";
        String rpmVersion = rpm.find() ? rpm.group(1) : "(none)";
        if (!version.equals(debVersion) || !version.equals(rpmVersion)) {
            throw new IllegalStateException("version mismatch: tag " + tag + " means " + version
                    + ", debian/changelog has " + debVersion + ", the Fedora spec has " + rpmVersion);
        }
        return version;
    }

    /** The package name of a model: the standard one has no word added. */
    private static String modelPackage(String model) {
        return model.equals("standard") ? "fcitx5-slm-ime-model" : "fcitx5-slm-ime-model-" + model;
    }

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

    private void buildDataAndModelDebs() {
        BuildHost host = newHost(ReleaseTarget.DEBIAN13_AMD64, "models-deb", ReleaseTarget.DEBIAN13_AMD64.image());
        sendSource(host);
        host.send(input("hard_words.tsv"), "/work/data/hard_words.tsv");
        sendModels(host);
        StringBuilder script = new StringBuilder(debBuildDependencies());
        script.append("DEB_BUILD_OPTIONS=parallel=4 packaging/debian/build-release.sh '' /work/data /work/out\n");
        for (String model : MODELS) {
            script.append("(cd packaging/model/").append(model).append(" && MODEL_DIR=/work/models/").append(model)
                    .append(" dpkg-buildpackage -b -us -uc && cp ../*.deb /work/out/)\n");
        }
        host.script(script.toString());
        fetchPackages(host, "cd /work/out && ls fcitx5-slm-ime-data_*_all.deb fcitx5-slm-ime-model*_all.deb");
        rows.add("check\tpackages\tmodel-deb\tok");
    }

    private void buildEngine(ReleaseTarget target, String image) {
        BuildHost host = newHost(target, "build", image);
        target.checkEnvironment(host.script("cat /etc/os-release"), host.script("uname -m"));
        sendSource(host);
        host.send(input("hard_words.tsv"), "/work/data/hard_words.tsv");
        if (target.format() == ReleaseTarget.Format.DEB) {
            host.script(debBuildDependencies()
                    + "DEB_BUILD_OPTIONS=parallel=4 packaging/debian/build-release.sh " + target.suffix()
                    + " /work/data /work/out\n");
            fetchPackages(host, "cd /work/out && ls fcitx5-slm-ime_*.deb");
        } else {
            host.script(rpmTree() + """
                    dnf install -y -q rpm-build
                    dnf builddep -y -q packaging/fedora/fcitx5-slm-ime.spec
                    version=$(sed -n 's/^Version:[[:space:]]*//p' packaging/fedora/fcitx5-slm-ime.spec)
                    cp -a /work/src /work/fcitx5-slm-ime-$version
                    tar -C /work -czf /work/rpm/SOURCES/fcitx5-slm-ime-$version.tar.gz fcitx5-slm-ime-$version
                    tar -C /work/data -czf /work/rpm/SOURCES/fcitx5-slm-ime-data-$version.tar.gz hard_words.tsv
                    rpmbuild -bb --define "_topdir /work/rpm" --define "_smp_build_ncpus 4" \
                        packaging/fedora/fcitx5-slm-ime.spec
                    """);
            fetchPackages(host, "cd /work/rpm/RPMS && ls x86_64/fcitx5-slm-ime-[0-9]*.rpm "
                    + "noarch/fcitx5-slm-ime-data-*.rpm", "/work/rpm/RPMS");
        }
        /* the typing program and the test frontend of fcitx5 it loads; neither goes into a package */
        host.script("""
                cd /work/src
                cmake -S engine -B /work/typing -DCMAKE_BUILD_TYPE=Release > /dev/null
                cmake --build /work/typing --target release-typing -j4
                files=$(find /usr -name '*testfrontend*' \\( -name '*.so' -o -name 'testfrontend.conf' \\))
                test -n "$files"
                tar -cf /work/typing.tar /work/typing/release-typing $files
                """);
        host.fetch("/work/typing.tar", typing(target));
        rows.add("check\t" + target.id() + "\tbuild\tok");
        rows.add("image\t" + target.id() + "\t" + image);
    }

    private void buildModelRpms() {
        BuildHost host = newHost(ReleaseTarget.FEDORA44_X86_64, "models-rpm",
                ReleaseTarget.FEDORA44_X86_64.image());
        sendSource(host);
        sendModels(host);
        StringBuilder script = new StringBuilder(rpmTree()).append("dnf install -y -q rpm-build\n");
        for (String model : MODELS) {
            String name = modelPackage(model);
            script.append("v=$(sed -n 's/^Version:[[:space:]]*//p' packaging/model/").append(model).append('/')
                    .append(name).append(".spec)\n")
                    .append("tar -C /work/models/").append(model).append(" -czf /work/rpm/SOURCES/").append(name)
                    .append("-$v.tar.gz model.safetensors tokenizer.json\n")
                    .append("cp LICENSE-model.txt MODEL_CARD.md /work/rpm/SOURCES/\n")
                    .append("rpmbuild -bb --define \"_topdir /work/rpm\" packaging/model/").append(model)
                    .append('/').append(name).append(".spec\n");
        }
        host.script(script.toString());
        fetchPackages(host, "cd /work/rpm/RPMS && ls noarch/fcitx5-slm-ime-model-*.rpm", "/work/rpm/RPMS");
        rows.add("check\tpackages\tmodel-rpm\tok");
    }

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

    private String debBuildDependencies() {
        return """
                export DEBIAN_FRONTEND=noninteractive
                apt-get update -q
                apt-get install -y -q --no-install-recommends build-essential dpkg-dev
                cd /work/src
                apt-get build-dep -y -q ./
                """;
    }

    private Path download(ReleaseTarget.Asset asset) {
        Path file = work.resolve("previous").resolve(asset.name());
        synchronized (asset.name().intern()) {
            if (!Files.exists(file) || !sha256(file).equals(asset.sha256())) {
                try (HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()) {
                    HttpRequest request = HttpRequest.newBuilder(URI.create(PREVIOUS_URL + asset.name())).build();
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

    private void fetchPackages(BuildHost host, String list) {
        fetchPackages(host, list, "/work/out");
    }

    /* "~" becomes "." in the file name, as GitHub does with asset names */
    private void fetchPackages(BuildHost host, String list, String directory) {
        for (String name : host.script(list).lines().filter(l -> l.endsWith(".deb") || l.endsWith(".rpm")).toList()) {
            String base = name.substring(name.lastIndexOf('/') + 1);
            host.fetch(directory + "/" + name, work.resolve("out").resolve(base.replace('~', '.')));
        }
    }

    private Path input(String name) {
        return work.resolve("input").resolve(name);
    }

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

    /* runs the job of every target at the same time, each in the actor of the target, and reports all failures */
    private void parallel(String step, Consumer<ReleaseTarget> job) {
        ActorSystem system = new ActorSystem("release-" + step, 2);
        try {
            Map<ReleaseTarget, ActorRef<Worker>> workers = new TreeMap<>();
            Map<ReleaseTarget, CompletableFuture<String>> results = new TreeMap<>();
            for (ReleaseTarget target : ReleaseTarget.values()) {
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

    private String rpmTree() {
        return "mkdir -p /work/rpm/SOURCES\ncd /work/src\n";
    }

    private void sendModels(BuildHost host) {
        for (String model : MODELS) {
            for (String file : List.of("model.safetensors", "tokenizer.json")) {
                host.send(input(model + "/" + file), "/work/models/" + model + "/" + file);
            }
        }
    }

    private void sendSource(BuildHost host) {
        host.send(work.resolve("source.tar"), "/work/source.tar");
        host.script("tar -xf /work/source.tar -C /work\n");
    }

    /** Takes the source of the tag and checks that the tag and the package files name one version. */
    public void step1() {
        String version = checkVersions(tag, git("show", tag + ":debian/changelog"),
                git("show", tag + ":packaging/fedora/fcitx5-slm-ime.spec"));
        git("archive", "--prefix=src/", "-o", work.resolve("source.tar").toString(), tag);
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

    /** Builds the engine and runs its tests in a new container of every target. */
    public void step2() {
        requireInput("hard_words.tsv");
        parallel("step2", target -> step2(target, target.image()));
    }

    /**
     * Builds the engine for one target in a container of an image; stops if the image is not the environment of the
     * target.
     */
    public void step2(ReleaseTarget target, String image) {
        buildEngine(target, image);
    }

    /** Builds the two model packages and the data package, once as deb and once as RPM. */
    public void step3() {
        INPUT_SHA256.keySet().forEach(this::requireInput);
        CompletableFuture<Void> debs = CompletableFuture.runAsync(this::buildDataAndModelDebs);
        CompletableFuture<Void> rpms = CompletableFuture.runAsync(this::buildModelRpms);
        CompletableFuture.allOf(debs, rpms).join();
    }

    /** Installs the built files in a new container of every target, starts fcitx5 and types. */
    public void step4() {
        parallel("step4", target -> {
            boolean deb = target.format() == ReleaseTarget.Format.DEB;
            List<Path> packages = deb
                    ? outputs("fcitx5-slm-ime_.*\\." + Pattern.quote(target.suffix()) + "_"
                            + (target.id().endsWith("arm64") ? "arm64" : "amd64") + "\\.deb",
                            "fcitx5-slm-ime-data_.*_all\\.deb", "fcitx5-slm-ime-model_.*_all\\.deb")
                    : outputs("fcitx5-slm-ime-[0-9].*\\.rpm", "fcitx5-slm-ime-data-.*\\.rpm",
                            "fcitx5-slm-ime-model-[0-9].*\\.rpm");
            step4(target, packages);
        });
    }

    /** Installs the given package files in a new container of a target and types. */
    public void step4(ReleaseTarget target, List<Path> packages) {
        BuildHost host = newHost(target, "install", target.image());
        target.checkEnvironment(host.script("cat /etc/os-release"), host.script("uname -m"));
        install(target, host, "/work/new", packages);
        rows.add("check\t" + target.id() + "\tinstall\tok");
        host.send(typing(target), "/work/typing.tar");
        /* the config of the test frontend is in the testing directory of fcitx5, which fcitx5 does not search */
        host.script("tar -xf /work/typing.tar -C /\n"
                + "cp /usr/share/fcitx5/testing/addon/testfrontend.conf /usr/share/fcitx5/addon/\n");
        type(host, "standard");
        rows.add("check\t" + target.id() + "\ttyping\tok");
        installed.put(target, host);
    }

    /** In the containers of step 4: upgrades from the previous release and swaps the two models. */
    public void step5() {
        parallel("step5", this::upgradeAndSwap);
    }

    /** Writes {@code SHA256SUMS} and {@code release-report.tsv}. */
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

    private void requireInput(String name) {
        if (!Files.isRegularFile(input(name)) || !sha256(input(name)).equals(INPUT_SHA256.get(name))) {
            throw new IllegalStateException("input/" + name + " is missing or its sha256 is not "
                    + INPUT_SHA256.get(name));
        }
    }

    private void type(BuildHost host, String model) {
        String output = host.script("""
                echo "model $(sha256sum /usr/share/slm-ime/model/model.safetensors | cut -c1-64)"
                export LANG=C.UTF-8 HOME=$(mktemp -d)
                timeout 120 /work/typing/release-typing %s
                """.formatted(READING));
        String sum = INPUT_SHA256.get(model + "/model.safetensors");
        if (output.lines().noneMatch(("model " + sum)::equals)) {
            throw new IllegalStateException("the installed model is not " + model + ":\n" + output);
        }
        if (output.lines().noneMatch(("committed: " + EXPECTED_COMMIT)::equals)) {
            throw new IllegalStateException("typing " + READING + " did not commit " + EXPECTED_COMMIT + ":\n"
                    + output);
        }
    }

    private Path typing(ReleaseTarget target) {
        return work.resolve("typing").resolve(target.id() + ".tar");
    }

    private void upgradeAndSwap(ReleaseTarget target) {
        BuildHost host = installed.get(target);
        if (host == null) {
            throw new IllegalStateException("step4 has no container for " + target.id());
        }
        Path engine = download(target.previousEngine());
        Path model = download(target.previousModel());
        boolean deb = target.format() == ReleaseTarget.Format.DEB;
        host.script(deb
                ? "DEBIAN_FRONTEND=noninteractive apt-get purge -y 'fcitx5-slm-ime*'\n"
                : "dnf remove -y 'fcitx5-slm-ime*'\n");
        install(target, host, "/work/previous", List.of(engine, model));
        List<Path> current = outputs(deb
                ? new String[] {"fcitx5-slm-ime_.*\\." + Pattern.quote(target.suffix()) + "_"
                        + (target.id().endsWith("arm64") ? "arm64" : "amd64") + "\\.deb",
                        "fcitx5-slm-ime-data_.*_all\\.deb", "fcitx5-slm-ime-model_.*_all\\.deb",
                        "fcitx5-slm-ime-model-extended_.*_all\\.deb"}
                : new String[] {"fcitx5-slm-ime-[0-9].*\\.rpm", "fcitx5-slm-ime-data-.*\\.rpm",
                        "fcitx5-slm-ime-model-[0-9].*\\.rpm",
                        "fcitx5-slm-ime-model-extended-.*\\.rpm"});
        install(target, host, "/work/new", current.subList(0, 3));
        host.script(deb
                ? "! dpkg-query -W -f='${Status}' slm-ime-model 2>/dev/null | grep -q 'ok installed'\n"
                : "! rpm -q slm-ime-model\n");
        type(host, "standard");
        rows.add("check\t" + target.id() + "\tupgrade\tok");

        String standard = "/work/new/" + current.get(2).getFileName();
        String extended = "/work/new/" + current.get(3).getFileName();
        host.send(current.get(3), extended);
        host.script(deb ? "dpkg -i '" + extended + "'\n"
                : "dnf swap -y fcitx5-slm-ime-model '" + extended + "'\n");
        type(host, "extended");
        host.script(deb ? "DEBIAN_FRONTEND=noninteractive apt-get install -y '" + standard + "'\n"
                : "dnf swap -y fcitx5-slm-ime-model-extended '" + standard + "'\n");
        type(host, "standard");
        rows.add("check\t" + target.id() + "\tswap\tok");
    }
}
