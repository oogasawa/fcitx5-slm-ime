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
 *
 * <p>{@link ReleaseMain} and {@code FiguresMain} start one container for a run, use it from one thread, and close it
 * in a {@code try} block. A container lives 4 hours (14400 seconds) at most, on the pod by
 * {@code activeDeadlineSeconds} and on the docker machine by its {@code sleep}; the 4 hours are chosen by hand, no
 * measurement is recorded.
 * The time limits of the commands (15 minutes to start, 1 hour to copy or run a script, 5 minutes to delete) and the
 * CPU and memory of the container (pod: 2 to 4 CPUs and 4 to 8 GiB; docker: 4 CPUs and 6 GB) are chosen by hand as
 * well; no measurement is recorded.</p>
 */
public abstract class BuildHost implements AutoCloseable {

    /** A pod of W206. */
    public static final class Pod extends BuildHost {

        /**
         * Makes the handle of a pod; nothing is started.
         *
         * @param name the name of the pod
         * @param log  the log file, which is appended to
         */
        public Pod(String name, Path log) {
            super(name, log);
        }

        /** Deletes the pod, without waiting for it to end; a pod that is not there is not an error. */
        @Override
        public void close() {
            host(List.of("kubectl", "delete", "pod", name(), "--ignore-not-found", "--wait=false"), "");
        }

        /**
         * Returns the {@code kubectl exec} command that runs a command in the pod.
         *
         * @param inContainer the command and its arguments
         * @return the command of this machine
         */
        @Override
        protected List<String> execCommand(List<String> inContainer) {
            List<String> command = new ArrayList<>(List.of("kubectl", "exec", "-i", name(), "--"));
            command.addAll(inContainer);
            return command;
        }

        /**
         * Returns what precedes the standard input of a command; the pod needs nothing.
         *
         * @return an empty array
         */
        @Override
        protected byte[] execInput() {
            return new byte[0];
        }

        /**
         * Creates the pod from an image and waits until it is ready, for 600 seconds at most (chosen by hand; no
         * measurement is recorded).
         *
         * @param image the image of the container
         */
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

        /** The password line for {@code sudo}, read once for all containers of a run; empty if none is needed. */
        private static byte[] password;

        /** The address of the machine for {@code ssh}. */
        private final String address;

        /**
         * Makes the handle of a container; nothing is started.
         *
         * @param address the address of the machine, for {@code ssh}
         * @param name    the name of the container
         * @param log     the log file, which is appended to
         */
        public Docker(String address, String name, Path log) {
            super(name, log);
            this.address = address;
        }

        /** Removes the container by force. */
        @Override
        public void close() {
            run(docker(List.of("rm", "-f", name())), new ByteArrayInputStream(execInput()), null,
                    Duration.ofMinutes(5));
        }

        /**
         * Returns the {@code ssh} command that runs {@code docker} on the machine, with {@code sudo}.
         *
         * @param arguments the arguments of {@code docker}
         * @return the command of this machine
         */
        private List<String> docker(List<String> arguments) {
            List<String> command = new ArrayList<>(List.of("ssh", "-o", "BatchMode=yes", address));
            // -k: sudo always reads the password line, so it never reaches the command in the container
            command.addAll(execInput().length == 0 ? List.of("sudo", "-n", "docker")
                    : List.of("sudo", "-k", "-S", "-p", "''", "docker"));
            command.addAll(arguments);
            return command;
        }

        /**
         * Returns the command that runs a command in the container.
         *
         * @param inContainer the command and its arguments
         * @return the command of this machine
         */
        @Override
        protected List<String> execCommand(List<String> inContainer) {
            List<String> arguments = new ArrayList<>(List.of("exec", "-i", name()));
            // ssh hands its arguments to a shell: quote them
            inContainer.forEach(a -> arguments.add("'" + a.replace("'", "'\\''") + "'"));
            return docker(arguments);
        }

        /**
         * Returns the password line that {@code sudo} reads first.
         *
         * @return the line, or an empty array when no password command is set
         */
        @Override
        protected byte[] execInput() {
            return sudoPassword();
        }

        /**
         * Runs the command named by {@code SLM_IME_SUDO_PASSWORD_COMMAND} and takes its output as the password.
         *
         * @return the password and a line end; empty if the variable is not set
         * @throws IllegalStateException if the command fails or gives nothing, or the thread is interrupted
         * @throws UncheckedIOException  if the command cannot be started
         */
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

