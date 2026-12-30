package net.lipkau.binnacle.probe;

/**
 * Limits how often one setting may be written to the timeline. A few changes go through at once, so that a call or a new
 * station is complete. One that keeps changing, such as the speed, gets an entry every few seconds for as long as it
 * does. Free of Android classes so it can be tested on a JVM.
 */
final class Pace {
    static final int BURST = 20;
    static final long EVERY_MS = 5_000;

    private long credit = BURST * EVERY_MS;
    private long countedAt;
    private int held;

    /** True if the newest value was held back and still has to be written. */
    boolean waiting() {
        return held > 0;
    }

    /**
     * Asks to write the current value, either because it just changed or because it is {@link #waiting}. Returns how many
     * changes before it were left out, or -1 if it has to wait.
     */
    int next(long now, boolean changed) {
        if (changed) held++;
        credit = Math.min(BURST * EVERY_MS, credit + now - countedAt);
        countedAt = now;
        if (credit < EVERY_MS) return -1;
        credit -= EVERY_MS;
        int before = held - 1;
        held = 0;
        return before;
    }
}
