package com.github.oogasawa.slmime.dataprocessing.prod.comparesystems;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Anthy through libanthyinput.so.0 with the Foreign Function and Memory API (port of eval_anthy.py). */
public final class Anthy implements AutoCloseable {
    /** Value of Anthy's UTF-8 encoding constant for {@code anthy_context_set_encoding}. */
    private static final int ANTHY_UTF8_ENCODING = 2;
    /** Size in bytes of the buffer that receives one segment's text. */
    private static final int BUFFER_SIZE = 1024;

    /** Arena that keeps the loaded library alive. */
    private final Arena arena = Arena.ofShared();
    /** Downcall handle of {@code anthy_set_string}. */
    private final MethodHandle setString;
    /** Downcall handle of {@code anthy_get_stat}. */
    private final MethodHandle getStat;
    /** Downcall handle of {@code anthy_get_segment}. */
    private final MethodHandle getSegment;
    /** The Anthy conversion context. */
    private final MemorySegment ctx;

    /** Port of the module-level setup: load, anthy_init, create a context and set UTF-8. */
    public Anthy() {
        try {
            Linker linker = Linker.nativeLinker();
            SymbolLookup lib = SymbolLookup.libraryLookup("libanthyinput.so.0", arena);
            MethodHandle init = down(linker, lib, "anthy_init", FunctionDescriptor.of(ValueLayout.JAVA_INT));
            MethodHandle create = down(linker, lib, "anthy_create_context", FunctionDescriptor.of(ValueLayout.ADDRESS));
            MethodHandle setEncoding = down(linker, lib, "anthy_context_set_encoding",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            setString = down(linker, lib, "anthy_set_string",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            getStat = down(linker, lib, "anthy_get_stat",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            getSegment = down(linker, lib, "anthy_get_segment", FunctionDescriptor.of(ValueLayout.JAVA_INT,
                    ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            int rc = (int) init.invokeExact();
            ctx = (MemorySegment) create.invokeExact();
            rc = (int) setEncoding.invokeExact(ctx, ANTHY_UTF8_ENCODING);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /** Looks up a function in the library and binds it as a downcall handle. */
    private static MethodHandle down(Linker linker, SymbolLookup lib, String name, FunctionDescriptor fd) {
        return linker.downcallHandle(lib.find(name).orElseThrow(() -> new IllegalStateException("libanthyinput: " + name)), fd);
    }

    /** Converts a kana string with Anthy: the first candidate of every segment, joined. */
    public String convert(String kana) {
        try (Arena a = Arena.ofConfined()) {
            byte[] utf8 = kana.getBytes(StandardCharsets.UTF_8);
            MemorySegment in = a.allocate(utf8.length + 1L);
            MemorySegment.copy(utf8, 0, in, ValueLayout.JAVA_BYTE, 0, utf8.length);
            int rc = (int) setString.invokeExact(ctx, in);

            MemorySegment stat = a.allocate(ValueLayout.JAVA_INT);
            rc = (int) getStat.invokeExact(ctx, stat);
            int nrSegment = stat.get(ValueLayout.JAVA_INT, 0);

            StringBuilder result = new StringBuilder();
            // One buffer for the whole call, as in Python: a failed call leaves the previous text in it.
            MemorySegment buf = a.allocate(BUFFER_SIZE);
            buf.fill((byte) 0);
            for (int i = 0; i < nrSegment; i++) {
                rc = (int) getSegment.invokeExact(ctx, i, 0, buf, BUFFER_SIZE);
                result.append(cString(buf));
            }
            return result.toString();
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /** Python's {@code buf.value.decode("utf-8")}: up to the first NUL, strict. */
    private static String cString(MemorySegment buf) {
        byte[] all = buf.toArray(ValueLayout.JAVA_BYTE);
        int n = 0;
        while (n < all.length && all[n] != 0) {
            n++;
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(all, 0, n)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("UnicodeDecodeError: " + e, e);
        }
    }

    /** Does nothing: like the Python original, the context is never released (the process ends right after). */
    @Override
    public void close() {
        // Nothing to release.
    }
}
