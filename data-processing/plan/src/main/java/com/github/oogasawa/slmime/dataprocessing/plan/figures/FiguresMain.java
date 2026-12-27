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
 * {@code metrics-official.tsv} (Japanese Wikipedia only), {@code metrics-fineweb2.tsv} (FineWeb-2 only) and
 * {@code metrics-internal.tsv} (both) into {@code WORK_DIR/out}, build and test the chart programs in a new pod of
 * W206, draw, take the pictures into {@code WORK_DIR/out} and delete the pod. It stops at the first failure.
 *
 * <p>It is run by hand on one thread. It uses {@link FigureTable} for the tables and {@link BuildHost.Pod} for the
 * pod.
 */
public final class FiguresMain {

    /** The log of the progress messages. */
    private static final Logger LOG = Logger.getLogger(FiguresMain.class.getName());

    /** The chart programs, each after the ones it depends on; they are built in this order. */
    private static final List<String> PROJECTS = List.of("openusd-javacpp", "usd-chart-vocabulary",
            "usd-slide-editor");

    /** The pictures that one drawing gives. */
    private static final List<String> PICTURES = List.of("figure1_bands.png", "figure1_bands.svg",
            "figure2_systems.png", "figure2_systems.svg");

    /** The directory name of the OpenUSD installation under {@code ~/.local}. */
    private static final String OPENUSD = "openusd-26.08";

    /** The shell lines that set up Java, Maven and OpenUSD in the pod. */
    private static final String ENVIRONMENT = """
            export JAVA_HOME=/opt/jdk PATH=/opt/jdk/bin:/opt/apache-maven-3.9.11/bin:$PATH
            export PXR_PLUGINPATH_NAME=/root/.local/%s/lib/usd
            """.formatted(OPENUSD);

    /** Not instantiable: it is run by its {@code main}. */
    private FiguresMain() {
    }

    /**
     * Sends the chart programs at their last commit, OpenUSD and the JDK to the pod, then builds and tests them.
     *
     * @param pod      the pod, started
     * @param projects the directory of the git repositories of the chart programs
     * @param work     the work directory, where the transfer file is made and removed
     * @throws IOException          if a file cannot be written or a command fails to start or the pod fails
     * @throws InterruptedException if the thread is interrupted while a command runs
     * @throws IllegalStateException if a command exits with a status other than 0, for example when a repository
     *                               has changes that are not committed
     */
    private static void build(BuildHost pod, Path projects, Path work) throws IOException, InterruptedException {
        Path tar = work.resolve("transfer.tar");
        try {
            for (String project : PROJECTS) {
                Path directory = projects.resolve(project);
                // the pictures must be repeatable from a commit, so a repository with changes stops the run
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

    /**
     * Draws the pictures of one table in the pod and takes them into the output directory.
     *
     * @param pod the pod, with the chart programs built
     * @param out the output directory, where {@code metrics-SET.tsv} is
     * @param set {@code official}, {@code fineweb2} or {@code internal}
     * @throws IOException if a file cannot be sent, fetched or written
     * @throws IllegalStateException if the chart program reports that a bar does not agree with the table, or an
     *                               official picture shows a name that must not be published
     */
    private static void draw(BuildHost pod, Path out, String set) throws IOException {
        pod.send(out.resolve("metrics-" + set + ".tsv"), "/build/in/metrics-" + set + ".tsv");
        String log = pod.script(ENVIRONMENT + """
                java -Djava.awt.headless=true --enable-native-access=ALL-UNNAMED \
                    -jar $(ls /build/usd-slide-editor/chart-render-cli/target/chart-render-cli-*.jar | grep -v original) \
                    /build/in/metrics-%1$s.tsv /build/out "" %1$s_
                """.formatted(set));
        // the chart program only reports these and goes on, so they are checked here
        if (log.contains("MISMATCH") || log.contains("bar not found") || !log.contains("from points")) {
            throw new IllegalStateException(set + ": the bars do not agree with the table:\n" + log);
        }
        // the pictures are checked before they are put in "out", so a refused picture never reaches it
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

    /**
     * Runs a command on this machine and waits for it.
     *
     * @param command the command and its arguments
     * @param target  the file that gets the output, or null to send it to the output of this program
     * @throws IOException           if the command cannot be started or the target cannot be written
     * @throws InterruptedException  if the thread is interrupted while it waits
     * @throws IllegalStateException if the command exits with a status other than 0
     */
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

    /**
     * Draws the figures.
     *
     * @param args the configuration file, the directory of the chart program repositories and the work directory;
     *             any other number of arguments prints the usage and ends the program with status 2
     * @throws IOException          if a file or a command fails
     * @throws InterruptedException if the thread is interrupted while a command runs
     */
    public static void main(String[] args) throws IOException, InterruptedException {
        if (args.length != 3) {
            LOG.severe("usage: FiguresMain CONFIG PROJECTS_DIR WORK_DIR");
            System.exit(2);
        }
        run(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]).toAbsolutePath());
    }

    /**
     * Makes the tables, builds the chart programs in a new pod, draws the three sets and deletes the pod.
     *
     * @param config   the configuration file
     * @param projects the directory of the chart program repositories
     * @param work     the work directory, as an absolute path; {@code out} under it gets the results
     * @throws IOException          if a file or a command fails
     * @throws InterruptedException if the thread is interrupted while a command runs
     */
    private static void run(Path config, Path projects, Path work) throws IOException, InterruptedException {
        Path out = Files.createDirectories(work.resolve("out"));
        writeTables(FigureTable.sources(Files.readAllLines(config)), work, out);
        String name = "slmime-figures-" + Long.toString(System.currentTimeMillis() / 1000, 36);
        try (BuildHost pod = new BuildHost.Pod(name, work.resolve("figures.log"))) {
            pod.start("ubuntu:24.04");
            build(pod, projects, work);
            draw(pod, out, "official");
            draw(pod, out, "fineweb2");
            draw(pod, out, "internal");
        }
        LOG.info(() -> "the figures are in " + out);
    }

    /**
     * Reads each metrics table once through ssh and writes {@code metrics-official.tsv},
     * {@code metrics-fineweb2.tsv} and {@code metrics-internal.tsv}.
     *
     * @param sources the systems and the places of their tables
     * @param work    the work directory, where the copies of the tables are put
     * @param out     the output directory
     * @throws IOException           if a file cannot be read or written
     * @throws InterruptedException  if the thread is interrupted while ssh runs
     * @throws IllegalStateException if a table is incomplete or the official table has a row of another benchmark
     */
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
        Files.write(out.resolve("metrics-fineweb2.tsv"),
                FigureTable.merge(sources, tables, List.of(FigureTable.FINEWEB2)));
        Files.write(out.resolve("metrics-internal.tsv"),
                FigureTable.merge(sources, tables, FigureTable.BENCHMARKS));
    }
}
