package com.github.oogasawa.slmime.dataprocessing.prod.comparesystems;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Client for mozc_server (port of {@code MozcClient} in eval_mozc.py): one fresh connection per command, the
 * request is raw protobuf followed by a write shutdown, the response is read until the server closes.
 */
public final class MozcClient {
    /** Mozc command type: create a session. */
    static final int CREATE_SESSION = 1;
    /** Mozc command type: delete a session. */
    static final int DELETE_SESSION = 2;
    /** Mozc command type: send a key event. */
    static final int SEND_KEY = 3;
    /** Mozc command type: send a session command. */
    static final int SEND_COMMAND = 5;
    /** Mozc special key code for the space key. */
    static final int SPACE = 4;
    /** Number of bytes read per receive call (Mozc's IPC response size). */
    static final int IPC_RESPONSESIZE = 16 * 8192;

    /** Socket path of the server; a leading NUL means the Linux abstract namespace. */
    private final String socketPath;

    /** Creates a client for the mozc_server listening on the given socket path. */
    public MozcClient(String socketPath) {
        this.socketPath = socketPath;
    }

    /** Sends one command on a fresh connection and returns the raw response. */
    byte[] call(byte[] command) throws IOException {
        int fd = Libc.socket();
        try {
            Libc.connect(fd, socketPath);
            Libc.sendAll(fd, command);
            Libc.shutdownWrite(fd);
            return Libc.recvAll(fd, IPC_RESPONSESIZE);
        } finally {
            Libc.close(fd);
        }
    }

    private static byte[] concat(byte[]... parts) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.writeBytes(p);
        }
        return out.toByteArray();
    }

    /**
     * Port of {@code convert_kana}: types the kana, presses space and returns the committed result, else the joined
     * preedit segments, else the input kana unchanged.
     */
    public String convertKana(long sessionId, String kana) throws IOException {
        for (int cp : Py.cps(kana)) {
            sendKey(sessionId, cp, 0);
        }
        Map<Integer, List<Object>> output = sendKey(sessionId, 0, SPACE);

        Object resultBytes = Pb.first(output, 4);
        if (truthy(resultBytes)) {
            Object value = Pb.first(Pb.decodeFields((byte[]) resultBytes), 2);
            if (truthy(value)) {
                return utf8(value);
            }
        }
        Object preeditBytes = Pb.first(output, 5);
        if (truthy(preeditBytes)) {
            Map<Integer, List<Object>> preedit = Pb.decodeFields((byte[]) preeditBytes);
            List<Object> segments = preedit.getOrDefault(2, List.of());
            List<String> parts = new ArrayList<>();
            for (Object seg : segments) {
                Object value = Pb.first(Pb.decodeFields((byte[]) seg), 4);
                if (truthy(value)) {
                    parts.add(utf8(value));
                }
            }
            if (!parts.isEmpty()) {
                return String.join("", parts);
            }
        }
        return kana;
    }

    /** Creates a Mozc session and returns its id (0 if the response has none). */
    public long createSession() throws IOException {
        byte[] resp = call(Pb.varint(1, CREATE_SESSION));
        Object id = Pb.first(Pb.decodeFields(resp), 1);
        return id == null ? 0 : (Long) id;
    }

    /** Deletes the given Mozc session. */
    public void deleteSession(long sessionId) throws IOException {
        call(concat(Pb.varint(1, DELETE_SESSION), Pb.varint(2, sessionId)));
    }

    /** Port of {@code _find_socket}: the abstract socket of a running mozc_server, found in /proc/net/unix. */
    public static String findSocket(double timeoutSeconds) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + (long) (timeoutSeconds * 1e9);
        while (System.nanoTime() < deadline) {
            try {
                String text = new String(Files.readAllBytes(Path.of("/proc/net/unix")), StandardCharsets.UTF_8);
                for (String line : text.split("\n", -1)) {
                    String[] parts = line.trim().isEmpty() ? new String[0] : line.trim().split("\\s+");
                    if (parts.length >= 8) {
                        String path = parts[7];
                        if (path.startsWith("@tmp/.mozc.") && path.endsWith(".session")) {
                            return "\0" + path.substring(1);
                        }
                    }
                }
            } catch (IOException e) {
                // like Python's "except OSError: pass"
            }
            Thread.sleep(200);
        }
        throw new IllegalStateException("mozc_server socket not found. Is mozc_server running?");
    }

    /** Port of {@code reset_session}: sends the session command that clears the session's state. */
    public void resetSession(long sessionId) throws IOException {
        byte[] sessionCmd = Pb.varint(1, 1);
        call(concat(Pb.varint(1, SEND_COMMAND), Pb.varint(2, sessionId), Pb.submsg(4, sessionCmd)));
    }

    /** Port of {@code send_key}: sends a key (and/or special key) and returns the decoded output fields. */
    Map<Integer, List<Object>> sendKey(long sessionId, int keyCode, int specialKey) throws IOException {
        byte[] keyEvent = new byte[0];
        if (keyCode != 0) {
            keyEvent = concat(keyEvent, Pb.varint(1, keyCode));
        }
        if (specialKey != 0) {
            keyEvent = concat(keyEvent, Pb.varint(3, specialKey));
        }
        byte[] input = concat(Pb.varint(1, SEND_KEY), Pb.varint(2, sessionId), Pb.submsg(3, keyEvent));
        return Pb.decodeFields(call(input));
    }

    /** Python truthiness of a decoded field value: not null, not empty bytes, not zero. */
    private static boolean truthy(Object o) {
        return o != null && !(o instanceof byte[] b && b.length == 0) && !(o instanceof Long l && l == 0);
    }

    /** Strictly decodes a length-delimited field value as UTF-8. */
    private static String utf8(Object value) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap((byte[]) value)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("UnicodeDecodeError: " + e, e);
        }
    }
}
