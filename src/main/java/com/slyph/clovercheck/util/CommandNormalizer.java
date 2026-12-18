package com.slyph.clovercheck.util;

import java.util.Locale;
import java.util.Set;

public final class CommandNormalizer {
    private CommandNormalizer() {
    }

    public static String root(String rawCommand) {
        if (rawCommand == null) {
            return "";
        }
        int start = rawCommand.startsWith("/") ? 1 : 0;
        int end = rawCommand.indexOf(' ');
        String value = rawCommand.substring(start, end < 0 ? rawCommand.length() : end);
        if (value.isEmpty() || value.startsWith("/") || value.chars().anyMatch(c ->
                Character.isWhitespace(c) || Character.isISOControl(c))) {
            return "";
        }
        return value.toLowerCase(Locale.ROOT);
    }

    public static boolean isAllowed(String rawCommand, Set<String> whitelist) {
        String root = root(rawCommand);
        return !root.isBlank() && whitelist.contains(root);
    }
}
