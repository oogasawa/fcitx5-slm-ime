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

/**
 * Anthy through libanthyinput.so.0 with the Foreign Function and Memory API (port of eval_anthy.py).
 *
 * <p>The {@code eval-anthy} command creates one instance and converts all the samples with it. The context of Anthy
 * is shared by the calls, so an instance must be used by one thread at a time. The library must be installed on the
 * machine; the constructor fails otherwise.
 */
public final class Anthy implements AutoCloseable {
    /** Value of Anthy's UTF-8 encoding constant for {@code anthy_context_set_encoding}. */
    private static final int ANTHY_UTF8_ENCODING = 2;
    /**
     * Size in bytes of the buffer that receives one segment's text. A segment whose text does not fit makes Anthy
     * return a failure, which {@link #requireSuccess} reports. Chosen by hand; no measurement is recorded.
     */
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

    /**
     * Port of the module-level setup: load, anthy_init, create a context and set UTF-8.
     *
     * @throws IllegalStateException if the library or a function is missing, or a function of Anthy fails
     */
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
            requireSuccess("anthy_init", (int) init.invokeExact());
            ctx = (MemorySegment) create.invokeExact();
            if (ctx.equals(MemorySegment.NULL)) {
                throw new IllegalStateException("anthy_create_context failed");
            }
            int encoding = (int) setEncoding.invokeExact(ctx, ANTHY_UTF8_ENCODING);
            if (encoding != ANTHY_UTF8_ENCODING) {
                throw new IllegalStateException("anthy_context_set_encoding left the encoding " + encoding);
            }
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /** Does nothing: like the Python original, the context is never released (the process ends right after). */
    @Override
    public void close() {
        // Nothing to release.
    }

    /**
     * Converts a kana string with Anthy: the first candidate of every segment, joined.
     *
     * @param kana the kana to convert
     * @return the converted text
     * @throws IllegalArgumentException if Anthy gives text that is not valid UTF-8
     * @throws IllegalStateException if a function of Anthy reports a failure
     */
    public String convert(String kana) {
        try (Arena a = Arena.ofConfined()) {
            byte[] utf8 = kana.getBytes(StandardCharsets.UTF_8);
            MemorySegment in = a.allocate(utf8.length + 1L);
            MemorySegment.copy(utf8, 0, in, ValueLayout.JAVA_BYTE, 0, utf8.length);
            requireSuccess("anthy_set_string", (int) setString.invokeExact(ctx, in));

            MemorySegment stat = a.allocate(ValueLayout.JAVA_INT);
            requireSuccess("anthy_get_stat", (int) getStat.invokeExact(ctx, stat));
            int nrSegment = stat.get(ValueLayout.JAVA_INT, 0);

            StringBuilder result = new StringBuilder();
            MemorySegment buf = a.allocate(BUFFER_SIZE);
            for (int i = 0; i < nrSegment; i++) {
                requireSuccess("anthy_get_segment", (int) getSegment.invokeExact(ctx, i, 0, buf, BUFFER_SIZE));
                result.append(cString(buf));
            }
            return result.toString();
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /**
     * Decodes the text in a buffer as Python's {@code buf.value.decode("utf-8")} does: up to the first NUL, strict.
     *
     * @param buf the buffer
     * @return the text
     * @throws IllegalArgumentException if the bytes are not valid UTF-8, with the text of Python's
     *                                  {@code UnicodeDecodeError}
     */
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

    /**
     * Refuses the result of a function of Anthy that failed, which would otherwise count as an answer of Anthy.
     *
     * @param function the name of the function, for the message
     * @param rc what the function returned; negative when it failed
     * @throws IllegalStateException if {@code rc} is negative
     */
    static void requireSuccess(String function, int rc) {
        if (rc < 0) {
            throw new IllegalStateException(function + " failed: " + rc);
        }
    }

    /**
     * Looks up a function in the library and binds it as a downcall handle.
     *
     * @param linker the native linker
     * @param lib    the loaded library
     * @param name   the name of the function
     * @param fd     the signature of the function
     * @return the handle
     * @throws IllegalStateException if the library has no such function
     */
    private static MethodHandle down(Linker linker, SymbolLookup lib, String name, FunctionDescriptor fd) {
        return linker.downcallHandle(lib.find(name).orElseThrow(() -> new IllegalStateException("libanthyinput: " + name)), fd);
    }
}
