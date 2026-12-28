package com.edithj.launcher;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Windows-specific app launcher using ProcessBuilder and common Windows app
 * paths. Supports built-in apps, program files directories, and direct
 * executables.
 */
public class WindowsLauncher {

    // Map of common app names to Windows executable names or paths
    private static final Map<String, String> APPS = new HashMap<>();

    static {
        // System apps (usually in System32)
        APPS.put("notepad", "notepad.exe");
        APPS.put("calc", "calc.exe");
        APPS.put("calculator", "calc.exe");
        APPS.put("paint", "mspaint.exe");
        APPS.put("wordpad", "wordpad.exe");
        APPS.put("task manager", "taskmgr.exe");
        APPS.put("explorer", "explorer.exe");
        APPS.put("cmd", "cmd.exe");
        APPS.put("powershell", "powershell.exe");
        APPS.put("settings", "ms-settings:");
        APPS.put("clock", "ms-clock:");
        APPS.put("weather", "ms-weather:");
        APPS.put("mail", "outlook.exe");
        APPS.put("calendar", "outlookcal.exe");
        APPS.put("word", "winword.exe");
        APPS.put("microsoft word", "winword.exe");
        APPS.put("ms word", "winword.exe");

        // Browser shortcuts
        APPS.put("chrome", "chrome.exe");
        APPS.put("firefox", "firefox.exe");
        APPS.put("edge", "msedge.exe");
        APPS.put("internet explorer", "iexplore.exe");
    }

    private static final String[] COMMON_PATHS = {
        System.getenv("ProgramFiles"),
        System.getenv("ProgramFiles(x86)"),
        "C:\\Program Files",
        "C:\\Program Files (x86)",
        System.getenv("AppData") + "\\Microsoft\\Windows\\Start Menu\\Programs"
    };

    /**
     * Resolve and launch an app by name. Tries known apps first, then searches
     * common program paths.
     *
     * @param appName the app name
     * @return true if launch succeeded, false otherwise
     */
    public boolean launch(String appName) {
        if (appName == null || appName.isBlank()) {
            return false;
        }

        String normalized = appName.toLowerCase().trim();

        try {
            // Check if it's a known app
            String exe = APPS.get(normalized);
            if (exe != null) {
                if (tryLaunch(exe)) {
                    return true;
                }

                String discoveredExecutable = findExecutableByBinaryName(exe);
                if (discoveredExecutable != null) {
                    return tryLaunch(discoveredExecutable);
                }

                if (!exe.equalsIgnoreCase(normalized)) {
                    discoveredExecutable = findExecutableByBinaryName(normalized.endsWith(".exe") ? normalized : normalized + ".exe");
                    if (discoveredExecutable != null) {
                        return tryLaunch(discoveredExecutable);
                    }
                }

                return false;
            }

            // Try direct executable name
            if (tryLaunch(normalized)) {
                return true;
            }

            // Search in common paths
            String executable = findExecutable(normalized);
            if (executable != null) {
                return tryLaunch(executable);
            }

            return false;
        } catch (IOException exception) {
            return false;
        }
    }

    public String previewLaunchCommand(String appName) {
        if (appName == null || appName.isBlank()) {
            return "";
        }

        String normalized = appName.toLowerCase().trim();
        String mapped = APPS.getOrDefault(normalized, appName.trim());

        if (mapped.startsWith("ms-")) {
            return "cmd /c start " + mapped;
        }

        return mapped;
    }

    public String previewUrlCommand(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        return "cmd /c start \"\" \"" + url + "\"";
    }

