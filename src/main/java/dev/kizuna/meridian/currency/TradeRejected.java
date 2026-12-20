package dev.kizuna.meridian.currency;

public final class TradeRejected extends RuntimeException {
    public enum Reason { FUNDS, CHANGE, SPACE, GOODS, STALE, OPERATION_CONFLICT }

    /** 哪一方的背囊放不下；只有 {@link CurrencyService#quote} 报 SPACE 时会查明，别处是 UNKNOWN。 */
    public enum Full { UNKNOWN, PAYER, PAYEE }

    private final Reason reason;
    private final Full full;

    TradeRejected(Reason reason) {
        this(reason, Full.UNKNOWN);
    }

    TradeRejected(Reason reason, Full full) {
        super(reason.name());
        this.reason = reason;
        this.full = full;
    }

    public Reason reason() {
        return reason;
    }

    /** 收不下时是谁的背囊满了，好让回绝话说对人。两边都满时算收款方。 */
    public Full full() {
        return full;
    }
}
