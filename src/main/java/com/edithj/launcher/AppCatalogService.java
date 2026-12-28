package com.edithj.launcher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Best-effort catalog of launchable apps discovered from common Windows
 * locations plus a curated alias set for frequent applications.
 */
public class AppCatalogService {

    private static final Set<String> DISCOVERY_EXTENSIONS = Set.of("exe", "lnk", "url");
    private static final List<Path> SEARCH_ROOTS = buildSearchRoots();

    public record AppCatalogEntry(String displayName, String launchTarget, String source) {

        public AppCatalogEntry {
            displayName = normalizeDisplayName(displayName);
            launchTarget = launchTarget == null ? "" : launchTarget.trim();
            source = source == null ? "" : source.trim();
        }
    }

    public List<AppCatalogEntry> discoverApps(int limit) {
        int safeLimit = Math.max(1, limit);
        Map<String, AppCatalogEntry> entries = new LinkedHashMap<>();

        for (AppCatalogEntry entry : knownAppAliases().values()) {
            addEntry(entries, entry);
        }

        for (Path root : SEARCH_ROOTS) {
            if (entries.size() >= safeLimit) {
                break;
            }
            if (root == null || !Files.exists(root) || !Files.isDirectory(root)) {
                continue;
            }

            int maxDepth = isStartMenuRoot(root) ? 4 : 3;
            try (Stream<Path> stream = Files.walk(root, maxDepth)) {
                stream.filter(Files::isRegularFile)
                        .filter(this::isLaunchableFile)
                        .forEach(path -> addDiscoveredEntry(entries, path));
            } catch (IOException | RuntimeException ignored) {
                // Best-effort discovery only.
            }
        }

        return entries.values().stream()
                .sorted(Comparator.comparing(AppCatalogEntry::displayName, String.CASE_INSENSITIVE_ORDER))
                .limit(safeLimit)
                .toList();
    }

    public Optional<AppCatalogEntry> resolve(String query) {
        String normalized = normalizeQuery(query);
        if (normalized.isBlank()) {
            return Optional.empty();
        }

        Map<String, AppCatalogEntry> aliases = knownAppAliases();
        AppCatalogEntry exactAlias = aliases.get(normalized);
        if (exactAlias != null) {
            return Optional.of(exactAlias);
        }

        Map<String, AppCatalogEntry> candidates = new LinkedHashMap<>();
        for (AppCatalogEntry aliasEntry : aliases.values()) {
            addEntry(candidates, aliasEntry);
        }
        for (AppCatalogEntry discovered : discoverApps(200)) {
            addEntry(candidates, discovered);
        }

        AppCatalogEntry best = null;
        int bestScore = 0;

        for (AppCatalogEntry entry : candidates.values()) {
            int score = score(normalized, normalizeQuery(entry.displayName()), normalizeQuery(entry.launchTarget()));
            if (score > bestScore) {
                bestScore = score;
                best = entry;
            }
        }

        return Optional.ofNullable(best);
    }

    public String formatApps(List<AppCatalogEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return "I couldn't discover any launchable apps on this system.";
        }

