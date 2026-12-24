package io.github.theuntamed839.datastore4j.crash;

import java.io.IOException;

/** Thrown by {@link CrashFs} at the crash point and by every operation after it. */
public final class SimulatedCrashException extends IOException {
    public SimulatedCrashException() {
        super("simulated crash");
    }

    /** True if {@code t} or one of its causes is a simulated crash. */
    public static boolean isCausedBy(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof SimulatedCrashException) {
                return true;
            }
            for (Throwable s : c.getSuppressed()) {
                if (isCausedBy(s)) {
                    return true;
                }
            }
        }
        return false;
    }
}
