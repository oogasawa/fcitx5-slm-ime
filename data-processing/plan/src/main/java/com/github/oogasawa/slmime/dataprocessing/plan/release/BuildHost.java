package com.github.oogasawa.slmime.dataprocessing.plan.release;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * One throwaway container: start it, send files into it, run commands in it, take files out and delete it.
 * {@link Pod} is a pod of W206 driven by {@code kubectl}; {@link Docker} is a container of the arm64 machine driven
 * by {@code docker} over {@code ssh}. Everything the commands print is appended to the log file of the container.
 */
public abstract class BuildHost implements AutoCloseable {

    /** A pod of W206. */
    public static final class Pod extends BuildHost {

        public Pod(String name, Path log) {
            super(name, log);
        }

        @Override
        public void close() {
            host(List.of("kubectl", "delete", "pod", name(), "--ignore-not-found", "--wait=false"), "");
        }

        @Override
        protected List<String> execCommand(List<String> inContainer) {
            List<String> command = new ArrayList<>(List.of("kubectl", "exec", "-i", name(), "--"));
            command.addAll(inContainer);
            return command;
        }

        @Override
        protected byte[] execInput() {
            return new byte[0];
        }

        @Override
        public void start(String image) {
            String manifest = """
                    apiVersion: v1
                    kind: Pod
                    metadata:
                      name: %s
                      labels:
                        app: slmime-release
                    spec:
                      restartPolicy: Never
                      activeDeadlineSeconds: 14400
                      containers:
                      - name: build
                        image: %s
                        command: ["sleep", "14400"]
                        resources:
                          requests: {cpu: "2", memory: 4Gi}
                          limits: {cpu: "4", memory: 8Gi}
                    """.formatted(name(), image);
            host(List.of("kubectl", "apply", "-f", "-"), manifest);
            host(List.of("kubectl", "wait", "--for=condition=Ready", "pod/" + name(), "--timeout=600s"), "");
        }
    }

    /**
     * A container of a machine reached by ssh, where {@code docker} needs {@code sudo}. The password comes from the
     * command named by the environment variable {@code SLM_IME_SUDO_PASSWORD_COMMAND}; it is only ever written to the
     * standard input of {@code sudo}.
     */
    public static final class Docker extends BuildHost {

        /* read once for all containers of a run */
        private static byte[] password;

        private final String address;

        public Docker(String address, String name, Path log) {
            super(name, log);
            this.address = address;
        }

        @Override
        public void close() {
            run(docker(List.of("rm", "-f", name())), new ByteArrayInputStream(execInput()), null,
                    Duration.ofMinutes(5));
        }

        private List<String> docker(List<String> arguments) {
            List<String> command = new ArrayList<>(List.of("ssh", "-o", "BatchMode=yes", address));
            /* -k: sudo always reads the password line, so it never reaches the command in the container */
            command.addAll(execInput().length == 0 ? List.of("sudo", "-n", "docker")
                    : List.of("sudo", "-k", "-S", "-p", "''", "docker"));
            command.addAll(arguments);
            return command;
        }

        @Override
        protected List<String> execCommand(List<String> inContainer) {
            List<String> arguments = new ArrayList<>(List.of("exec", "-i", name()));
            /* ssh hands its arguments to a shell: quote them */
            inContainer.forEach(a -> arguments.add("'" + a.replace("'", "'\\''") + "'"));
            return docker(arguments);
        }

        @Override
        protected byte[] execInput() {
            return sudoPassword();
        }