    /**
     * Open a URL in the default browser.
     */
    public boolean launchUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }

        try {
            // Use cmd /c start to open URL in default application
            ProcessBuilder pb = new ProcessBuilder("cmd", "/c", "start", "", url);
            pb.start();
            return true;
        } catch (IOException exception) {
            return false;
        }
    }

    /**
     * Try to launch an executable. Supports: - Direct commands (calc.exe,
     * notepad.exe) - Registry URLs (ms-settings:, ms-clock:) - Full paths
     */
    private boolean tryLaunch(String executable) throws IOException {
        if (shouldOpenAsPath(executable)) {
            return tryLaunchPath(executable);
        }

        if (executable.startsWith("ms-")) {
            // Handle registry (ms-settings:, ms-clock:, etc.)
            try {
                ProcessBuilder pb = new ProcessBuilder("cmd", "/c", "start", executable);
                pb.start();
                return true;
            } catch (IOException exception) {
                return false;
            }
        }

        try {
            ProcessBuilder pb = new ProcessBuilder(executable);
            pb.start();
            return true;
        } catch (IOException exception) {
            return false;
        }
    }

    private boolean shouldOpenAsPath(String executable) {
        if (executable == null || executable.isBlank()) {
            return false;
        }

        String normalized = executable.trim().toLowerCase();
        if (normalized.endsWith(".lnk") || normalized.endsWith(".url")) {
            return true;
        }

        return new File(executable).exists() || normalized.contains("\\") || normalized.contains("/");
    }

    private boolean tryLaunchPath(String executable) {
        try {
            ProcessBuilder pb = new ProcessBuilder("cmd", "/c", "start", "", executable);
            pb.start();
            return true;
        } catch (IOException exception) {
            return false;
        }
    }

    /**
     * Search for an executable in common program directories.
     */
    private String findExecutable(String appName) {
        String exeName = appName.contains(".") ? appName : appName + ".exe";

        for (String basePath : COMMON_PATHS) {
            if (basePath == null || basePath.isBlank()) {
                continue;
            }

            File path = new File(basePath);
            if (!path.exists()) {
                continue;
            }

            // Search one level deep
            File[] dirs = path.listFiles(File::isDirectory);
            if (dirs == null) {
                continue;
            }

            for (File dir : dirs) {
                File exe = new File(dir, exeName);
                if (exe.exists() && exe.canExecute()) {
                    return exe.getAbsolutePath();
                }
            }
        }

        return null;
    }

    private String findExecutableByBinaryName(String binaryName) {
        if (binaryName == null || binaryName.isBlank()) {
            return null;
        }

        String targetName = binaryName.toLowerCase().trim();

        // 1. Fast path: Check Windows App Paths Registry
        String regPath = lookupAppPathRegistry(targetName);
        if (regPath != null && new File(regPath).exists()) {
            return regPath;
        }

        // 2. Fallback: Safe file walk ignoring AccessDeniedExceptions
        for (String basePath : COMMON_PATHS) {
            if (basePath == null || basePath.isBlank()) {
                continue;
            }

            File root = new File(basePath);
            if (!root.exists()) {
                continue;
            }

            try {
                final String[] foundPath = new String[1];
                Files.walkFileTree(root.toPath(), java.util.EnumSet.noneOf(java.nio.file.FileVisitOption.class), 4, new java.nio.file.SimpleFileVisitor<Path>() {
                    @Override
                    public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attrs) {
                        if (file.getFileName().toString().equalsIgnoreCase(targetName)) {
                            foundPath[0] = file.toAbsolutePath().toString();
                            return java.nio.file.FileVisitResult.TERMINATE;
                        }
                        return java.nio.file.FileVisitResult.CONTINUE;
                    }

                    @Override
                    public java.nio.file.FileVisitResult visitFileFailed(Path file, IOException exc) {
                        // Skip folders like WindowsApps without aborting the entire search
                        return java.nio.file.FileVisitResult.CONTINUE;
                    }
                });
                
                if (foundPath[0] != null) {
                    return foundPath[0];
                }
            } catch (IOException | RuntimeException ignored) {
                // Best-effort search only.
            }
        }

        return null;
    }

    private String lookupAppPathRegistry(String exeName) {
        String[] keys = {
            "HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\App Paths\\" + exeName,
            "HKCU\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\App Paths\\" + exeName
        };

        for (String key : keys) {
            try {
                ProcessBuilder pb = new ProcessBuilder("reg", "query", key, "/ve");
                Process p = pb.start();
                try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (line.contains("REG_SZ")) {
                            String[] parts = line.split("REG_SZ");
                            if (parts.length > 1) {
                                String path = parts[1].trim();
                                if (path.startsWith("\"") && path.endsWith("\"")) {
                                    path = path.substring(1, path.length() - 1);
                                }
                                return path;
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }
}