        StringBuilder sb = new StringBuilder("Available apps I can open:\n");
        for (int i = 0; i < entries.size(); i++) {
            AppCatalogEntry entry = entries.get(i);
            sb.append(i + 1).append(". ")
                    .append(entry.displayName())
                    .append(" -> ")
                    .append(entry.launchTarget())
                    .append("\n");
        }
        return sb.toString().trim();
    }

    private void addDiscoveredEntry(Map<String, AppCatalogEntry> entries, Path path) {
        String fileName = path.getFileName().toString();
        if (fileName.isBlank()) {
            return;
        }

        String extension = fileExtension(fileName);
        if (!DISCOVERY_EXTENSIONS.contains(extension)) {
            return;
        }

        String displayName = prettify(stripExtension(fileName));
        String target = path.toAbsolutePath().toString();
        AppCatalogEntry entry = new AppCatalogEntry(displayName, target, isStartMenuRoot(path) ? "start-menu" : "installed");
        addEntry(entries, entry);
    }

    private boolean isLaunchableFile(Path path) {
        String extension = fileExtension(path.getFileName().toString());
        return DISCOVERY_EXTENSIONS.contains(extension);
    }

    private boolean isStartMenuRoot(Path path) {
        String normalized = path.toAbsolutePath().toString().toLowerCase(Locale.ROOT);
        return normalized.contains("start menu");
    }

    private void addEntry(Map<String, AppCatalogEntry> entries, AppCatalogEntry entry) {
        if (entry == null || entry.displayName().isBlank() || entry.launchTarget().isBlank()) {
            return;
        }

        String key = normalizeQuery(entry.displayName()) + "|" + normalizeQuery(entry.launchTarget());
        entries.putIfAbsent(key, entry);
    }

    private Map<String, AppCatalogEntry> knownAppAliases() {
        Map<String, AppCatalogEntry> aliases = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        aliases.put("notepad", new AppCatalogEntry("Notepad", "notepad.exe", "alias"));
        aliases.put("calc", new AppCatalogEntry("Calculator", "calc.exe", "alias"));
        aliases.put("calculator", new AppCatalogEntry("Calculator", "calc.exe", "alias"));
        aliases.put("paint", new AppCatalogEntry("Paint", "mspaint.exe", "alias"));
        aliases.put("wordpad", new AppCatalogEntry("WordPad", "wordpad.exe", "alias"));
        aliases.put("task manager", new AppCatalogEntry("Task Manager", "taskmgr.exe", "alias"));
        aliases.put("explorer", new AppCatalogEntry("File Explorer", "explorer.exe", "alias"));
        aliases.put("cmd", new AppCatalogEntry("Command Prompt", "cmd.exe", "alias"));
        aliases.put("powershell", new AppCatalogEntry("PowerShell", "powershell.exe", "alias"));
        aliases.put("settings", new AppCatalogEntry("Settings", "ms-settings:", "alias"));
        aliases.put("clock", new AppCatalogEntry("Clock", "ms-clock:", "alias"));
        aliases.put("weather", new AppCatalogEntry("Weather", "ms-weather:", "alias"));
        aliases.put("mail", new AppCatalogEntry("Mail", "outlook.exe", "alias"));
        aliases.put("calendar", new AppCatalogEntry("Calendar", "outlookcal.exe", "alias"));
        aliases.put("word", new AppCatalogEntry("Word", "winword.exe", "alias"));
        aliases.put("microsoft word", new AppCatalogEntry("Microsoft Word", "winword.exe", "alias"));
        aliases.put("ms word", new AppCatalogEntry("MS Word", "winword.exe", "alias"));
        aliases.put("chrome", new AppCatalogEntry("Google Chrome", "chrome.exe", "alias"));
        aliases.put("firefox", new AppCatalogEntry("Mozilla Firefox", "firefox.exe", "alias"));
        aliases.put("edge", new AppCatalogEntry("Microsoft Edge", "msedge.exe", "alias"));
        aliases.put("internet explorer", new AppCatalogEntry("Internet Explorer", "iexplore.exe", "alias"));
        aliases.put("vscode", new AppCatalogEntry("Visual Studio Code", "code", "alias"));
        aliases.put("visual studio code", new AppCatalogEntry("Visual Studio Code", "code", "alias"));
        return aliases;
    }

    private int score(String query, String name, String target) {
        int score = 0;
        if (name.equals(query)) {
            score += 100;
        }
        if (name.contains(query)) {
            score += 60;
        }
        if (target.contains(query)) {
            score += 25;
        }
        if (target.endsWith(query)) {
            score += 15;
        }
        return score - Math.min(name.length(), 80);
    }

    private String normalizeQuery(String value) {
        if (value == null) {
            return "";
        }
        return value.toLowerCase(Locale.ROOT)
                .replace('_', ' ')
                .replace('-', ' ')
                .replaceAll("[^a-z0-9\\s:/.]", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static String normalizeDisplayName(String value) {
        if (value == null) {
            return "";
        }
        return value.replace('_', ' ')
                .replace('-', ' ')
                .replaceAll("\\s+", " ")
                .trim();
    }

    private String prettify(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String normalized = value.replace('_', ' ').replace('-', ' ').trim();
        if (normalized.equals(normalized.toUpperCase(Locale.ROOT))) {
            return normalized;
        }
        String[] parts = normalized.split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isBlank()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) {
                sb.append(part.substring(1));
            }
        }
        return sb.toString();
    }

    private String stripExtension(String fileName) {
        int index = fileName.lastIndexOf('.');
        return index > 0 ? fileName.substring(0, index) : fileName;
    }

    private String fileExtension(String fileName) {
        int index = fileName.lastIndexOf('.');
        return index > 0 ? fileName.substring(index + 1).toLowerCase(Locale.ROOT) : "";
    }

    private static List<Path> buildSearchRoots() {
        List<Path> roots = new java.util.ArrayList<>();
        addRootIfPresent(roots, envPath("APPDATA", "Microsoft", "Windows", "Start Menu", "Programs"));
        addRootIfPresent(roots, envPath("ProgramData", "Microsoft", "Windows", "Start Menu", "Programs"));
        addRootIfPresent(roots, Path.of("C:/ProgramData/Microsoft/Windows/Start Menu/Programs"));
        addRootIfPresent(roots, envPath("ProgramFiles"));
        addRootIfPresent(roots, envPath("ProgramFiles(x86)"));
        addRootIfPresent(roots, Path.of("C:/Program Files"));
        addRootIfPresent(roots, Path.of("C:/Program Files (x86)"));
        return List.copyOf(roots);
    }

    private static void addRootIfPresent(List<Path> roots, Path path) {
        if (path != null) {
            roots.add(path);
        }
    }

    private static Path envPath(String env, String... suffix) {
        String base = System.getenv(env);
        if (base == null || base.isBlank()) {
            return null;
        }
        return Path.of(base, suffix);
    }

    private static Path envPath(String env) {
        String base = System.getenv(env);
        if (base == null || base.isBlank()) {
            return null;
        }
        return Path.of(base);
    }
}
