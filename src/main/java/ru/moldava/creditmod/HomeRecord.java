package ru.moldava.creditmod;

public final class HomeRecord {
    public String name;
    public String dimension;
    public int minX, minY, minZ;
    public int maxX, maxY, maxZ;

    public HomeRecord() {}

    public HomeRecord(String name, String dimension, int x1, int y1, int z1, int x2, int y2, int z2) {
        this.name = name;
        this.dimension = dimension;
        this.minX = Math.min(x1, x2);
        this.minY = Math.min(y1, y2);
        this.minZ = Math.min(z1, z2);
        this.maxX = Math.max(x1, x2);
        this.maxY = Math.max(y1, y2);
        this.maxZ = Math.max(z1, z2);
    }

    public long getVolume() {
        return (long)(maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
    }
}
