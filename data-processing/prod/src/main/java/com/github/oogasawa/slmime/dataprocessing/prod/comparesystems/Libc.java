package com.github.oogasawa.slmime.dataprocessing.prod.comparesystems;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;

/**
 * The few libc calls needed to talk to a Unix-domain socket, including the Linux abstract namespace (a path that
 * starts with NUL), which java.nio cannot address.
 *
 * <p>{@link MozcClient} calls these methods. Each call uses its own confined arena, so the methods may be called
 * from any thread, but a file descriptor must not be used by two threads at once. The values of the constants are
 * those of Linux, the only system this class runs on.
 */
public final class Libc {
    /** Address family of Unix-domain sockets. */
    public static final int AF_UNIX = 1;
    /** Socket type for a reliable byte stream. */
    public static final int SOCK_STREAM = 1;
    /** {@code shutdown} mode that closes the write side only. */
    public static final int SHUT_WR = 1;
    /** The {@code send} flag that stops a write to a closed socket from raising SIGPIPE; the value of Linux. */
    private static final int MSG_NOSIGNAL = 0x4000;
    /** The {@code errno} of an interrupted system call, which is tried again; the value of Linux. */
    private static final int EINTR = 4;

    /** The native linker of the Java Foreign Function and Memory API. */
    private static final Linker LINKER = Linker.nativeLinker();
    /** The layout of the segment that receives the state captured after a call; it holds {@code errno}. */
    private static final java.lang.foreign.StructLayout CAPTURE = Linker.Option.captureStateLayout();
    /** The offset of {@code errno} in a segment of the layout {@link #CAPTURE}, in bytes. */
    private static final long ERRNO_OFFSET = CAPTURE.byteOffset(java.lang.foreign.MemoryLayout.PathElement.groupElement("errno"));

    /** Downcall handle of {@code socket}. */
    private static final MethodHandle SOCKET = handle("socket",
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
    /** Downcall handle of {@code connect}. */
    private static final MethodHandle CONNECT = handle("connect",
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
    /** Downcall handle of {@code send}. */
    private static final MethodHandle SEND = handle("send",
            FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT));
    /** Downcall handle of {@code recv}. */
    private static final MethodHandle RECV = handle("recv",
            FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT));
    /** Downcall handle of {@code shutdown}. */
    private static final MethodHandle SHUTDOWN = handle("shutdown",
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
    /** Downcall handle of {@code close}. */
    private static final MethodHandle CLOSE = handle("close",
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));

    /** Not instantiable: static helpers only. */
    private Libc() {}

