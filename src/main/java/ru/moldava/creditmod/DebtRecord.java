package ru.moldava.creditmod;

public final class DebtRecord {
    public String organization;
    public String itemId;
    public String kind;
    public long principal;
    public int loanSharePercent;
    public long amount;
    public long lastInterestDay;
    public long createdDay;
    public int collectorStage;
    public long lastCollectorNight;

    public DebtRecord() {}

    public DebtRecord(String organization, String itemId, String kind, long principal, long amount, long day) {
        this.organization = organization;
        this.itemId = itemId;
        this.kind = kind;
        this.principal = principal;
        this.amount = amount;
        this.lastInterestDay = day;
        this.createdDay = day;
        this.collectorStage = 0;
    }
}
