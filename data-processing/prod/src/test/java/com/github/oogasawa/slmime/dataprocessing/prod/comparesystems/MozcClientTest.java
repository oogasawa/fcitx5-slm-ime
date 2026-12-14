package com.github.oogasawa.slmime.dataprocessing.prod.comparesystems;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.oogasawa.slmime.dataprocessing.prod.CompareSystemsOp;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The Mozc protocol layer against fake servers: a java.nio server on a file path and a libc server in the abstract
 * namespace (the one real mozc_server uses). Expected requests and results come from the Python MozcClient.
 */
class MozcClientTest {
    private static final HexFormat HEX = HexFormat.of();

    /** A server that serves exactly {@code connections} connections: read to EOF, answer, close. */
    private interface Server extends AutoCloseable {
        String address();
        void join() throws Exception;
        @Override void close();
    }

    private static Server pathServer(Path dir, int connections, Function<byte[], byte[]> handler) throws IOException {
        Path sock = dir.resolve("mozc.sock");
        ServerSocketChannel ch = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        ch.bind(UnixDomainSocketAddress.of(sock));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread t = new Thread(() -> {
            try {
                for (int i = 0; i < connections; i++) {
                    try (SocketChannel c = ch.accept()) {
                        java.io.ByteArrayOutputStream in = new java.io.ByteArrayOutputStream();
                        ByteBuffer buf = ByteBuffer.allocate(4096);
                        while (c.read(buf) >= 0) {
                            in.write(buf.array(), 0, buf.position());
                            buf.clear();
                        }
                        ByteBuffer resp = ByteBuffer.wrap(handler.apply(in.toByteArray()));
                        while (resp.hasRemaining()) {
                            c.write(resp);
                        }
                    }
                }
            } catch (Throwable e) {
                failure.set(e);
            }
        });
        t.start();
        return new Server() {
            public String address() { return sock.toString(); }
            public void join() throws Exception {
                t.join(20000);
                if (failure.get() != null) {
                    throw new AssertionError(failure.get());
                }
                assertTrue(!t.isAlive(), "server did not finish");
            }
            public void close() {
                try { ch.close(); } catch (IOException e) { /* ignore */ }
            }
        };
    }

    private static MethodHandle h(String name, FunctionDescriptor fd) {
        return Libc.handle(name, fd);
    }

    /** The same server on an abstract-namespace socket, written with libc calls. */
    private static Server abstractServer(String name, int connections, Function<byte[], byte[]> handler) throws Throwable {
        MethodHandle bind = h("bind", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        MethodHandle listen = h("listen", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
        MethodHandle accept = h("accept", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        int fd = Libc.socket();
        try (Arena a = Arena.ofConfined()) {
            int[] len = new int[1];
            MemorySegment sa = Libc.sockaddrUn(a, name, len);
            MemorySegment cap = a.allocate(java.lang.foreign.Linker.Option.captureStateLayout());
            int rc = (int) bind.invokeExact(cap, fd, sa, len[0]);
            assertEquals(0, rc, "bind errno " + Libc.errno(cap));
            rc = (int) listen.invokeExact(cap, fd, 8);
            assertEquals(0, rc);
        }
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread t = new Thread(() -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment cap = a.allocate(java.lang.foreign.Linker.Option.captureStateLayout());
                for (int i = 0; i < connections; i++) {
                    int c = (int) accept.invokeExact(cap, fd, MemorySegment.NULL, MemorySegment.NULL);
                    if (c < 0) {
                        throw new IOException("accept errno " + Libc.errno(cap));
                    }
                    try {
                        byte[] request = Libc.recvAll(c, 4096);
                        Libc.sendAll(c, handler.apply(request));
                    } finally {
                        Libc.close(c);
                    }
                }
            } catch (Throwable e) {
                failure.set(e);
            }
        });
        t.start();
        return new Server() {
            public String address() { return name; }
            public void join() throws Exception {
                t.join(20000);
                if (failure.get() != null) {
                    throw new AssertionError(failure.get());
                }
                assertTrue(!t.isAlive(), "server did not finish");
            }
            public void close() { Libc.close(fd); }
        };
    }

    private static List<String[]> protocol(String kind) throws IOException {
        return Res.lines("protocol.expected.tsv").stream().map(l -> l.split("\t", -1)).filter(p -> p[0].equals(kind)).toList();
    }

    /** What the Python scripted server answered: id 7 to CREATE_SESSION, the canned bytes to the SPACE key. */
    private static Function<byte[], byte[]> scripted(byte[] spaceResponse, List<String> log) {
        return request -> {
            log.add(HEX.formatHex(request));
            Map<Integer, List<Object>> f = Pb.decodeFields(request);
            long type = (Long) f.get(1).get(0);
            if (type == MozcClient.CREATE_SESSION) {
                return Pb.varint(1, 7);
            }
            if (type == MozcClient.SEND_KEY && Pb.decodeFields((byte[]) f.get(3).get(0)).containsKey(3)) {
                return spaceResponse;
            }
            return new byte[0];
        };
    }

    private void scenarios(boolean abstractNamespace, Path dir) throws Throwable {
        int n = 0;
        for (String[] sc : protocol("scenario")) {
            List<String> log = Collections.synchronizedList(new ArrayList<>());
            String[] expectedLog = sc[4].split(",");
            Function<byte[], byte[]> handler = scripted(HEX.parseHex(sc[2]), log);
            try (Server s = abstractNamespace
                    ? abstractServer("\0slmime-test-" + ProcessHandle.current().pid() + "-" + (n++), expectedLog.length, handler)
                    : pathServer(Files.createTempDirectory(dir, "s"), expectedLog.length, handler)) {
                MozcClient c = new MozcClient(s.address());
                long id = c.createSession();
                assertEquals(7, id);
                assertEquals(sc[3], c.convertKana(id, "きょう𠮷"), sc[1]);
                c.resetSession(id);
                c.deleteSession(id);
                s.join();
            }
            assertEquals(List.of(expectedLog), log, sc[1]);
        }
    }

    @Test void scenariosOverFileSocket(@TempDir Path dir) throws Throwable {
        scenarios(false, dir);
    }

    @Test void scenariosOverAbstractSocket(@TempDir Path dir) throws Throwable {
        scenarios(true, dir);
    }

    @Test void encodingsMatchPython() throws IOException {
        for (String[] e : protocol("encode")) {
            byte[] got = switch (e[1]) {
                case "delete_big" -> Pb.varint(1, MozcClient.DELETE_SESSION)
                        .length > 0 ? concat(Pb.varint(1, 2), Pb.varint(2, (1L << 63) + 5)) : null;
                case "varint300" -> Pb.varint(1, 300);
                default -> concat(Pb.varint(1, 3), Pb.varint(2, 7), Pb.submsg(3, new byte[0]));
            };
            assertEquals(e[2], HEX.formatHex(got), e[1]);
        }
    }

    private static byte[] concat(byte[]... parts) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        for (byte[] p : parts) {
            o.writeBytes(p);
        }
        return o.toByteArray();
    }