    /**
     * Closes the file descriptor; the return code of {@code close} is ignored.
     *
     * @param fd the file descriptor from {@link #socket}
     */
    public static void close(int fd) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment cap = a.allocate(CAPTURE);
            int rc = (int) CLOSE.invokeExact(cap, fd);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /**
     * Connects the socket to the given path (abstract namespace if it starts with NUL), retrying on EINTR.
     *
     * @param fd   the file descriptor of the socket
     * @param path the path of the server's socket
     * @throws IOException if {@code connect} fails with an error other than EINTR
     * @throws IllegalArgumentException if the path is too long for a {@code sockaddr_un}
     */
    public static void connect(int fd, String path) throws IOException {
        try (Arena a = Arena.ofConfined()) {
            int[] len = new int[1];
            MemorySegment sa = sockaddrUn(a, path, len);
            MemorySegment cap = a.allocate(CAPTURE);
            while (true) {
                int rc = (int) CONNECT.invokeExact(cap, fd, sa, len[0]);
                if (rc == 0) {
                    return;
                }
                if (errno(cap) != EINTR) {
                    throw error("connect", errno(cap));
                }
            }
        } catch (IOException | RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /**
     * Reads the errno captured by the last call that used {@code capture}.
     *
     * @param capture a segment of the layout of the capture
     * @return the error number
     */
    public static int errno(MemorySegment capture) {
        return capture.get(ValueLayout.JAVA_INT, ERRNO_OFFSET);
    }

    /**
     * Builds the exception for a failed libc call.
     *
     * @param what  the name of the call
     * @param errno the error number
     * @return the exception, with the call and the number in its message
     */
    private static IOException error(String what, int errno) {
        return new IOException(what + " failed, errno " + errno);
    }

    /**
     * Binds a function of libc as a downcall handle that also captures errno. The first argument of the handle is
     * the capture segment.
     *
     * @param name the name of the function
     * @param fd   the signature of the function
     * @return the handle
     * @throws IllegalStateException if libc has no such function
     */
    public static MethodHandle handle(String name, FunctionDescriptor fd) {
        MemorySegment sym = LINKER.defaultLookup().find(name).orElseThrow(() -> new IllegalStateException("libc: " + name));
        return LINKER.downcallHandle(sym, fd, Linker.Option.captureCallState("errno"));
    }

    /**
     * Reads until the peer closes the connection, using {@code chunk} bytes per receive call. A call interrupted by a
     * signal is tried again.
     *
     * @param fd    the file descriptor of the connected socket
     * @param chunk the number of bytes per receive call, 1 or more
     * @return everything that was received; empty if the peer sent nothing
     * @throws IOException if {@code recv} fails with an error other than EINTR
     */
    public static byte[] recvAll(int fd, int chunk) throws IOException {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment buf = a.allocate(chunk);
            MemorySegment cap = a.allocate(CAPTURE);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            while (true) {
                long n = (long) RECV.invokeExact(cap, fd, buf, (long) chunk, 0);
                if (n < 0) {
                    if (errno(cap) == EINTR) {
                        continue;
                    }
                    throw error("recv", errno(cap));
                }
                if (n == 0) {
                    return out.toByteArray();
                }
                out.write(buf.asSlice(0, n).toArray(ValueLayout.JAVA_BYTE));
            }
        } catch (IOException | RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /**
     * Sends all bytes (like Python's {@code sock.sendall}), retrying on EINTR.
     *
     * @param fd   the file descriptor of the connected socket
     * @param data the bytes to send
     * @throws IOException if {@code send} fails with an error other than EINTR
     */
    public static void sendAll(int fd, byte[] data) throws IOException {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment buf = a.allocate(Math.max(1, data.length));
            MemorySegment.copy(data, 0, buf, ValueLayout.JAVA_BYTE, 0, data.length);
            MemorySegment cap = a.allocate(CAPTURE);
            long off = 0;
            while (off < data.length) {
                long n = (long) SEND.invokeExact(cap, fd, buf.asSlice(off), (long) (data.length - off), MSG_NOSIGNAL);
                if (n < 0) {
                    if (errno(cap) == EINTR) {
                        continue;
                    }
                    throw error("send", errno(cap));
                }
                off += n;
            }
        } catch (IOException | RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /**
     * Shuts down the write side of the socket so the peer sees end of input.
     *
     * @param fd the file descriptor of the connected socket
     * @throws IOException if {@code shutdown} fails
     */
    public static void shutdownWrite(int fd) throws IOException {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment cap = a.allocate(CAPTURE);
            int rc = (int) SHUTDOWN.invokeExact(cap, fd, SHUT_WR);
            if (rc != 0) {
                throw error("shutdown", errno(cap));
            }
        } catch (IOException | RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /**
     * Builds a {@code sockaddr_un} as Python's socket module does: a path starting with NUL is in the abstract
     * namespace, and any other path ends with a NUL that is counted in the length. The field for the path has 108
     * bytes on Linux, so a path of an ordinary file has 107 bytes at most.
     *
     * @param arena     the arena that owns the returned memory
     * @param path      the path of the socket
     * @param lengthOut an array of one element that receives the length of the address in bytes
     * @return the address
     * @throws IllegalArgumentException if the path is too long, with the text of Python's {@code OSError}
     */
    public static MemorySegment sockaddrUn(Arena arena, String path, int[] lengthOut) {
        byte[] p = path.getBytes(StandardCharsets.UTF_8);
        boolean abstractName = p.length > 0 && p[0] == 0;
        if (p.length > 108 || (!abstractName && p.length > 107)) {
            throw new IllegalArgumentException("OSError: AF_UNIX path too long");
        }
        MemorySegment sa = arena.allocate(110);
        sa.set(ValueLayout.JAVA_SHORT, 0, (short) AF_UNIX);
        MemorySegment.copy(p, 0, sa, ValueLayout.JAVA_BYTE, 2, p.length);
        lengthOut[0] = 2 + p.length + (abstractName ? 0 : 1);
        return sa;
    }

    /**
     * Creates a Unix-domain stream socket.
     *
     * @return its file descriptor; the caller closes it with {@link #close}
     * @throws IOException if {@code socket} fails
     */
    public static int socket() throws IOException {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment cap = a.allocate(CAPTURE);
            int fd = (int) SOCKET.invokeExact(cap, AF_UNIX, SOCK_STREAM, 0);
            if (fd < 0) {
                throw error("socket", errno(cap));
            }
            return fd;
        } catch (IOException | RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }
}
