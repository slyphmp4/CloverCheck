package com.slyph.clovercheck.service;

import com.slyph.clovercheck.config.ConfigService;
import com.slyph.clovercheck.model.AuditEventType;
import com.slyph.clovercheck.model.CheckResult;
import com.slyph.clovercheck.session.CheckSessionSnapshot;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.logging.Logger;
import java.util.logging.Level;

public final class ActionService {
    private static final Pattern UNRESOLVED = Pattern.compile("%[a-zA-Z0-9_]+%");

    private final ConfigService config;
    private final AuditService audit;
    private final Logger logger;

    public ActionService(ConfigService config, AuditService audit, Logger logger) {
        this.config = config;
        this.audit = audit;
        this.logger = logger;
    }

    public void execute(CheckSessionSnapshot session, CheckResult result, CommandSender actor) {
        List<String> commands = config.settings().actionCommands(result);
        for (String template : commands) {
            String command = template == null ? "" : template.trim();
            if (command.startsWith("/")) {
                command = command.substring(1);
            }
            if (command.isBlank()) continue;
            boolean unsafe = command.contains("%player%") && !validIdentity(session.playerName(), session.playerId())
                    || command.contains("%moderator%") && !validIdentity(session.moderatorName(), session.moderatorId())
                    || command.contains("%session_id%") && !session.id().matches("[a-zA-Z0-9_-]{1,64}");
            command = command.replace("%player%", session.playerName())
                    .replace("%player_uuid%", session.playerId().toString())
                    .replace("%moderator%", session.moderatorName())
                    .replace("%session_id%", session.id());
            if (unsafe || containsControl(command) || UNRESOLVED.matcher(command).find()) {
                logger.warning("Skipped unsafe CloverCheck action command for session " + session.id());
                audit.log(session.id(), AuditEventType.INTERNAL_ERROR, actorId(actor), actorName(actor), "unsafe configured action skipped");
                continue;
            }
            String root = command.split("\\s+", 2)[0];
            audit.log(session.id(), AuditEventType.COMMAND_EXECUTION, actorId(actor), actorName(actor), "root=" + root);
            try {
                boolean dispatched = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
                if (!dispatched) {
                    logger.warning("CloverCheck action command was not handled for session " + session.id() + ": root=" + root);
                    audit.log(session.id(), AuditEventType.INTERNAL_ERROR, actorId(actor), actorName(actor), "action command not handled root=" + root);
                }
            } catch (RuntimeException exception) {
                logger.log(Level.WARNING, "CloverCheck action command failed for session " + session.id() + ": root=" + root, exception);
                audit.log(session.id(), AuditEventType.INTERNAL_ERROR, actorId(actor), actorName(actor), "action command failed root=" + root);
            }
        }
    }

    private static boolean containsControl(String value) {
        return value.chars().anyMatch(character -> Character.isISOControl(character) && character != ' ');
    }

    private static boolean validIdentity(String value, UUID expectedId) {
        if (expectedId == null) return "CONSOLE".equals(value);
        if (!value.matches("[A-Za-z0-9_]{1,16}")) return false;
        Player online = Bukkit.getPlayerExact(value);
        if (online != null && !expectedId.equals(online.getUniqueId())) return false;
        Player current = Bukkit.getPlayer(expectedId);
        return current == null || value.equalsIgnoreCase(current.getName());
    }

    private static UUID actorId(CommandSender sender) {
        return sender instanceof Player player ? player.getUniqueId() : null;
    }

    private static String actorName(CommandSender sender) {
        return sender instanceof Player player ? player.getName() : "CONSOLE";
    }
}
