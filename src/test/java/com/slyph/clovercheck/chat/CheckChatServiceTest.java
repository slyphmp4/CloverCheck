package com.slyph.clovercheck.chat;

import com.slyph.clovercheck.service.CheckSessionService;
import com.slyph.clovercheck.service.MessageService;
import com.slyph.clovercheck.session.CheckSession;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class CheckChatServiceTest {
    @Test
    void queuedPrivateMessageStaysPrivateWhenModeratorLosesAccess(@TempDir Path directory) throws Exception {
        try (var source = getClass().getResourceAsStream("/chat.yml")) {
            Files.copy(source, directory.resolve("chat.yml"));
        }
        var plugin = mock(JavaPlugin.class);
        when(plugin.getDataFolder()).thenReturn(directory.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.isEnabled()).thenReturn(true);
        var checks = mock(CheckSessionService.class);
        var messages = mock(MessageService.class);
        when(messages.render(anyString(), anyMap())).thenReturn(Component.text("changed"));
        var chat = new CheckChatService(plugin, messages, checks);
        assertTrue(chat.reload());
        var session = CheckSession.create(UUID.randomUUID(), "Player", UUID.randomUUID(), "Moderator",
                Instant.now(), Duration.ofMinutes(10), "test", null);
        session.activate(Instant.now());
        when(checks.activeSessions()).thenReturn(List.of(session));
        var player = mock(Player.class);
        var moderator = mock(Player.class);
        when(player.isOnline()).thenReturn(true);
        when(moderator.isOnline()).thenReturn(true);
        when(moderator.hasPermission("clovercheck.start")).thenReturn(true);
        var scheduler = mock(BukkitScheduler.class);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            bukkit.when(() -> Bukkit.getPlayer(session.playerId())).thenReturn(player);
            bukkit.when(() -> Bukkit.getPlayer(session.moderatorId())).thenReturn(moderator);
            assertTrue(chat.intercept(session.playerId(), Component.text("private")));
            ArgumentCaptor<Runnable> delivery = ArgumentCaptor.forClass(Runnable.class);
            verify(scheduler).runTask(eq(plugin), delivery.capture());
            when(moderator.hasPermission("clovercheck.start")).thenReturn(false);
            delivery.getValue().run();
            verify(moderator, never()).sendMessage(any(Component.class));
            verify(player, atLeastOnce()).sendMessage(Component.text("changed"));
            verify(messages, never()).render(anyString(), argThat(fields -> fields.containsKey("message")));
        }
    }
}