        /**
         * Starts the container from an image; it sleeps so that commands can be run in it.
         *
         * @param image the image
         */
        @Override
        public void start(String image) {
            List<String> command = docker(List.of("run", "-d", "--name", name(), "--cpus", "4", "--memory", "6g",
                    image, "sleep", "14400"));
            run(command, new ByteArrayInputStream(execInput()), null, Duration.ofMinutes(15));
        }

        /**
         * Returns the password line; it is read at the first call only.
         *
         * @return the line, empty if none is needed
         */
        private static synchronized byte[] sudoPassword() {
            if (password == null) {
                password = readPassword();
            }
            return password;
        }
    }

    /** The log of the progress messages. */
    private static final Logger LOG = Logger.getLogger(BuildHost.class.getName());

    /**
     * The number of characters of the end of the output that a failure message carries. A larger number shows more
     * of the cause and makes the message longer. Chosen by hand; no measurement is recorded.
     */
    private static final int TAIL = 6000;

    /**
     * How long a command that timed out may take to end after it is killed, in seconds. Chosen by hand; no
     * measurement is recorded.
     */
    private static final int KILL_SECONDS = 5;

    /** The name of the container. */
    private final String name;

    /** The log file; the output of every command is appended to it. */
    private final Path log;

    /**
     * Makes the handle of a container; nothing is started.
     *
     * @param name the name of the container
     * @param log  the log file, which is appended to
     */
    protected BuildHost(String name, Path log) {
        this.name = name;
        this.log = log;
    }

    /** Deletes the container; it does not throw if the container is not there. */
    @Override
    public abstract void close();

    /**
     * Returns the command of this machine that runs a command in the container, keeping the standard input open.
     *
     * @param inContainer the command and its arguments
     * @return the command of this machine
     */
    protected abstract List<String> execCommand(List<String> inContainer);

    /**
     * Returns what has to precede the standard input of {@link #execCommand}.
     *
     * @return the bytes, possibly none
     */
    protected abstract byte[] execInput();

    /**
     * Copies a file of the container to this machine.
     *
     * @param remote the absolute path in the container
     * @param local  the file to write
     * @throws IllegalStateException if the command fails or takes more than 1 hour
     * @throws UncheckedIOException  if a file cannot be read or written
     */
    public void fetch(String remote, Path local) {
        run(execCommand(List.of("cat", remote)), new ByteArrayInputStream(execInput()), local, Duration.ofHours(1));
    }

    /**
     * Runs a command of this machine with a text on its standard input; it may take 15 minutes at most.
     *
     * @param command the command and its arguments
     * @param input   the text
     * @throws IllegalStateException if the command fails or takes too long
     */
    protected void host(List<String> command, String input) {
        run(command, new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)), null, Duration.ofMinutes(15));
    }

    /**
     * Returns the name of the container.
     *
     * @return the name
     */
    public String name() {
        return name;
    }

    /**
     * Runs one process. The output goes to {@code target} when it is a binary file, otherwise it is returned and
     * appended to the log. A failure, also a timeout, carries the end of what was printed.
     *
     * @param command the command and its arguments
     * @param input   the bytes for the standard input; it is written by another thread and closed after
     * @param target  the file that gets the output, or null to return the output as text
     * @param timeout the longest time the command may run
     * @return the text that the command printed (its standard error when {@code target} is given)
     * @throws IllegalStateException if the command fails or times out, or the thread is interrupted (the interrupt
     *                               flag is set again)
     * @throws UncheckedIOException  if a file cannot be read or written, or the command cannot be started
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
                // the input is written by another thread, so that the time limit counts it too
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
                    // neither wait is endless: sudo cannot be killed, and a child of the command may keep the pipe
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
     * Runs a bash script in the container; it stops at the first failing command. It may take 1 hour at most.
     *
     * @param script the text of the script
     * @return what it printed (standard output and error)
     */
    public String script(String script) {
        LOG.info(() -> name + ": running a script of " + script.lines().count() + " lines");
        String body = "set -euo pipefail\n" + script;
        // the script is an argument, so that nothing on the standard input can be taken for a command
        return run(execCommand(List.of("bash", "-c", body)), new ByteArrayInputStream(execInput()), null,
                Duration.ofHours(1));
    }

    /**
     * Copies a file of this machine into the container.
     *
     * @param local  the file
     * @param remote the absolute path in the container; its directory is made if it is not there
     * @throws IllegalStateException if the command fails or takes more than 1 hour
     * @throws UncheckedIOException  if the file cannot be read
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

    /**
     * Starts the container from an image.
     *
     * @param image the image
     */
    public abstract void start(String image);
}
