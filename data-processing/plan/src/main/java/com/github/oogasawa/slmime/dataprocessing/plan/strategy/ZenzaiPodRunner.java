package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds and runs Zenzai v3.2-small in a W206 pod with {@code kubectl}. It holds nothing of Zenzai itself: it copies
 * the scripts and the commands of {@link Strategy2} ({@link Strategy2#zenzaiBuildScript(String)},
 * {@link Strategy2#zenzaiRunScript(String)}, {@link Strategy2#zenzaiCheck}, {@link Strategy2#zenzaiCollect}) into the
 * pod and runs them there. Without k8s the same steps run on any Linux machine with Swift through the
 * {@code zenzai-local-*} commands of {@link StrategyMain}.
 *
 * <p>Commands (arguments of {@link #main(String[])}):</p>
 * <ul>
 *   <li>{@code build}: creates the pod and starts the build, detached (script name {@code build});</li>
 *   <li>{@code wait NAME}: waits until the detached script {@code NAME} (build, run) has ended;</li>
 *   <li>{@code check ITEMS PREVIOUS}: the first 100 items against the earlier output;</li>
 *   <li>{@code run IN_DIR}: copies the input files into the pod and starts the run, detached (script name
 *       {@code run});</li>
 *   <li>{@code collect IN_DIR OUT_DIR}: retries the crashed files by row and copies the outputs.</li>
 * </ul>
 */
public final class ZenzaiPodRunner {

    /**
     * The name of the W206 pod that builds and runs Zenzai.
     * Chosen by hand; no measurement is recorded.
     */
    public static final String POD = "zenzai-261221";

    /**
     * The image of the pod: Swift, to build the package of Zenzai.
     * Chosen by hand; no measurement is recorded.
     */
    public static final String IMAGE = "swift:6.4.3-noble";

    /**
     * The CPU the pod asks for, in cores.
     * Chosen by hand; no measurement is recorded.
     */
    public static final String CPU_REQUEST = "4";

    /**
     * The memory the pod asks for, as a k8s quantity.
     * Chosen by hand; no measurement is recorded.
     */
    public static final String MEMORY_REQUEST = "8Gi";

    /**
     * The CPU limit of the pod, in cores.
     * Chosen by hand; no measurement is recorded.
     */
    public static final String CPU_LIMIT = "8";

    /**
     * The memory limit of the pod, as a k8s quantity.
     * Chosen by hand; no measurement is recorded.
     */
    public static final String MEMORY_LIMIT = "16Gi";

    /** The work directory in the pod. */
    public static final String WORK = "/work";

    /** The package directory in the pod, the working directory of {@code CliTool}. */
    public static final String PACKAGE = Strategy2.zenzaiPackage(WORK);

    /**
     * The number of looks in a row that may fail before {@link #await} gives up, so that a lasting failure ends the
     * wait. The number was chosen by hand; no measurement is recorded.
     */
    private static final int MAX_FAILED_LOOKS = 10;

    /** No instance is made; every method is static. */
    private ZenzaiPodRunner() {
    }

    /**
     * Waits until a detached script of the pod has ended and returns its exit status.
     *
     * @param name        the name given to {@link #startDetached(String, String)}
     * @param pollSeconds the seconds between two looks
     * @return the exit status of the script
     * @throws IOException          if {@code kubectl} fails
     * @throws InterruptedException if the wait is interrupted
     */
    public static int await(String name, int pollSeconds) throws IOException, InterruptedException {
        return await(name, pollSeconds, ZenzaiPodRunner::readStatus);
    }

    /**
     * Waits as {@link #await(String, int)} does, with the way to look at the status file given.
     *
     * @param name        the name given to {@link #startDetached(String, String)}
     * @param pollSeconds the seconds between two looks
     * @param reader      how the status file is read
     * @return the exit status of the script
     * @throws IOException          if the call fails
     * @throws InterruptedException if the wait is interrupted
     */
    static int await(String name, int pollSeconds, StatusReader reader) throws IOException, InterruptedException {
        int failures = 0;
        while (true) {
            Kubectl result = reader.read(name);
            if (result.status() != 0) {
                if (++failures >= MAX_FAILED_LOOKS) {
                    throw new IOException("kubectl failed " + failures + " times in a row while waiting for " + name
                            + ": " + result.output());
                }
            } else {
                failures = 0;
                if (!result.output().isBlank()) {
                    return Integer.parseInt(result.output().strip());
                }
            }
            Thread.sleep(pollSeconds * 1000L);
        }
    }

    /**
     * The {@link Strategy2.ZenzaiHost} of the pod: the package directory is {@link #PACKAGE}.
     *
     * @return the host
     */
    public static Strategy2.ZenzaiHost host() {
        return new Strategy2.ZenzaiHost() {
            @Override
            public void write(String name, String content) throws IOException, InterruptedException {
                kubectlOk(content, "exec", "-i", POD, "--", "bash", "-c", "cat > " + PACKAGE + "/" + name);
            }

            @Override
            public String read(String name) throws IOException, InterruptedException {
                return kubectlOk(null, "exec", POD, "--", "cat", PACKAGE + "/" + name);
            }

            @Override
            public Strategy2.ZenzaiResult run(String command) throws IOException, InterruptedException {
                Kubectl result = kubectl(null, "exec", POD, "--", "bash", "-c", "cd " + PACKAGE + " && " + command);
                return new Strategy2.ZenzaiResult(result.status(), result.output());
            }

            @Override
            public void copyOutputs(Path target) throws IOException, InterruptedException {
                kubectlOk(null, "cp", POD + ":" + PACKAGE + "/out", target.toString());
            }
        };
    }

    /**
     * Runs {@code kubectl}.
     *
     * @param stdin what is written to its standard input, or {@code null} to write nothing
     * @param args  the arguments
     * @return the exit status and the standard output and standard error together
     * @throws IOException          if the command cannot be run or its streams fail
     * @throws InterruptedException if the wait for the command is interrupted
     */
    private static Kubectl kubectl(String stdin, String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add("kubectl");
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try (OutputStream input = process.getOutputStream()) {
            if (stdin != null) {
                input.write(stdin.getBytes(StandardCharsets.UTF_8));
            }
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Kubectl(process.waitFor(), output);
    }

    /**
     * Runs {@code kubectl} and fails unless it succeeds.
     *
     * @param stdin what is written to its standard input, or {@code null} to write nothing
     * @param args  the arguments
     * @return what the call printed
     * @throws IOException          if the command cannot be run or ends with a status other than 0
     * @throws InterruptedException if the wait for the command is interrupted
     */
    private static String kubectlOk(String stdin, String... args) throws IOException, InterruptedException {
        Kubectl result = kubectl(stdin, args);
        if (result.status() != 0) {
            throw new IOException("kubectl " + String.join(" ", args) + " ended with status " + result.status()
                    + ": " + result.output());
        }
        return result.output();
    }

    /**
     * Entry point: see {@link #run(String[], PrintStream)}.
     *
     * @param args the command and its arguments
     * @throws Exception if a step fails
     */
    public static void main(String[] args) throws Exception {
        int status = run(args, System.out);
        if (status != 0) {
            System.exit(status);
        }
    }

    /**
     * The manifest of the pod: image {@link #IMAGE}, the requests and limits above, on the nodes stonefly521 and
     * stonefly522 (those of the earlier experiment), sleeping for 8 hours.
     *
     * @return the YAML text
     */
    public static String podManifest() {
        return String.join("\n",
                "apiVersion: v1",
                "kind: Pod",
                "metadata:",
                "  name: " + POD,
                "  namespace: default",
                "spec:",
                "  restartPolicy: Never",
                "  affinity:",
                "    nodeAffinity:",
                "      requiredDuringSchedulingIgnoredDuringExecution:",
                "        nodeSelectorTerms:",
                "        - matchExpressions:",
                "          - key: kubernetes.io/hostname",
                "            operator: In",
                "            values: [stonefly521, stonefly522]",
                "  containers:",
                "  - name: b",
                "    image: " + IMAGE,
                "    command: [\"sleep\", \"28800\"]",
                "    resources:",
                "      requests: {cpu: \"" + CPU_REQUEST + "\", memory: " + MEMORY_REQUEST + "}",
                "      limits: {cpu: \"" + CPU_LIMIT + "\", memory: " + MEMORY_LIMIT + "}",
                "");
    }

    /**
     * Reads the status file of a detached script in the pod.
     *
     * @param name the name of the script
     * @return the result of the call; its output is empty while there is no status file
     * @throws IOException          if {@code kubectl} cannot be run
     * @throws InterruptedException if the call is interrupted
     */
    private static Kubectl readStatus(String name) throws IOException, InterruptedException {
        String file = WORK + "/" + name + ".status";
        return kubectl(null, "exec", POD, "--", "bash", "-c", "if [ -f " + file + " ]; then cat " + file + "; fi");
    }

    /**
     * Runs a command.
     *
     * @param args the command and its arguments
     * @param out  where the results and the usage are printed
     * @return the exit status: 0 on success, 1 when the check differs or a script failed, 2 on wrong arguments
     * @throws IOException          if a step fails
     * @throws InterruptedException if a step is interrupted
     */
    public static int run(String[] args, PrintStream out) throws IOException, InterruptedException {
        String command = args.length == 0 ? "help" : args[0];
        if (command.equals("build") && args.length == 1) {
            startBuild();
            out.println("pod " + POD + " created, build started (script name: build)");
            return 0;
        }
        if (command.equals("wait") && args.length == 2) {
            int status = await(args[1], 60);
            out.println(args[1] + " ended with status " + status);
            return status == 0 ? 0 : 1;
        }
        if (command.equals("check") && args.length == 3) {
            List<Integer> differ = Strategy2.zenzaiCheck(host(), Path.of(args[1]), Path.of(args[2]), 100);
            out.println("items that differ from the earlier output: " + differ.size() + " " + differ);
            return differ.isEmpty() ? 0 : 1;
        }
        if (command.equals("run") && args.length == 2) {
            startRun(Path.of(args[1]));
            out.println("run started (script name: run)");
            return 0;
        }
        if (command.equals("collect") && args.length == 3) {
            out.println("crashed rows: " + Strategy2.zenzaiCollect(host(), Path.of(args[1]), Path.of(args[2])));
            return 0;
        }
        out.println("Usage: ZenzaiPodRunner build | wait NAME | check ITEMS PREVIOUS | run IN_DIR"
                + " | collect IN_DIR OUT_DIR");
        return command.equals("help") ? 0 : 2;
    }

    /**
     * Creates the pod, waits until it is ready and starts the build script of {@link Strategy2} in it, detached.
     *
     * @throws IOException          if {@code kubectl} fails
     * @throws InterruptedException if the wait is interrupted
     */
    public static void startBuild() throws IOException, InterruptedException {
        kubectlOk(podManifest(), "apply", "-f", "-");
        kubectlOk(null, "wait", "--for=condition=Ready", "pod/" + POD, "--timeout=600s");
        startDetached("build", Strategy2.zenzaiBuildScript(WORK));
    }

    /**
     * Starts a script in the pod, detached from {@code kubectl}: the script is {@code /work/NAME.sh}, its output
     * {@code /work/NAME.log} and its exit status {@code /work/NAME.status} (written when it ends).
     *
     * @param name   the name of the script
     * @param script the script
     * @throws IOException          if {@code kubectl} fails
     * @throws InterruptedException if the call is interrupted
     */
    public static void startDetached(String name, String script) throws IOException, InterruptedException {
        String base = WORK + "/" + name;
        kubectlOk(script, "exec", "-i", POD, "--", "bash", "-c", "mkdir -p " + WORK + " && rm -f " + base
                + ".status && cat > " + base + ".sh");
        kubectlOk(null, "exec", POD, "--", "bash", "-c", "setsid nohup bash -c 'bash " + base + ".sh > " + base
                + ".log 2>&1; echo $? > " + base + ".status' > /dev/null 2>&1 < /dev/null & echo started");
    }

    /**
     * Copies the input files into the pod and starts the run script of {@link Strategy2} in it, detached.
     *
     * @param inDir the local directory of the input files of both benchmarks
     * @throws IOException          if {@code kubectl} fails
     * @throws InterruptedException if the call is interrupted
     */
    public static void startRun(Path inDir) throws IOException, InterruptedException {
        kubectlOk(null, "exec", POD, "--", "bash", "-c", "rm -rf " + PACKAGE + "/in && mkdir -p " + PACKAGE);
        kubectlOk(null, "cp", inDir.toString(), POD + ":" + PACKAGE + "/in");
        startDetached("run", Strategy2.zenzaiRunScript(WORK));
    }

    /**
     * The result of a {@code kubectl} call.
     *
     * @param status the exit status of {@code kubectl}
     * @param output what the call printed
     */
    record Kubectl(int status, String output) {
    }

    /** Looks for the status file of a detached script. */
    interface StatusReader {
        /**
         * Reads the status file.
         *
         * @param name the name of the script
         * @return the result of the call
         * @throws IOException          if the call cannot be made
         * @throws InterruptedException if the call is interrupted
         */
        Kubectl read(String name) throws IOException, InterruptedException;
    }
}
