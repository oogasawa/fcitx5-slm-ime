package com.github.oogasawa.slmime.dataprocessing.plan.figures;

import com.github.oogasawa.slmime.dataprocessing.plan.release.BuildHost;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Draws the accuracy figures from the metrics tables of the benchmark tests, in one run.
 *
 * <pre>
 * FiguresMain CONFIG PROJECTS_DIR WORK_DIR
 * </pre>
 *
 * <p>CONFIG names the systems and their tables ({@code accuracy-figures.tsv}). PROJECTS_DIR holds the git
 * repositories of the chart programs, which are taken at their last commit. The steps are: read the tables, write
 * {@code metrics-official.tsv} (Japanese Wikipedia only) and {@code metrics-internal.tsv} (with FineWeb-2) into
 * {@code WORK_DIR/out}, build and test the chart programs in a new pod of W206, draw, take the pictures into
 * {@code WORK_DIR/out} and delete the pod. It stops at the first failure.
 */
public final class FiguresMain {

    private static final Logger LOG = Logger.getLogger(FiguresMain.class.getName());

    /* in the order of their dependencies */
    private static final List<String> PROJECTS = List.of("openusd-javacpp", "usd-chart-vocabulary",
            "usd-slide-editor");

    private static final List<String> PICTURES = List.of("figure1_bands.png", "figure1_bands.svg",
            "figure2_systems.png", "figure2_systems.svg");

    private static final String OPENUSD = "openusd-26.08";

    private static final String ENVIRONMENT = """
            export JAVA_HOME=/opt/jdk PATH=/opt/jdk/bin:/opt/apache-maven-3.9.11/bin:$PATH
            export PXR_PLUGINPATH_NAME=/root/.local/%s/lib/usd
            """.formatted(OPENUSD);

    private FiguresMain() {
    }

    private static void build(BuildHost pod, Path projects, Path work) throws IOException, InterruptedException {
        Path tar = work.resolve("transfer.tar");
        try {
            for (String project : PROJECTS) {
                Path directory = projects.resolve(project);
                /* the pictures must be repeatable from a commit */
                local(List.of("git", "-C", directory.toString(), "diff", "--quiet", "HEAD"), null);
                local(List.of("git", "-C", directory.toString(), "archive", "HEAD"), tar);
                pod.send(tar, "/build/" + project + ".tar");
            }
            local(List.of("tar", "-C", Path.of(System.getProperty("user.home"), ".local").toString(), "-c", OPENUSD),
                    tar);
            pod.send(tar, "/build/openusd.tar");
            local(List.of("tar", "-C", System.getProperty("java.home"), "-c", "."), tar);
            pod.send(tar, "/build/jdk.tar");
        } finally {
            Files.deleteIfExists(tar);
        }
        pod.script("""
                export DEBIAN_FRONTEND=noninteractive
                apt-get update -qq
                apt-get install -y -qq curl g++ make fontconfig fonts-dejavu-core libfreetype6 > /dev/null
                mkdir -p /opt/jdk /root/.local
                tar -C /opt/jdk -xf /build/jdk.tar
                tar -C /root/.local -xf /build/openusd.tar
                curl -fsSL https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.9.11/\
                apache-maven-3.9.11-bin.tar.gz | tar -C /opt -xz
                """);
        for (String project : PROJECTS) {
            pod.script(ENVIRONMENT + """
                    mkdir -p /build/%1$s
                    tar -C /build/%1$s -xf /build/%1$s.tar
                    cd /build/%1$s
                    mvn -B -q install -Dgpg.skip=true %2$s
                    """.formatted(project, project.equals("usd-slide-editor") ? "-pl chart-render-cli -am" : ""));
        }
    }

    private static void draw(BuildHost pod, Path out, String set) throws IOException {
        pod.send(out.resolve("metrics-" + set + ".tsv"), "/build/in/metrics-" + set + ".tsv");
        String log = pod.script(ENVIRONMENT + """
                java -Djava.awt.headless=true --enable-native-access=ALL-UNNAMED \
                    -jar $(ls /build/usd-slide-editor/chart-render-cli/target/chart-render-cli-*.jar | grep -v original) \
                    /build/in/metrics-%1$s.tsv /build/out "" %1$s_
                """.formatted(set));
        /* the chart program reports these and goes on */
        if (log.contains("MISMATCH") || log.contains("bar not found") || !log.contains("from points")) {
            throw new IllegalStateException(set + ": the bars do not agree with the table:\n" + log);
        }
        /* the pictures are checked before they are put in "out" */
        Path staging = Files.createTempDirectory(out.getParent(), "pictures-");
        try {
            for (String picture : PICTURES) {
                pod.fetch("/build/out/" + set + "_" + picture, staging.resolve(set + "_" + picture));
            }
            if (set.equals("official")) {
                for (String picture : PICTURES) {
                    if (picture.endsWith(".svg")) {
                        FigureTable.checkOfficialPicture(set + "_" + picture,
                                Files.readString(staging.resolve(set + "_" + picture)));
                    }
                }
            }
            for (String picture : PICTURES) {
                Files.move(staging.resolve(set + "_" + picture), out.resolve(set + "_" + picture),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try (Stream<Path> left = Files.list(staging)) {
                for (Path file : left.toList()) {
                    Files.delete(file);
                }
            }
            Files.delete(staging);
        }
    }

    /* Runs a command of this machine; the output goes to "target", or to this program's when it is null. */
    private static void local(List<String> command, Path target) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command).inheritIO();
        if (target != null) {
            builder.redirectOutput(target.toFile());
        }
        int status = builder.start().waitFor();
        if (status != 0) {
            throw new IllegalStateException("exit status " + status + ": " + String.join(" ", command));
        }
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        if (args.length != 3) {
            LOG.severe("usage: FiguresMain CONFIG PROJECTS_DIR WORK_DIR");
            System.exit(2);
        }
        run(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]).toAbsolutePath());
    }

    private static void run(Path config, Path projects, Path work) throws IOException, InterruptedException {
        Path out = Files.createDirectories(work.resolve("out"));
        writeTables(FigureTable.sources(Files.readAllLines(config)), work, out);
        String name = "slmime-figures-" + Long.toString(System.currentTimeMillis() / 1000, 36);
        try (BuildHost pod = new BuildHost.Pod(name, work.resolve("figures.log"))) {
            pod.start("ubuntu:24.04");
            build(pod, projects, work);
            draw(pod, out, "official");
            draw(pod, out, "internal");
        }
        LOG.info(() -> "the figures are in " + out);
    }

    private static void writeTables(List<FigureTable.Source> sources, Path work, Path out)
            throws IOException, InterruptedException {
        Map<String, List<String>> tables = new LinkedHashMap<>();
        for (FigureTable.Source source : sources) {
            if (!tables.containsKey(source.table())) {
                String[] place = source.table().split(":", 2);
                Path copy = work.resolve("table-" + tables.size() + ".tsv");
                local(List.of("ssh", "-o", "BatchMode=yes", place[0], "cat '" + place[1] + "'"), copy);
                tables.put(source.table(), new ArrayList<>(Files.readAllLines(copy)));
            }
        }
        List<String> official = FigureTable.merge(sources, tables, List.of(FigureTable.WIKIPEDIA));
        FigureTable.checkOfficialTable(official);
        Files.write(out.resolve("metrics-official.tsv"), official);
        Files.write(out.resolve("metrics-internal.tsv"),
                FigureTable.merge(sources, tables, FigureTable.BENCHMARKS));
    }
}
