package dev.chunkloader.managers;

import dev.chunkloader.ChunkLoader;
import dev.chunkloader.data.LoaderData;
import io.papermc.paper.chunk.system.scheduling.ChunkHolderManager;
import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

public class LoaderManager {

    private final ChunkLoader plugin;

    // id → loader
    private final Map<UUID, LoaderData> loaders = new ConcurrentHashMap<>();
    // world → set of active chunk ticket keys, for fast dedup
    private final Map<String, Set<Long>> activeTickets = new ConcurrentHashMap<>();

    private final File dataFile;
    private static final String LOADERS_KEY = "loaders";

    public LoaderManager(ChunkLoader plugin) {
        this.plugin   = plugin;
        this.dataFile = new File(plugin.getDataFolder(), "loaders.yml");
    }

    // ── Public API ────────────────────────────────────────────────────────────

    /**
     * Place a new chunk loader at the given location.
     * Immediately begins loading all chunks in the radius asynchronously.
     */
    public LoaderData createLoader(Player owner, Location loc, int radius) {
        int maxRadius  = plugin.getConfig().getInt("max-radius", 8);
        int maxLoaders = plugin.getConfig().getInt("max-loaders-per-player", 3);

        if (radius > maxRadius) radius = maxRadius;

        long owned = loaders.values().stream()
            .filter(l -> l.getOwnerUUID().equals(owner.getUniqueId()) && l.isActive())
            .count();

        if (owned >= maxLoaders && !owner.hasPermission("chunkloader.bypass")) {
            return null; // caller should inform player
        }

        LoaderData data = new LoaderData(
            UUID.randomUUID(),
            owner.getUniqueId(),
            owner.getName(),
            loc.getWorld().getName(),
            loc.getBlockX(),
            loc.getBlockY(),
            loc.getBlockZ(),
            radius
        );
        data.rebuildManagedChunks();
        loaders.put(data.getId(), data);
        applyTickets(data);
        saveAll();
        return data;
    }

    /**
     * Remove a loader by ID. Releases all tickets it held.
     */
    public boolean removeLoader(UUID id) {
        LoaderData data = loaders.remove(id);
        if (data == null) return false;
        releaseTickets(data);
        saveAll();
        return true;
    }

    /**
     * Toggle a loader on/off without destroying it.
     */
    public void setActive(UUID id, boolean active) {
        LoaderData data = loaders.get(id);
        if (data == null) return;
        data.setActive(active);
        if (active) applyTickets(data);
        else        releaseTickets(data);
        saveAll();
    }

    public Collection<LoaderData> getAll()             { return loaders.values(); }
    public LoaderData getLoader(UUID id)               { return loaders.get(id); }
    public int getLoaderCount()                        { return loaders.size(); }

    public List<LoaderData> getLoadersForPlayer(UUID playerUUID) {
        return loaders.values().stream()
            .filter(l -> l.getOwnerUUID().equals(playerUUID))
            .sorted(Comparator.comparingLong(LoaderData::getCreatedAt))
            .toList();
    }

    public List<LoaderData> getLoadersInWorld(String world) {
        return loaders.values().stream()
            .filter(l -> l.getWorldName().equals(world))
            .toList();
    }

    // ── Ticket management ─────────────────────────────────────────────────────

