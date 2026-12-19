package com.slyph.clovercheck.listener;

import com.slyph.clovercheck.chat.CheckChatService;
import net.kyori.adventure.text.Component;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.logging.Level;

// Cardboard 26.2–26.4 dispatches the Bukkit chat event instead of Paper's AsyncChatEvent.
@SuppressWarnings("deprecation")
public final class LegacyCheckChatBridge implements Listener {
    private final JavaPlugin plugin;
    private final CheckChatService chat;

    public LegacyCheckChatBridge(JavaPlugin plugin, CheckChatService chat) {
        this.plugin = plugin;
        this.chat = chat;
    }

    public boolean register() {
        try {
            plugin.getServer().getPluginManager().registerEvents(this, plugin);
            for (RegisteredListener listener : AsyncPlayerChatEvent.getHandlerList().getRegisteredListeners()) {
                if (listener.getPlugin() == plugin && listener.getListener() == this) return true;
            }
        } catch (RuntimeException | LinkageError exception) {
            plugin.getLogger().log(Level.SEVERE, "Failed to register CloverCheck Cardboard chat bridge.", exception);
        }
        return false;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent event) {
        if (chat.intercept(event.getPlayer().getUniqueId(), Component.text(event.getMessage()))) {
            event.setCancelled(true);
        }
    }
}
