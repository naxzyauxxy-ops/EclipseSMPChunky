package dev.chunkloader.data;

import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public class LoaderData {

    private final UUID id;
    private final UUID ownerUUID;
    private final String ownerName;
    private final String worldName;
    private final int blockX;
    private final int blockY;
    private final int blockZ;
    private final int chunkX;
    private final int chunkZ;
    private int radius;
    private boolean active;
    private long createdAt;
    private long chunksLoaded;

    // The set of chunk keys (encoded as long) this loader is responsible for
    private final Set<Long> managedChunks = new HashSet<>();

    public LoaderData(UUID id, UUID ownerUUID, String ownerName,
                      String worldName, int blockX, int blockY, int blockZ, int radius) {
        this.id         = id;
        this.ownerUUID  = ownerUUID;
        this.ownerName  = ownerName;
        this.worldName  = worldName;
        this.blockX     = blockX;
        this.blockY     = blockY;
        this.blockZ     = blockZ;
        this.chunkX     = blockX >> 4;
        this.chunkZ     = blockZ >> 4;
        this.radius     = radius;
        this.active     = true;
        this.createdAt  = System.currentTimeMillis();
        this.chunksLoaded = 0;
    }

    // Encode a chunk coordinate pair as a single long for fast set lookups
    public static long chunkKey(int cx, int cz) {
        return ((long) cx & 0xFFFFFFFFL) | (((long) cz & 0xFFFFFFFFL) << 32);
    }

    public void rebuildManagedChunks() {
        managedChunks.clear();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                managedChunks.add(chunkKey(chunkX + dx, chunkZ + dz));
            }
        }
    }

    public int getTotalChunks() {
        int side = radius * 2 + 1;
        return side * side;
    }

    // ── Getters ──────────────────────────────────────────────────────────────
    public UUID getId()           { return id; }
    public UUID getOwnerUUID()    { return ownerUUID; }
    public String getOwnerName()  { return ownerName; }
    public String getWorldName()  { return worldName; }
    public int getBlockX()        { return blockX; }
    public int getBlockY()        { return blockY; }
    public int getBlockZ()        { return blockZ; }
    public int getChunkX()        { return chunkX; }
    public int getChunkZ()        { return chunkZ; }
    public int getRadius()        { return radius; }
    public boolean isActive()     { return active; }
    public long getCreatedAt()    { return createdAt; }
    public long getChunksLoaded() { return chunksLoaded; }
    public Set<Long> getManagedChunks() { return managedChunks; }

    public void setRadius(int r)       { this.radius = r; rebuildManagedChunks(); }
    public void setActive(boolean b)   { this.active = b; }
    public void setCreatedAt(long t)   { this.createdAt = t; }
    public void setChunksLoaded(long c){ this.chunksLoaded = c; }
    public void incrementChunksLoaded(int n) { this.chunksLoaded += n; }
}
