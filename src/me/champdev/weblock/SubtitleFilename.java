package me.champdev.weblock;

import java.util.Locale;

/** One filename policy for subtitle downloads and translated subtitle output. */
final class SubtitleFilename {
    private SubtitleFilename() { }

    static String extensionOf(String name, String fallback) {
        String value = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        int dot = value.lastIndexOf('.');
        if (dot >= 0 && dot < value.length() - 1) {
            String ext = value.substring(dot + 1);
            if (isSubtitleExtension(ext)) return ext;
        }
        return isSubtitleExtension(fallback) ? fallback.toLowerCase(Locale.ROOT) : "srt";
    }

    static String normalize(String preferred, String fallback, String validatedExtension) {
        return normalize(preferred, null, fallback, validatedExtension);
    }

    static String normalize(String preferred, String secondary, String fallback, String validatedExtension) {
        String ext = isSubtitleExtension(validatedExtension)
            ? validatedExtension.toLowerCase(Locale.ROOT) : "srt";
        String candidate = usableBase(preferred);
        if (candidate == null) candidate = usableBase(secondary);
        if (candidate == null) candidate = usableBase(fallback);
        if (candidate == null) candidate = "subtitle";
        return stripSubtitleExtension(candidate) + "." + ext;
    }

    static String translated(String sourceName) {
        String normalized = normalize(sourceName, "subtitle.srt", "srt");
        return stripSubtitleExtension(normalized) + ".id.srt";
    }

    private static String usableBase(String raw) {
        if (raw == null) return null;
        String value = raw.trim().replace('\\', '/');
        if (value.isEmpty() || "null".equalsIgnoreCase(value)) return null;
        int slash = value.lastIndexOf('/');
        if (slash >= 0) value = value.substring(slash + 1);
        value = value.replaceFirst("(?i)^(download|unduh)(\\s+(subtitle|subtitles|sub|caption|original(\\s+srt)?))?\\s*[:–-]*\\s*", "");
        value = value.replaceAll("[\\\\/:*?\\\"<>|]", "_").trim();
        value = value.replaceAll("^[. ]+|[. ]+$", "");
        if (value.isEmpty()) return null;
        String lower = value.toLowerCase(Locale.ROOT);
        String base = stripSubtitleExtension(value).toLowerCase(Locale.ROOT);
        if (base.isEmpty() || "subtitle".equals(base) || "download".equals(base)
                || "file".equals(base) || "blob".equals(base) || "unknown".equals(base)
                || "original srt".equals(base) || "original subtitle".equals(base)
                || base.endsWith(".bin") || base.matches("[a-f0-9]{20,}")
                || lower.matches("(?i)^subfetch[_-].*")) return null;
        return value;
    }

    private static String stripSubtitleExtension(String value) {
        String lower = value.toLowerCase(Locale.ROOT);
        for (String ext : new String[]{".srt", ".vtt", ".ass", ".ssa"}) {
            if (lower.endsWith(ext)) return value.substring(0, value.length() - ext.length());
        }
        return value;
    }

    private static boolean isSubtitleExtension(String value) {
        return value != null && ("srt".equalsIgnoreCase(value) || "vtt".equalsIgnoreCase(value)
            || "ass".equalsIgnoreCase(value) || "ssa".equalsIgnoreCase(value));
    }
}