        private static byte[] readPassword() {
            String command = System.getenv("SLM_IME_SUDO_PASSWORD_COMMAND");
            if (command == null) {
                return new byte[0];
            }
            try {
                Process process = new ProcessBuilder("sh", "-c", command)
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                String line = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
                if (process.waitFor() != 0 || line.isEmpty()) {
                    throw new IllegalStateException("SLM_IME_SUDO_PASSWORD_COMMAND gave no password");
                }
                return (line + "\n").getBytes(StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void start(String image) {
            List<String> command = docker(List.of("run", "-d", "--name", name(), "--cpus", "4", "--memory", "6g",
                    image, "sleep", "14400"));
            run(command, new ByteArrayInputStream(execInput()), null, Duration.ofMinutes(15));
        }

        private static synchronized byte[] sudoPassword() {
            if (password == null) {
                password = readPassword();
            }
            return password;
        }
    }

    private static final Logger LOG = Logger.getLogger(BuildHost.class.getName());

    private static final int TAIL = 6000;

    /** How long a command that timed out may take to end after it is killed, in seconds. */
    private static final int KILL_SECONDS = 5;

    private final String name;

    private final Path log;

    protected BuildHost(String name, Path log) {
        this.name = name;
        this.log = log;
    }

    @Override
    public abstract void close();

    /** The command of this machine that runs a command in the container, keeping the standard input open. */
    protected abstract List<String> execCommand(List<String> inContainer);

    /** What has to precede the standard input of {@link #execCommand}. */
    protected abstract byte[] execInput();

    /**
     * Copies a file of the container to this machine.
     *
     * @param remote the absolute path in the container
     * @param local  the file to write
     */
    public void fetch(String remote, Path local) {
        run(execCommand(List.of("cat", remote)), new ByteArrayInputStream(execInput()), local, Duration.ofHours(1));
    }

    /** Runs a command of this machine with a text on its standard input. */
    protected void host(List<String> command, String input) {
        run(command, new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)), null, Duration.ofMinutes(15));
    }

    public String name() {
        return name;
    }

    /*
     * Runs one process. The output goes to "target" when it is a binary file, otherwise it is returned and appended
     * to the log. A failure, also a timeout, carries the end of what was printed.
     */
    String run(List<String> command, InputStream input, Path target, Duration timeout) {
        try {
            Path output = target != null ? target : Files.createTempFile("release-", ".out");
            Path errors = Files.createTempFile("release-", ".err");
            try {
                ProcessBuilder builder = new ProcessBuilder(command).redirectOutput(output.toFile());
                if (target != null) {
                    builder.redirectError(errors.toFile());
                } else {
                    builder.redirectErrorStream(true);
                }
                Process process = builder.start();
                /* the input is written by another thread, so that the time limit counts it too */
                Thread writer = new Thread(() -> {
                    try (OutputStream stdin = process.getOutputStream()) {
                        input.transferTo(stdin);
                    } catch (IOException e) {
                        LOG.fine(() -> name + ": the command closed its input: " + e.getMessage());
                    }
                }, name + "-stdin");
                writer.setDaemon(true);
                writer.start();
                boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
                if (!finished) {
                    /* neither wait is endless: sudo cannot be killed, and a child of the command may keep the pipe */
                    process.destroyForcibly().waitFor(KILL_SECONDS, TimeUnit.SECONDS);
                    writer.join(Duration.ofSeconds(KILL_SECONDS));
                } else {
                    writer.join();
                }
                String text = new String(Files.readAllBytes(target != null ? errors : output),
                        StandardCharsets.UTF_8);
                Files.writeString(log, text, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                if (!finished) {
                    throw new IllegalStateException(name + ": timed out after " + timeout + " (log " + log + "):\n"
                            + text.substring(Math.max(0, text.length() - TAIL)));
                }
                if (process.exitValue() != 0) {
                    throw new IllegalStateException(name + ": command failed with exit status " + process.exitValue()
                            + " (log " + log + "):\n" + text.substring(Math.max(0, text.length() - TAIL)));
                }
                return text;
            } finally {
                Files.deleteIfExists(errors);
                if (target == null) {
                    Files.deleteIfExists(output);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * Runs a bash script in the container; it stops at the first failing command.
     *
     * @return what it printed (standard output and error)
     */
    public String script(String script) {
        LOG.info(() -> name + ": running a script of " + script.lines().count() + " lines");
        String body = "set -euo pipefail\n" + script;
        /* the script is an argument, so that nothing on the standard input can be taken for a command */
        return run(execCommand(List.of("bash", "-c", body)), new ByteArrayInputStream(execInput()), null,
                Duration.ofHours(1));
    }

    /**
     * Copies a file of this machine into the container.
     *
     * @param local  the file
     * @param remote the absolute path in the container
     */
    public void send(Path local, String remote) {
        String parent = remote.substring(0, remote.lastIndexOf('/'));
        try (InputStream file = Files.newInputStream(local);
                InputStream input = new SequenceInputStream(new ByteArrayInputStream(execInput()), file)) {
            run(execCommand(List.of("sh", "-c", "mkdir -p '" + parent + "' && cat > '" + remote + "'")), input, null,
                    Duration.ofHours(1));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Starts the container from an image. */
    public abstract void start(String image);
}
