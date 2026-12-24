package com.pellerex.api.telemetry;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import java.util.Map;

/**
 * Cuts a value that is too long to be sent to the node collector. The collector takes at most 4 MB in
 * one call and refuses a larger one whole, so one burst of errors with long stacks would lose every
 * line of the call just when they matter. Two limits together keep a call under it: at most 50 records
 * in one call (opentelemetry.properties), and here the length of each value. They are the same in
 * every API template (plan step 1534, decided 25 Dec 2026).
 *
 * <p>Lengths are in bytes as sent, which is UTF-8. A cut value ends in {@link #ENDING}, inside its
 * limit, and is never cut inside a character.
 */
final class ValueCutter {

    /** The most bytes of a line's text, and of an exception's stack. */
    static final int LONGEST_TEXT = 32_768;

    /** The most bytes of any other one value. */
    static final int LONGEST_OTHER_VALUE = 4_096;

    /** What a cut value ends in. */
    private static final String ENDING = "[cut]";

    /** An exception's stack, OpenTelemetry's own name for it. */
    static final AttributeKey<String> EXCEPTION_STACKTRACE = AttributeKey.stringKey("exception.stacktrace");

    /** The most bytes one char of a Java string takes in UTF-8. */
    private static final int MOST_BYTES_OF_A_CHAR = 3;

    private ValueCutter() {}

    /** The text itself when it is no longer than the limit, else its start, with the ending. */
    static String cut(String text, int longest) {
        // Nearly every value is this short, and needs no counting
        if (text.length() <= longest / MOST_BYTES_OF_A_CHAR) {
            return text;
        }

        int bytes = 0;
        int keptLength = 0;
        for (int index = 0; index < text.length(); ) {
            int character = text.codePointAt(index);
            bytes += bytesOf(character);
            if (bytes > longest) {
                return text.substring(0, keptLength) + ENDING;
            }
            index += Character.charCount(character);
            if (bytes <= longest - ENDING.length()) {
                keptLength = index;
            }
        }
        return text;
    }

    /**
     * The attributes themselves when none is too long, else a copy with each long one cut. A list is
     * one value: a long one is sent as its text, cut.
     */
    static Attributes cut(Attributes attributes) {
        AttributesBuilder cut = null;
        for (Map.Entry<AttributeKey<?>, Object> attribute : attributes.asMap().entrySet()) {
            AttributeKey<?> key = attribute.getKey();
            String value = attribute.getValue().toString();
            String kept = cut(value, key.equals(EXCEPTION_STACKTRACE) ? LONGEST_TEXT : LONGEST_OTHER_VALUE);
            if (kept.equals(value)) {
                continue;
            }
            if (cut == null) {
                cut = attributes.toBuilder();
            }
            cut.remove(key).put(key.getKey(), kept);
        }
        return cut == null ? attributes : cut.build();
    }

    /**
     * Half of a character pair is sent as one question mark and counted as three bytes, so a text that
     * holds one is cut a little sooner.
     */
    private static int bytesOf(int character) {
        if (character < 0x80) {
            return 1;
        }
        if (character < 0x800) {
            return 2;
        }
        return character < 0x10000 ? 3 : 4;
    }
}
