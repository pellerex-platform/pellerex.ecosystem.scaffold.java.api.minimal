package com.pellerex.loglinesapp;

import java.util.stream.IntStream;

/** Gives an exception a stack longer than one value may be as it is sent to the node collector. */
public final class LongStack {

    /** The least characters the stack has when it is written out. */
    public static final int CHARACTERS = 40_000;

    /** The least characters one frame below takes when it is written out. */
    private static final int CHARACTERS_OF_A_FRAME = 72;

    private static final StackTraceElement[] FRAMES = IntStream.rangeClosed(0, CHARACTERS / CHARACTERS_OF_A_FRAME)
            .mapToObj(frame -> new StackTraceElement("com.example.orders.OrderRepository", "readOrder" + frame, "OrderRepository.java", frame + 1))
            .toArray(StackTraceElement[]::new);

    private LongStack() {}

    static <E extends Throwable> E on(E exception) {
        exception.setStackTrace(FRAMES);
        return exception;
    }
}
