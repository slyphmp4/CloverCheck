package com.slyph.clovercheck.service;

import com.slyph.clovercheck.config.ConfigService;
import com.slyph.clovercheck.config.PluginSettings;
import com.slyph.clovercheck.model.CheckResult;
import com.slyph.clovercheck.model.CheckState;
import com.slyph.clovercheck.model.QuitPolicy;
import com.slyph.clovercheck.session.CheckSession;
import com.slyph.clovercheck.session.CheckSessionSnapshot;
import com.slyph.clovercheck.storage.CheckRepository;
import com.slyph.clovercheck.ui.CheckUiService;
import org.bukkit.Bukkit;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class CheckSessionServiceTest {
    private final JavaPlugin plugin = mock(JavaPlugin.class);
    private final ConfigService config = mock(ConfigService.class);
    private final PluginSettings settings = mock(PluginSettings.class);
    private final MessageService messages = mock(MessageService.class);
    private final ActionService actions = mock(ActionService.class);
    private final CheckRepository repository = mock(CheckRepository.class);
    private final CheckUiService ui = mock(CheckUiService.class);
    private final Player player = mock(Player.class);
    private final CheckSession session = CheckSession.create(UUID.randomUUID(), "Player", null, "CONSOLE",
            Instant.now(), Duration.ofMinutes(15), "check", null);

    private CheckSessionService service() {
        when(config.settings()).thenReturn(settings);
        when(settings.contact()).thenReturn("contact");
        when(settings.staff()).thenReturn(new PluginSettings.StaffSettings(false));
        when(settings.quitPolicy()).thenReturn(QuitPolicy.NOTIFY_ONLY);
        when(player.getUniqueId()).thenReturn(session.playerId());
        when(player.getName()).thenReturn("Renamed");
        when(player.hasPermission("clovercheck.confess")).thenReturn(true);
        when(repository.upsert(any())).thenReturn(CompletableFuture.completedFuture(null));
        when(plugin.getLogger()).thenReturn(java.util.logging.Logger.getAnonymousLogger());
        when(plugin.isEnabled()).thenReturn(true);
        return new CheckSessionService(plugin, config, messages, repository,
                mock(AuditService.class), actions, ui, List.of(session.snapshot()));
    }

    @Test
    void disablingConfessionRejectsPreviouslyRequestedConfirmation() {
        session.activate(Instant.now());
        CheckSessionService service = service();
        when(settings.confess()).thenReturn(new PluginSettings.ConfessSettings(true, 30));
        service.requestConfess(player);
        when(settings.confess()).thenReturn(new PluginSettings.ConfessSettings(false, 30));
        service.confirmConfess(player);
        verify(messages).send(player, "confess-disabled");
        verifyNoInteractions(actions);
        assertTrue(service.isChecked(session.playerId()));
        when(settings.confess()).thenReturn(new PluginSettings.ConfessSettings(true, 30));
        service.confirmConfess(player);
        verify(messages).send(player, "confess-expired");
    }

    @Test
    void joiningActivatesRestoredStartingSessionAndQuitCleansUi() {
        CheckSessionService service = service();
        try (var bukkit = mockStatic(Bukkit.class)) {
            service.handleJoin(player);
            var active = service.activeSession(session.playerId()).orElseThrow();
            assertEquals(CheckState.ACTIVE, active.state());
            assertEquals("Renamed", active.playerName());
            service.handleQuit(player);
            assertEquals(CheckState.DISCONNECTED, active.state());
            verify(ui).clear(player);
        }
    }

    @Test
    void restoredStartingSessionUpdatesNameEvenWhenAlreadyOnline() {
        var service = service();
        var world = mock(org.bukkit.World.class);
        when(world.getName()).thenReturn("world");
        when(player.getWorld()).thenReturn(world);
        when(player.isOnline()).thenReturn(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(session.playerId())).thenReturn(player);
            service.resumeOnlineSessions();
            var active = service.activeSession(session.playerId()).orElseThrow();
            assertEquals("Renamed", active.playerName());
            assertEquals(CheckState.ACTIVE, active.state());
        }
    }

    @Test
    void stoppingAServerNeverTriggersTheQuitPenalty() {
        session.activate(Instant.now());
        var service = service();
        when(settings.quitPolicy()).thenReturn(QuitPolicy.EXECUTE_COMMANDS);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isStopping).thenReturn(true);
            service.handleQuit(player);
            assertEquals(CheckState.ACTIVE, service.activeSession(session.playerId()).orElseThrow().state());
            verifyNoInteractions(actions);
        }
    }

    @Test
    void aReassignedNameCannotResolveToThePreviousOwnerOrAllowSelfCompletion() {
        session.activate(Instant.now());
        var service = service();
        Player replacement = mock(Player.class);
        when(replacement.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.hasPermission("clovercheck.finish")).thenReturn(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayerExact("Player")).thenReturn(replacement);
            assertTrue(service.findActive("Player").isEmpty());
            assertFalse(service.staffComplete(player, "Renamed", CheckResult.CLEAN, ""));
            bukkit.when(() -> Bukkit.getPlayerExact("Player")).thenReturn(null);
            assertFalse(service.staffComplete(player, "Player", CheckResult.CLEAN, ""));
            verify(messages).send(player, "cannot-check-yourself");
            assertTrue(service.isChecked(session.playerId()));
        }
    }

    @Test
    void cannotStartChecksOnInvisiblePlayers() {
        var service = service();
        Player staff = mock(Player.class);
        when(staff.getUniqueId()).thenReturn(UUID.randomUUID());
        when(staff.hasPermission("clovercheck.start")).thenReturn(true);
        when(player.isOnline()).thenReturn(true);
        service.start(staff, player, "test");
        verify(messages).send(eq(staff), eq("player-not-found"), anyMap());
        verify(player, never()).leaveVehicle();
        verifyNoInteractions(repository);
    }

    @Test
    void blockedTeleportDoesNotReportSuccess() {
        var service = service();
        Player staff = mock(Player.class);
        when(staff.getUniqueId()).thenReturn(UUID.randomUUID());
        when(staff.hasPermission("clovercheck.teleport")).thenReturn(true);
        when(staff.canSee(player)).thenReturn(true);
        when(settings.teleport()).thenReturn(new PluginSettings.TeleportSettings(true));
        when(player.isOnline()).thenReturn(true);
        when(player.getLocation()).thenReturn(new org.bukkit.Location(null, 2, 64, 1));
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(session.playerId())).thenReturn(player);
            service.teleportModerator(staff, "Player");
            verify(messages).send(eq(staff), eq("teleport-failed"), anyMap());
            verify(messages, never()).send(eq(staff), eq("teleport-success"), anyMap());
        }
    }

    private BukkitScheduler syncScheduler() {
        var scheduler = mock(BukkitScheduler.class);
        when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenAnswer(call -> {
            call.getArgument(1, Runnable.class).run();
            return null;
        });
        return scheduler;
    }

    @Test
    void delayedHistoryAndInfoRequireCurrentPermissionAndConnection() {
        var service = service();
        var history = new CompletableFuture<List<CheckSessionSnapshot>>();
        var info = new CompletableFuture<Optional<CheckSessionSnapshot>>();
        when(settings.database()).thenReturn(new PluginSettings.DatabaseSettings("checks.db", 10));
        when(repository.history("Player", 10)).thenReturn(history);
        when(repository.findById(session.id())).thenReturn(info);
        when(player.isOnline()).thenReturn(true);
        when(player.hasPermission("clovercheck.history")).thenReturn(true);
        when(player.hasPermission("clovercheck.info")).thenReturn(true);
        var scheduler = syncScheduler();
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            service.showHistory(player, "Player");
            service.showInfo(player, session.id());
            verify(messages).send(eq(player), eq("history-loading"), anyMap());
            when(player.hasPermission("clovercheck.history")).thenReturn(false);
            history.complete(List.of(session.snapshot()));
            when(player.isOnline()).thenReturn(false);
            info.complete(Optional.of(session.snapshot()));
            verify(scheduler, times(2)).runTask(eq(plugin), any(Runnable.class));
            verifyNoMoreInteractions(messages);
        }
    }

    @Test
    void lateQuitUsesTimeoutPolicyInsteadOfExecutingLeftCommands() {
        var expired = CheckSession.create(session.playerId(), "Player", null, "CONSOLE",
                Instant.now().minusSeconds(10), Duration.ofSeconds(1), "expired", null);
        expired.activate(expired.startedAt());
        service();
        when(settings.quitPolicy()).thenReturn(QuitPolicy.EXECUTE_COMMANDS);
        var service = new CheckSessionService(plugin, config, messages, repository, mock(AuditService.class),
                actions, ui, List.of(expired.snapshot()));
        var console = mock(ConsoleCommandSender.class);
        var scheduler = syncScheduler();
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            bukkit.when(Bukkit::getConsoleSender).thenReturn(console);
            service.handleQuit(player);
            assertFalse(service.isChecked(session.playerId()));
            verify(repository).upsert(argThat(row -> row.result() == CheckResult.TIMEOUT));
            verifyNoInteractions(actions);
        }
    }

    @Test
    void expiredSessionDoesNotResumeOrRefreezeThePlayer() {
        var expired = CheckSession.create(session.playerId(), "Player", null, "CONSOLE",
                Instant.now().minusSeconds(10), Duration.ofSeconds(1), "expired", null);
        expired.activate(expired.startedAt());
        service();
        var service = new CheckSessionService(plugin, config, messages, repository, mock(AuditService.class),
                actions, ui, List.of(expired.snapshot()));
        var console = mock(ConsoleCommandSender.class);
        var scheduler = syncScheduler();
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            bukkit.when(Bukkit::getConsoleSender).thenReturn(console);
            service.handleJoin(player);
            verify(repository).upsert(argThat(row -> row.result() == CheckResult.TIMEOUT));
            verify(player, never()).closeInventory();
            verify(ui, never()).showResume(any(), anyMap(), anyFloat());
            verifyNoInteractions(actions);
            assertFalse(service.isChecked(session.playerId()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"permission", "configuration", "disconnect"})
    void pendingStaffActionsRequireTheOriginalSettingsAndCurrentAccess(String change) {
        session.activate(Instant.now());
        var service = service();
        var staff = mock(Player.class);
        when(staff.getUniqueId()).thenReturn(UUID.randomUUID());
        when(staff.getName()).thenReturn("Staff");
        when(staff.isOnline()).thenReturn(true);
        when(staff.hasPermission("clovercheck.finish")).thenReturn(true);
        when(settings.actionCommands(CheckResult.CHEATS_FOUND)).thenReturn(List.of("say accepted"));
        var saved = new CompletableFuture<Void>();
        when(repository.upsert(any())).thenReturn(saved);
        var scheduler = syncScheduler();
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            assertTrue(service.staffComplete(staff, "Player", CheckResult.CHEATS_FOUND, "test"));
            assertTrue(service.awaitingSave(session.playerId()));
            switch (change) {
                case "configuration" -> when(settings.actionCommands(CheckResult.CHEATS_FOUND)).thenReturn(List.of("say changed"));
                case "permission" -> when(staff.hasPermission("clovercheck.finish")).thenReturn(false);
                case "disconnect" -> when(staff.isOnline()).thenReturn(false);
            }
            saved.complete(null);
            assertFalse(service.awaitingSave(session.playerId()));
            verifyNoInteractions(actions);
            if (!change.equals("configuration")) verifyNoInteractions(messages);
        }
    }

    @Test
    void commandsWaitForTheTerminalWriteAndRunOnce() {
        session.activate(Instant.now());
        var service = service();
        when(settings.confess()).thenReturn(new PluginSettings.ConfessSettings(true, 30));
        when(settings.actionCommands(CheckResult.CONFESSED)).thenReturn(List.of("say ok"));
        var saved = new CompletableFuture<Void>();
        when(repository.upsert(any())).thenReturn(saved);
        var scheduler = syncScheduler();
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            service.requestConfess(player);
            assertTrue(service.canConfirmConfess(session.playerId()));
            service.confirmConfess(player);
            service.confirmConfess(player);
            verifyNoInteractions(actions);
            assertFalse(service.canConfirmConfess(session.playerId()));
            saved.complete(null);
            verify(actions).execute(any(), eq(CheckResult.CONFESSED), eq(player));
            assertTrue(service.shutdown().isEmpty());
        }
    }

    @Test
    void failedWriteSuppressesActionsAndRetainsResultForShutdown() {
        session.activate(Instant.now());
        var service = service();
        when(settings.confess()).thenReturn(new PluginSettings.ConfessSettings(true, 30));
        when(settings.actionCommands(CheckResult.CONFESSED)).thenReturn(List.of("say ok"));
        when(repository.upsert(any())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("disk error")));
        var scheduler = syncScheduler();
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            service.requestConfess(player);
            service.confirmConfess(player);
            verifyNoInteractions(actions);
            assertTrue(service.awaitingSave(session.playerId()));
            var console = mock(ConsoleCommandSender.class);
            when(console.hasPermission("clovercheck.start")).thenReturn(true);
            when(player.isOnline()).thenReturn(true);
            service.start(console, player, "new");
            verify(messages).send(console, "storage-pending");
            assertEquals(CheckResult.CONFESSED, service.shutdown().getFirst().result());
        }
    }
}
