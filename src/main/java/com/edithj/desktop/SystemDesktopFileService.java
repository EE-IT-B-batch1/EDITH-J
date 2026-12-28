package com.edithj.desktop;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

public class SystemDesktopFileService implements DesktopFileService {

    private static final int QUICK_DEPTH = 4;
    private static final int DEEP_DEPTH = 7;
    private static final int MAX_VISITED = 25_000;
    private static final Set<String> SKIP_DIRS = Set.of(
            ".git",
            "node_modules",
            "target",
            "$Recycle.Bin",
            "System Volume Information");

    @Override
    public Path downloadsPath() {
        return Path.of(System.getProperty("user.home"), "Downloads");
    }

    @Override
    public List<Path> listRecentFiles(int limit) {
        Path downloads = downloadsPath();
        if (!Files.isDirectory(downloads)) {
            return List.of();
        }

        try (Stream<Path> stream = Files.list(downloads)) {
            return stream.filter(Files::isRegularFile)
                    .sorted(Comparator.comparing(path -> path.toFile().lastModified(), Comparator.reverseOrder()))
                    .limit(limit)
                    .toList();
        } catch (IOException exception) {
            return List.of();
        }
    }

    @Override
    public List<Path> findFiles(String query, int limit) {
        if (query == null || query.isBlank() || limit <= 0) {
            return List.of();
        }

        String normalizedQuery = normalize(query);
        String[] tokens = normalizedQuery.split("\\s+");

        List<Path> priorityRoots = List.of(
                downloadsPath(),
                Path.of(System.getProperty("user.home"), "Documents"),
                Path.of(System.getProperty("user.home"), "Desktop"));

        List<Path> roots = mergeRoots(priorityRoots, discoverDriveRoots());

        List<ScoredPath> scored = new ArrayList<>();
        Set<Path> seen = new HashSet<>();
        int visited = 0;

        visited = searchRoots(priorityRoots, normalizedQuery, tokens, limit, QUICK_DEPTH, scored, seen, visited);
        if (scored.size() < Math.min(3, limit)) {
            searchRoots(roots, normalizedQuery, tokens, limit, DEEP_DEPTH, scored, seen, visited);
        }

        return scored.stream()
                .sorted(Comparator.comparingDouble(ScoredPath::score).reversed())
                .limit(limit)
                .map(ScoredPath::path)
                .toList();
    }

    private int searchRoots(
            List<Path> roots,
            String normalizedQuery,
            String[] tokens,
            int limit,
            int depth,
            List<ScoredPath> scored,
            Set<Path> seen,
            int visited) {
        for (Path root : roots) {
            if (scored.size() >= limit || visited >= MAX_VISITED || !Files.isDirectory(root)) {
                continue;
            }

            try (Stream<Path> stream = Files.walk(root, depth)) {
                stream.filter(Files::isRegularFile)
                        .filter(path -> !isSkippable(path))
                        .forEach(path -> {
                            if (scored.size() >= limit || seen.contains(path) || seen.size() >= MAX_VISITED) {
                                return;
                            }
                            seen.add(path);
                            String fileName = normalize(path.getFileName().toString());
                            if (!isLikelyMatch(fileName, normalizedQuery, tokens)) {
                                return;
                            }
                            scored.add(new ScoredPath(path, score(fileName, normalizedQuery, tokens)));
                        });
                visited = seen.size();
            } catch (IOException | RuntimeException ignored) {
                // Some file systems throw unchecked access errors while traversing.
                // Keep discovery best-effort instead of failing the whole command.
            }
        }
        return visited;
    }

    private boolean isLikelyMatch(String fileName, String normalizedQuery, String[] tokens) {
        if (fileName.contains(normalizedQuery)) {
            return true;
        }
        int tokenHits = 0;
        int nonBlank = 0;
        for (String token : tokens) {
            if (token == null || token.isBlank()) {
                continue;
            }
            nonBlank++;
            if (fileName.contains(token)) {
                tokenHits++;
            }
        }
        if (nonBlank == 0) {
            return false;
        }
        if (nonBlank == 1) {
            return tokenHits == 1;
        }
        return tokenHits >= Math.ceil(nonBlank * 0.7d);
    }

    private double score(String fileName, String normalizedQuery, String[] tokens) {
        double score = 0;
        if (fileName.equals(normalizedQuery)) {
            score += 120;
        }
        if (fileName.contains(normalizedQuery)) {
            score += 70;
        }
        for (String token : tokens) {
            if (token != null && !token.isBlank() && fileName.contains(token)) {
                score += 15;
            }
        }
        return score - Math.min(fileName.length(), 80) * 0.1d;
    }

    private List<Path> mergeRoots(List<Path> first, List<Path> second) {
        List<Path> merged = new ArrayList<>();
        Set<Path> seen = new HashSet<>();
        for (Path path : first) {
            addRoot(path, merged, seen);
        }
        for (Path path : second) {
            addRoot(path, merged, seen);
        }
        return merged;
    }

    private void addRoot(Path path, List<Path> merged, Set<Path> seen) {
        if (path == null) {
            return;
        }
        Path normalized = path.toAbsolutePath().normalize();
        if (seen.contains(normalized) || !Files.exists(normalized)) {
            return;
        }
        seen.add(normalized);
        merged.add(normalized);
    }

    private List<Path> discoverDriveRoots() {
        java.io.File[] roots = java.io.File.listRoots();
        if (roots == null || roots.length == 0) {
            return List.of();
        }
        List<Path> paths = new ArrayList<>(roots.length);
        for (java.io.File root : roots) {
            if (root != null) {
                paths.add(root.toPath());
            }
        }
        return paths;
    }

    private boolean isSkippable(Path path) {
        for (Path part : path) {
            if (SKIP_DIRS.contains(part.toString())) {
                return true;
            }
        }
        return false;
    }

    private String normalize(String value) {
        if (value == null) {
            return "";
        }
        return value.toLowerCase(Locale.ROOT)
                .replace('_', ' ')
                .replace('-', ' ')
                .replaceAll("\\s+", " ")
                .trim();
    }

    private record ScoredPath(Path path, double score) {

    }
}
