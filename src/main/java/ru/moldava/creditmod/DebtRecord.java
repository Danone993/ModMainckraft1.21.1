package ru.moldava.creditmod;

public final class DebtRecord {
    public String organization;
    public String itemId;
    public String kind;
    public long principal;
    public long amount;
    public long lastInterestDay;

    public DebtRecord() {}

    public DebtRecord(String organization, String itemId, String kind, long principal, long amount, long day) {
        this.organization = organization;
        this.itemId = itemId;
        this.kind = kind;
        this.principal = principal;
        this.amount = amount;
        this.lastInterestDay = day;
    }
}
