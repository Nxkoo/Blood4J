package dev.nxkoo.blood;

/** Snapshot of one recoverable native failure, independent of the thread's next call. */
public final class BloodTrapException extends RuntimeException {
    private final String symbol;
    private final int code;

    BloodTrapException(String symbol, int code, String detail) {
        super(symbol + " [Blood trap " + code + "]: " + detail);
        this.symbol = symbol;
        this.code = code;
    }

    public String symbol() { return symbol; }
    public int code() { return code; }
}
