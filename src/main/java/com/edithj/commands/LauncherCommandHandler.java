package com.edithj.commands;

import java.nio.file.Path;
import java.util.List;

import com.edithj.assistant.IntentType;
import com.edithj.desktop.DesktopFileService;
import com.edithj.desktop.SystemDesktopFileService;
import com.edithj.launcher.AppCatalogService;
import com.edithj.launcher.AppLauncherService;
import com.edithj.launcher.AppNameResolver;

public class LauncherCommandHandler implements CommandHandler {

    private final AppLauncherService launcherService;
    private final AppNameResolver appNameResolver;
    private final AppCatalogService appCatalogService;
    private final DesktopFileService desktopFileService;

    public LauncherCommandHandler() {
        this(new AppLauncherService(), new AppNameResolver(), new AppCatalogService(), new SystemDesktopFileService());
    }

    public LauncherCommandHandler(AppLauncherService launcherService) {
        this(launcherService, new AppNameResolver(), new AppCatalogService(), new SystemDesktopFileService());
    }

    public LauncherCommandHandler(AppLauncherService launcherService, AppNameResolver appNameResolver) {
        this(launcherService, appNameResolver, new AppCatalogService(), new SystemDesktopFileService());
    }

    public LauncherCommandHandler(AppLauncherService launcherService, AppNameResolver appNameResolver, DesktopFileService desktopFileService) {
        this(launcherService, appNameResolver, new AppCatalogService(), desktopFileService);
    }

    LauncherCommandHandler(AppLauncherService launcherService, AppNameResolver appNameResolver, AppCatalogService appCatalogService, DesktopFileService desktopFileService) {
        this.launcherService = launcherService;
        this.appNameResolver = appNameResolver;
        this.appCatalogService = appCatalogService;
        this.desktopFileService = desktopFileService;
    }

    @Override
    public IntentType intentType() {
        return IntentType.APP_LAUNCH;
    }

    @Override
    public String handle(CommandContext context) {
        String payload = sanitizePayload(context);
        if (payload.isBlank()) {
            return "Please specify an application to open. For example: open calculator, or open URL https://google.com.";
        }

        String appName = normalizeAppName(payload);
        if (appName.isBlank()) {
            return "I could not identify the app name. Try: launch notepad.";
        }

        String lookupName = normalizeLookupName(appName);

        if (!isLikelyUrl(lookupName)) {
            String resolvedApp = appNameResolver.resolveLaunchTarget(lookupName);
            if (!resolvedApp.isBlank()) {
                lookupName = resolvedApp;
            }

            var catalogEntry = appCatalogService.resolve(lookupName);
            if (catalogEntry.isPresent()) {
                lookupName = catalogEntry.get().launchTarget();
            }
        }

        try {
            String launchResult = launcherService.launchApp(lookupName);
            if (!isLikelyUrl(lookupName) && isLaunchFailure(launchResult)) {
                return attemptFileFallbackSafely(appName, launchResult);
            }
            return launchResult;
        } catch (Exception exception) {
            return genericError();
        }
    }

    private String normalizeAppName(String payload) {
        String appName = payload;
        if (appName.startsWith("app ")) {
            appName = appName.substring(4).trim();
        }
        // When intent routing occasionally classifies "open file <name>" as APP_LAUNCH,
        // strip the file token so alias/file matching uses only the target name.
        if (appName.startsWith("file ")) {
            appName = appName.substring(5).trim();
        }
        return appName;
    }

    private boolean isLikelyUrl(String value) {
        return value != null && value.matches("(?i)^[a-z][a-z0-9+.-]*:.*");
    }

    private String normalizeLookupName(String value) {
        if (value == null) {
            return "";
        }
        return value.toLowerCase()
                .replace('_', ' ')
                .replace('-', ' ')
                .replaceAll("\\s+", " ")
                .trim();
    }

    private boolean isLaunchFailure(String result) {
        if (result == null || result.isBlank()) {
            return true;
        }

        String normalized = result.trim().toLowerCase();
        return normalized.startsWith("could not") || normalized.startsWith("error");
    }

    private String attemptFileFallbackSafely(String originalQuery, String launchFailureMessage) {
        try {
            return attemptFileFallback(originalQuery, launchFailureMessage);
        } catch (RuntimeException exception) {
            return launchFailureMessage
                    + " I could not complete file search right now. "
                    + "Try again or specify a closer filename/alias.";
        }
    }

    private String attemptFileFallback(String originalQuery, String launchFailureMessage) {
        List<Path> candidates = desktopFileService.findFiles(normalizeLookupName(originalQuery), 5);
        if (candidates.isEmpty()) {
            return launchFailureMessage
                    + " I could not find a matching file either. "
                    + "Tip: register an app alias or keep the file in Desktop/Documents/Downloads/project folders.";
        }

        if (candidates.size() == 1) {
            return launcherService.launchApp(candidates.get(0).toString());
        }

        StringBuilder message = new StringBuilder();
        message.append("I could not find an app alias, but I found multiple likely files:\n");
        for (int i = 0; i < candidates.size(); i++) {
            message.append(i + 1).append(") ").append(candidates.get(i)).append("\n");
        }
        message.append("Tell me which one to open (for example: open file ")
                .append(candidates.get(0).getFileName())
                .append(").");
        return message.toString().trim();
    }
}
