package dev.chunkloader.listeners;

import dev.chunkloader.ChunkLoader;
import dev.chunkloader.data.LoaderData;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.List;

public class PlayerListener implements Listener {

    private final ChunkLoader plugin;
    private static final MiniMessage MM = MiniMessage.miniMessage();

    // The material used as the chunk loader item (configurable)
    private Material getLoaderMaterial() {
        String mat = plugin.getConfig().getString("loader-material", "NETHER_STAR");
        try { return Material.valueOf(mat.toUpperCase()); }
        catch (IllegalArgumentException e) { return Material.NETHER_STAR; }
    }

    public PlayerListener(ChunkLoader plugin) {
        this.plugin = plugin;
    }

    /**
     * Right-click a block while holding the loader item = place a loader there.
     */
    @EventHandler(priority = EventPriority.NORMAL)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) return;

        Player player = event.getPlayer();
        ItemStack item = player.getInventory().getItemInMainHand();

        if (!isLoaderItem(item)) return;
        if (!player.hasPermission("chunkloader.place")) {
            player.sendMessage(MM.deserialize("<red>You don't have permission to place chunk loaders."));
            return;
        }

        Block block = event.getClickedBlock();
        if (block == null) return;

        event.setCancelled(true); // prevent normal block interaction

        int radius = plugin.getConfig().getInt("default-radius", 3);
        // Allow radius in item lore: "Radius: 5"
        if (item.hasItemMeta() && item.getItemMeta().hasLore()) {
            for (String line : item.getItemMeta().lore()) {
                String plain = MM.stripTags(line);
                if (plain.startsWith("Radius: ")) {
                    try { radius = Integer.parseInt(plain.substring(8).trim()); } catch (NumberFormatException ignored) {}
                }
            }
        }

        LoaderData loader = plugin.getLoaderManager().createLoader(player, block.getLocation(), radius);

        if (loader == null) {
            int max = plugin.getConfig().getInt("max-loaders-per-player", 3);
            player.sendMessage(MM.deserialize("<red>You've reached the maximum of <white>" + max + "</white> chunk loaders."));
            return;
        }

        int totalChunks = loader.getTotalChunks();
        player.sendMessage(MM.deserialize(
            "<gradient:#7B2FBE:#00C8FF>ChunkLoader</gradient> <dark_gray>│ " +
            "<green>Loader placed! Loading <white>" + totalChunks + "</white> chunks " +
            "(radius <white>" + radius + "</white>) in the background..."));

        // Consume one item if not in creative
        if (player.getGameMode() != org.bukkit.GameMode.CREATIVE) {
            item.setAmount(item.getAmount() - 1);
        }
    }

    /**
     * Breaking a block that has a loader on it removes the loader.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Player player  = event.getPlayer();
        Block  block   = event.getBlock();
        String worldName = block.getWorld().getName();

        // Check if any loader is at this exact block
        plugin.getLoaderManager().getLoadersInWorld(worldName).stream()
            .filter(l -> l.getBlockX() == block.getX()
                      && l.getBlockY() == block.getY()
                      && l.getBlockZ() == block.getZ())
            .findFirst()
            .ifPresent(loader -> {
                if (!loader.getOwnerUUID().equals(player.getUniqueId())
                        && !player.hasPermission("chunkloader.admin")) {
                    event.setCancelled(true);
                    player.sendMessage(MM.deserialize(
                        "<gradient:#7B2FBE:#00C8FF>ChunkLoader</gradient> <dark_gray>│ " +
                        "<red>That loader belongs to <white>" + loader.getOwnerName() + "</white>."));
                    return;
                }

                plugin.getLoaderManager().removeLoader(loader.getId());
                player.sendMessage(MM.deserialize(
                    "<gradient:#7B2FBE:#00C8FF>ChunkLoader</gradient> <dark_gray>│ " +
                    "<yellow>Loader removed. <gray>" + loader.getTotalChunks() + " chunks released."));
            });
    }

    private boolean isLoaderItem(ItemStack item) {
        if (item == null || item.getType() != getLoaderMaterial()) return false;
        if (!item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        // Must have the specific display name to avoid consuming regular nether stars
        return meta.hasDisplayName() &&
               MM.stripTags(meta.displayName().toString()).contains("Chunk Loader");
    }
}
