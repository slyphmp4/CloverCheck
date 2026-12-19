package com.slyph.clovercheck.command;

import com.slyph.clovercheck.CloverCheck;
import com.slyph.clovercheck.config.ConfigService;
import com.slyph.clovercheck.config.PluginSettings;
import com.slyph.clovercheck.service.CheckSessionService;
import com.slyph.clovercheck.service.MessageService;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CheckCommandTest {
    private final ConfigService config = mock(ConfigService.class);
    private final PluginSettings settings = mock(PluginSettings.class);
    private final CheckSessionService checks = mock(CheckSessionService.class);
    private final MessageService messages = mock(MessageService.class);
    private final Command command = mock(Command.class);
    private final Player player = mock(Player.class);
    private final UUID id = UUID.randomUUID();
    private final CheckCommand executor = new CheckCommand(mock(CloverCheck.class), config, messages, checks);

    @BeforeEach
    void setup() {
        when(config.settings()).thenReturn(settings);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn("Staff");
    }

    private List<String> tab(String... args) {
        return executor.onTabComplete(player, command, "check", args);
    }

    @ParameterizedTest
    @ValueSource(strings = {"clean", "cheats", "refuse", "cancel", "status", "list", "start", "history", "info", "tp", "reload", "confess"})
    void missingPermissionRejectsSubcommandsAndTargetHints(String subcommand) {
        assertTrue(tab(subcommand, "").isEmpty());
        executor.onCommand(player, command, "check", new String[]{subcommand, "Other"});
        verify(messages).send(player, "no-permission");
        verifyNoInteractions(checks);
    }

    @Test
    void checkedStaffCannotCompleteTheirOwnSession() {
        when(player.hasPermission("clovercheck.finish")).thenReturn(true);
        executor.onCommand(player, command, "check", new String[]{"clean", "sTaff"});
        verify(messages).send(player, "cannot-check-yourself");
        verifyNoInteractions(checks);
    }

    @Test
    void revokedPermissionAlsoDeniesManualExecution() {
        when(player.hasPermission("clovercheck.finish")).thenReturn(true);
        assertEquals(List.of("cheats", "clean", "refuse"), tab(""));
        when(player.hasPermission("clovercheck.finish")).thenReturn(false);
        assertTrue(tab("").isEmpty());
        executor.onCommand(player, command, "check", new String[]{"clean", "Other"});
        verify(messages).send(player, "no-permission");
        verify(checks, never()).staffComplete(any(), anyString(), any(), anyString());
    }

    @Test
    void confirmationRequiresTheFeaturePermissionSessionAndAnUnexpiredRequest() {
        when(checks.isChecked(id)).thenReturn(true);
        when(player.hasPermission("clovercheck.confess")).thenReturn(true);
        when(settings.confess()).thenReturn(new PluginSettings.ConfessSettings(false, 30));
        assertEquals(List.of("status"), tab(""));
        assertTrue(tab("confess", "").isEmpty());
        when(settings.confess()).thenReturn(new PluginSettings.ConfessSettings(true, 30));
        assertEquals(List.of("confess", "status"), tab(""));
        assertTrue(tab("confess", "").isEmpty());
        when(checks.canConfirmConfess(id)).thenReturn(true);
        assertEquals(List.of("confirm"), tab("confess", ""));
        executor.onCommand(player, command, "check", new String[]{"confess", "confirm", "extra"});
        verify(checks, never()).confirmConfess(any());
        verify(checks, never()).requestConfess(any());
        when(player.hasPermission("clovercheck.confess")).thenReturn(false);
        assertTrue(tab("confess", "").isEmpty());
    }

    @Test
    void hiddenPlayersAndDisabledTeleportAreNotSuggested() {
        var visible = mock(Player.class);
        var hidden = mock(Player.class);
        when(visible.getName()).thenReturn("Alex");
        when(visible.getUniqueId()).thenReturn(UUID.randomUUID());
        when(hidden.getName()).thenReturn("Hidden");
        when(hidden.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.canSee(visible)).thenReturn(true);
        when(player.hasPermission("clovercheck.start")).thenReturn(true);
        when(player.hasPermission("clovercheck.history")).thenReturn(true);
        when(player.hasPermission("clovercheck.teleport")).thenReturn(true);
        when(settings.teleport()).thenReturn(new PluginSettings.TeleportSettings(false));
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(visible, hidden));
            assertEquals(List.of("Alex", "history"), tab(""));
            assertEquals(List.of("Alex"), tab("start", ""));
            assertEquals(List.of("Alex"), tab("history", ""));
            assertTrue(tab("tp", "").isEmpty());
            when(checks.awaitingSave(visible.getUniqueId())).thenReturn(true);
            assertTrue(tab("start", "").isEmpty());
            when(checks.awaitingSave(visible.getUniqueId())).thenReturn(false);
            when(visible.hasPermission("clovercheck.bypass")).thenReturn(true);
            assertTrue(tab("start", "").isEmpty());
            when(player.hasPermission("clovercheck.override-bypass")).thenReturn(true);
            assertEquals(List.of("Alex"), tab("start", ""));
            when(checks.isChecked(visible.getUniqueId())).thenReturn(true);
            when(checks.isChecked(hidden.getUniqueId())).thenReturn(true);
            when(settings.teleport()).thenReturn(new PluginSettings.TeleportSettings(true));
            assertEquals(List.of("Alex"), tab("tp", ""));
        }
    }

    @Test
    void disabledConsoleCannotSeeOrStartChecksEvenWithPermission() {
        var console = mock(ConsoleCommandSender.class);
        when(console.hasPermission("clovercheck.start")).thenReturn(true);
        when(settings.console()).thenReturn(new PluginSettings.ConsoleSettings(false));
        assertTrue(executor.onTabComplete(console, command, "check", new String[]{"start", ""}).isEmpty());
        executor.onCommand(console, command, "check", new String[]{"start", "Other"});
        verify(messages).send(console, "player-only");
        verifyNoInteractions(checks);
    }
}
