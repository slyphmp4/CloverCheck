package com.slyph.clovercheck.ui;

import com.slyph.clovercheck.config.ConfigService;
import com.slyph.clovercheck.config.PluginSettings;
import com.slyph.clovercheck.service.MessageService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class CheckUiServiceTest {
    @Test
    void distinguishingTheShortCheckEffectProtectsOtherBlindnessEffects() {
        var effect = mock(PotionEffect.class);
        assertFalse(CheckUiService.matchesCheckBlindness(null));
        when(effect.getDuration()).thenReturn(60);
        assertTrue(CheckUiService.matchesCheckBlindness(effect));
        when(effect.getDuration()).thenReturn(300);
        assertFalse(CheckUiService.matchesCheckBlindness(effect));
        when(effect.getDuration()).thenReturn(10);
        when(effect.getAmplifier()).thenReturn(1);
        assertFalse(CheckUiService.matchesCheckBlindness(effect));
        when(effect.getAmplifier()).thenReturn(0);
        when(effect.hasParticles()).thenReturn(true);
        assertFalse(CheckUiService.matchesCheckBlindness(effect));
        when(effect.hasParticles()).thenReturn(false);
        when(effect.isInfinite()).thenReturn(true);
        assertFalse(CheckUiService.matchesCheckBlindness(effect));
    }

    @Test
    void cardboardBossBarUpdatesProgressAndHexTitleAndCleansUpAfterUpdateFailure() {
        ConfigService config = mock(ConfigService.class);
        PluginSettings settings = mock(PluginSettings.class);
        when(config.settings()).thenReturn(settings);
        when(settings.freeze()).thenReturn(mock(PluginSettings.FreezeSettings.class));
        when(settings.bossBar()).thenReturn(new PluginSettings.BossBarSettings(true, "YELLOW", "NOTCHED_10"));
        when(settings.title()).thenReturn(new PluginSettings.TitleSettings(false, 0, 0, 0));
        when(settings.actionBar()).thenReturn(new PluginSettings.ActionBarSettings(false));
        MessageService messages = mock(MessageService.class);
        Component title = Component.text("Проверка", TextColor.color(0xABCDEF));
        when(messages.component(eq("ui.bossbar.text"), anyMap())).thenReturn(title);
        Player checked = mock(Player.class);
        when(checked.getUniqueId()).thenReturn(UUID.randomUUID());
        Server server = mock(Server.class);
        when(server.getName()).thenReturn("Cardboard");
        org.bukkit.boss.BossBar bar = mock(org.bukkit.boss.BossBar.class);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getServer).thenReturn(server);
            bukkit.when(() -> Bukkit.createBossBar(anyString(), eq(BarColor.YELLOW), eq(BarStyle.SEGMENTED_10)))
                    .thenReturn(bar);
            CheckUiService ui = new CheckUiService(config, messages, Logger.getLogger("test"));
            ui.showResume(checked, Map.of(), 0.75F);
            ui.update(checked, Map.of(), 0.5F);
            doThrow(new UnsupportedOperationException("runtime update failed")).when(bar).setProgress(0.25D);
            ui.update(checked, Map.of(), 0.25F);
            ui.clear(checked);
            ui.clear(checked);

            var titleCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
            bukkit.verify(() -> Bukkit.createBossBar(titleCaptor.capture(), eq(BarColor.YELLOW), eq(BarStyle.SEGMENTED_10)), times(1));
            assertEquals(title, LegacyComponentSerializer.legacySection().deserialize(titleCaptor.getValue()));
            verify(bar).setProgress(0.75D);
            verify(bar).setProgress(0.5D);
            verify(bar).addPlayer(checked);
            verify(bar, times(1)).removeAll();
            verify(checked, never()).showBossBar(any());
        }
    }

    @Test
    void reloadAndShutdownOnlyClearUiForParticipatingPlayers() {
        ConfigService config = mock(ConfigService.class);
        PluginSettings settings = mock(PluginSettings.class);
        when(config.settings()).thenReturn(settings);
        when(settings.freeze()).thenReturn(mock(PluginSettings.FreezeSettings.class));
        when(settings.bossBar()).thenReturn(new PluginSettings.BossBarSettings(false, "YELLOW", "PROGRESS"));
        when(settings.title()).thenReturn(new PluginSettings.TitleSettings(true, 0, 600, 0));
        when(settings.actionBar()).thenReturn(new PluginSettings.ActionBarSettings(true));
        MessageService messages = mock(MessageService.class);
        when(messages.component(anyString(), anyMap())).thenReturn(Component.text("check"));
        Player checked = mock(Player.class);
        Player unrelated = mock(Player.class);
        when(checked.getUniqueId()).thenReturn(UUID.randomUUID());
        when(unrelated.getUniqueId()).thenReturn(UUID.randomUUID());
        Server server = mock(Server.class);
        when(server.getName()).thenReturn("Paper");
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getServer).thenReturn(server);
            CheckUiService ui = new CheckUiService(config, messages, Logger.getLogger("test"));
            ui.showResume(checked, Map.of(), 1.0F);
            verify(checked).showTitle(any(Title.class));
            when(settings.title()).thenReturn(new PluginSettings.TitleSettings(false, 0, 600, 0));
            when(settings.actionBar()).thenReturn(new PluginSettings.ActionBarSettings(false));
            ui.update(checked, Map.of(), 0.5F);
            verify(checked).clearTitle();
            verify(checked).sendActionBar(Component.empty());
            ui.hideAll(List.of(checked, unrelated));
            verify(checked, times(1)).clearTitle();
            verify(unrelated, never()).clearTitle();
            verify(unrelated, never()).sendActionBar(any(Component.class));
        }
    }
}
