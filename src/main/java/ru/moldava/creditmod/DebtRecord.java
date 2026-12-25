package ru.moldava.creditmod;

public final class DebtRecord {
    public String itemId;
    public long principal;
    public long amount;
    public long lastInterestDay;

    public DebtRecord() {}

    public DebtRecord(String itemId, long principal, long amount, long day) {
        this.itemId = itemId;
        this.principal = principal;
        this.amount = amount;
        this.lastInterestDay = day;
    }
}