    @Test void findSocketSeesAbstractMozcName() throws Throwable {
        String name = "\0tmp/.mozc.slmimetest" + ProcessHandle.current().pid() + ".session";
        try (Server s = abstractServer(name, 0, r -> r)) {
            String found = MozcClient.findSocket(2.0);
            assertTrue(found.startsWith("\0tmp/.mozc.") && found.endsWith(".session"), found);
        }
    }

    /** A stateful fake: collects typed keys, answers the SPACE key with the fake-mozc.tsv table as one segment. */
    private static Function<byte[], byte[]> fakeMozc(Comparison.Converter table) {
        StringBuilder typed = new StringBuilder();
        return request -> {
            try {
                Map<Integer, List<Object>> f = Pb.decodeFields(request);
                long type = (Long) f.get(1).get(0);
                if (type == MozcClient.CREATE_SESSION) {
                    return Pb.varint(1, 7);
                }
                if (type == MozcClient.SEND_KEY) {
                    Map<Integer, List<Object>> key = Pb.decodeFields((byte[]) f.get(3).get(0));
                    if (key.containsKey(1)) {
                        typed.appendCodePoint(((Long) key.get(1).get(0)).intValue());
                        return new byte[0];
                    }
                    String converted = table.convert(typed.toString());
                    typed.setLength(0);
                    if (converted.equals(typed.toString()) || converted.isEmpty()) {
                        return new byte[0];
                    }
                    return Pb.bytes(5, Pb.bytes(2, Pb.bytes(4, converted.getBytes(StandardCharsets.UTF_8))));
                }
                return new byte[0];
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        };
    }

    /** The whole eval mozc sub-command through the operation class, against the stateful fake. */
    @Test void evalMozcSubCommandWritesPythonBytes(@TempDir Path dir) throws Throwable {
        // 7 usable rows: per row 3 + 1 (keys of the kana, SPACE) ... count the connections from the kana lengths
        int connections = 1 + 1; // create + delete
        for (String line : Res.lines("eval.tsv")) {
            String[] p = line.split("\t", 2);
            if (p.length != 2) {
                continue;
            }
            String kana = Py.strip(p[0]);
            String expected = Py.strip(p[1]);
            if (kana.isEmpty() || expected.isEmpty()) {
                continue;
            }
            connections += kana.codePointCount(0, kana.length()) + 1 + 1; // keys, SPACE, reset
        }
        Path tsv = dir.resolve("o.tsv");
        try (Server s = pathServer(dir, connections, fakeMozc(Res.table("fake-mozc.tsv")))) {
            int rc = new CompareSystemsOp().run(new String[] {"mozc", Res.str("eval.tsv"), "--socket", s.address(),
                    "--output", tsv.toString()});
            assertEquals(0, rc);
            s.join();
        }
        assertArrayEquals(Res.bytes("eval-mozc.expected.tsv"), Files.readAllBytes(tsv));
    }
}