    /**
     * Apply chunk-loading tickets for all chunks this loader covers.
     *
     * Strategy for maximum speed (DonutSMP-style):
     *  1. Sort chunks by spiral order from centre outward — this ensures the
     *     chunks closest to the loader block are prioritised first, meaning
     *     the "important" area is usable ASAP.
     *  2. Use Paper's addTicket(PLUGIN) which is the fastest ticket type —
     *     it does NOT require a player nearby and persists across restarts
     *     (unlike FORCED_LOAD on standard Paper).
     *  3. Batch in groups of 50 per tick to avoid a server freeze on large
     *     radius loaders. Each batch is scheduled with a 1-tick delay.
     */
    private void applyTickets(LoaderData data) {
        World world = Bukkit.getWorld(data.getWorldName());
        if (world == null) return;

        Set<Long> worldTickets = activeTickets.computeIfAbsent(
            data.getWorldName(), k -> ConcurrentHashMap.newKeySet());

        // Build spiral-ordered chunk list
        List<int[]> chunks = spiralOrder(data.getChunkX(), data.getChunkZ(), data.getRadius());

        int batchSize = plugin.getConfig().getInt("batch-size", 50);
        int batchDelay = plugin.getConfig().getInt("batch-delay-ticks", 1);

        int totalBatches = (int) Math.ceil((double) chunks.size() / batchSize);

        for (int b = 0; b < totalBatches; b++) {
            final int batchIndex = b;
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (!data.isActive()) return;

                int start = batchIndex * batchSize;
                int end   = Math.min(start + batchSize, chunks.size());
                int loaded = 0;

                for (int i = start; i < end; i++) {
                    int cx = chunks.get(i)[0];
                    int cz = chunks.get(i)[1];
                    long key = LoaderData.chunkKey(cx, cz);

                    if (worldTickets.add(key)) {
                        // PLUGIN ticket type — persistent, no player needed
                        world.addPluginChunkTicket(cx, cz, plugin);
                        loaded++;
                    }
                }

                data.incrementChunksLoaded(loaded);
            }, (long) batchIndex * batchDelay);
        }
    }

    /**
     * Release all chunk tickets for this loader.
     * Only releases tickets not held by another loader in the same world.
     */
    private void releaseTickets(LoaderData data) {
        World world = Bukkit.getWorld(data.getWorldName());
        if (world == null) return;

        // Collect all chunks still needed by OTHER active loaders in this world
        Set<Long> stillNeeded = new HashSet<>();
        for (LoaderData other : loaders.values()) {
            if (other.getId().equals(data.getId())) continue;
            if (!other.getWorldName().equals(data.getWorldName())) continue;
            if (!other.isActive()) continue;
            stillNeeded.addAll(other.getManagedChunks());
        }

        Set<Long> worldTickets = activeTickets.get(data.getWorldName());

        for (long key : data.getManagedChunks()) {
            if (!stillNeeded.contains(key)) {
                // Safe to release — no other loader covers this chunk
                int cx = (int) (key & 0xFFFFFFFFL);
                int cz = (int) (key >>> 32);
                world.removePluginChunkTicket(cx, cz, plugin);
                if (worldTickets != null) worldTickets.remove(key);
            }
        }
    }

    /**
     * Generates chunk coordinates in a spiral pattern outward from the centre.
     * This ensures inner chunks (closest to the loader) are loaded first.
     */
    private List<int[]> spiralOrder(int centerX, int centerZ, int radius) {
        List<int[]> result = new ArrayList<>();
        // Layer 0 = just the centre; layer N = ring at distance N
        for (int layer = 0; layer <= radius; layer++) {
            if (layer == 0) {
                result.add(new int[]{centerX, centerZ});
                continue;
            }
            // Top edge
            for (int x = -layer; x <= layer; x++)
                result.add(new int[]{centerX + x, centerZ - layer});
            // Right edge
            for (int z = -layer + 1; z <= layer; z++)
                result.add(new int[]{centerX + layer, centerZ + z});
            // Bottom edge
            for (int x = layer - 1; x >= -layer; x--)
                result.add(new int[]{centerX + x, centerZ + layer});
            // Left edge
            for (int z = layer - 1; z >= -layer + 1; z--)
                result.add(new int[]{centerX - layer, centerZ + z});
        }
        return result;
    }

    // ── Persistence ───────────────────────────────────────────────────────────

    public void loadAll() {
        if (!dataFile.exists()) return;
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(dataFile);
        if (!cfg.isConfigurationSection(LOADERS_KEY)) return;

        for (String key : cfg.getConfigurationSection(LOADERS_KEY).getKeys(false)) {
            String path = LOADERS_KEY + "." + key + ".";
            try {
                UUID id        = UUID.fromString(key);
                UUID owner     = UUID.fromString(cfg.getString(path + "owner-uuid"));
                String name    = cfg.getString(path + "owner-name", "Unknown");
                String world   = cfg.getString(path + "world");
                int bx         = cfg.getInt(path + "x");
                int by         = cfg.getInt(path + "y");
                int bz         = cfg.getInt(path + "z");
                int radius     = cfg.getInt(path + "radius", 3);
                boolean active = cfg.getBoolean(path + "active", true);
                long created   = cfg.getLong(path + "created", System.currentTimeMillis());
                long loaded    = cfg.getLong(path + "chunks-loaded", 0);

                LoaderData data = new LoaderData(id, owner, name, world, bx, by, bz, radius);
                data.setActive(active);
                data.setCreatedAt(created);
                data.setChunksLoaded(loaded);
                data.rebuildManagedChunks();
                loaders.put(id, data);

                if (active) applyTickets(data);

            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "Failed to load loader " + key + ": " + e.getMessage());
            }
        }

        plugin.getLogger().info("Loaded " + loaders.size() + " chunk loaders from disk.");
    }

    public void saveAll() {
        YamlConfiguration cfg = new YamlConfiguration();

        for (LoaderData data : loaders.values()) {
            String path = LOADERS_KEY + "." + data.getId() + ".";
            cfg.set(path + "owner-uuid",    data.getOwnerUUID().toString());
            cfg.set(path + "owner-name",    data.getOwnerName());
            cfg.set(path + "world",         data.getWorldName());
            cfg.set(path + "x",             data.getBlockX());
            cfg.set(path + "y",             data.getBlockY());
            cfg.set(path + "z",             data.getBlockZ());
            cfg.set(path + "radius",        data.getRadius());
            cfg.set(path + "active",        data.isActive());
            cfg.set(path + "created",       data.getCreatedAt());
            cfg.set(path + "chunks-loaded", data.getChunksLoaded());
        }

        try {
            if (!plugin.getDataFolder().exists()) plugin.getDataFolder().mkdirs();
            cfg.save(dataFile);
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Failed to save loaders: " + e.getMessage());
        }
    }
}
