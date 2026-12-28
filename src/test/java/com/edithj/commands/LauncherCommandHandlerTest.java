package com.edithj.commands;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

import com.edithj.desktop.DesktopFileService;
import com.edithj.desktop.FakeDesktopFileService;
import com.edithj.launcher.AppCatalogService;
import com.edithj.launcher.AppLauncherService;
import com.edithj.launcher.FakeLauncher;

class LauncherCommandHandlerTest {

    @Test
    void handle_withApplicationNameReturnsLaunchMessage() {
        FakeLauncher fakeLauncher = new FakeLauncher();
        LauncherCommandHandler handler = new LauncherCommandHandler(fakeLauncher);
        String response = handler.handle(new CommandHandler.CommandContext("launch", "notepad", "typed"));

        assertTrue(response != null && !response.isBlank(), "Response should not be null or blank");
        assertEquals("notepad.exe", fakeLauncher.lastOpenedApp());
    }

    @Test
    void handle_withURLReturnsOpenMessage() {
        FakeLauncher fakeLauncher = new FakeLauncher();
        LauncherCommandHandler handler = new LauncherCommandHandler(fakeLauncher);
        String response = handler.handle(new CommandHandler.CommandContext("launch", "https://example.com", "typed"));

        assertTrue(response != null && !response.isBlank(), "Response should not be null or blank");
        assertEquals("https://example.com", fakeLauncher.lastOpenedUrl());
    }

    @Test
    void handle_withoutTargetReturnsFriendlyMessage() {
        FakeLauncher fakeLauncher = new FakeLauncher();
        LauncherCommandHandler handler = new LauncherCommandHandler(fakeLauncher);
        String response = handler.handle(new CommandHandler.CommandContext("launch", "", "typed"));

        assertTrue(response.toLowerCase().contains("application") || response.toLowerCase().contains("url"));
        assertEquals(0, fakeLauncher.launchCount());
    }

    @Test
    void intentType_returnsAppLaunch() {
        LauncherCommandHandler handler = new LauncherCommandHandler(new FakeLauncher());

        assertTrue(handler.intentType().toString().contains("LAUNCH"));
    }

    @Test
    void handle_withBlankPayloadReturnsFriendlyMessage() {
        FakeLauncher fakeLauncher = new FakeLauncher();
        LauncherCommandHandler handler = new LauncherCommandHandler(fakeLauncher);
        String response = handler.handle(new CommandHandler.CommandContext("launch", "   ", "typed"));

        assertTrue(!response.isBlank());
        assertEquals(0, fakeLauncher.launchCount());
    }

    @Test
    void handle_whenAppLaunchFailsAndSingleFileFound_opensFile() {
        RecordingFallbackLauncher fakeLauncher = new RecordingFallbackLauncher() {
            @Override
            public String launchApp(String target) {
                launchedTargets.add(target);
                if (launchedTargets.size() == 1) {
                    return "Could not find or launch resume.";
                }
                return "Opening file " + target + ".";
            }
        };

        FakeDesktopFileService fakeDesktopFileService = new FakeDesktopFileService();
        fakeDesktopFileService.setSearchableFiles(List.of(Path.of("C:/Users/test/Documents/resume-final.pdf")));

        LauncherCommandHandler handler = new LauncherCommandHandler(fakeLauncher, new com.edithj.launcher.AppNameResolver(), fakeDesktopFileService);
        String response = handler.handle(new CommandHandler.CommandContext("launch", "resume", "typed"));

        assertTrue(response != null && !response.isBlank(), "Response should not be blank");
        assertEquals(2, fakeLauncher.launchedTargets.size());
        assertTrue(fakeLauncher.launchedTargets.get(1).toLowerCase().contains("resume-final.pdf"));
    }

    @Test
    void handle_whenAppLaunchFailsAndMultipleFilesFound_returnsNumberedChoices() {
        RecordingFallbackLauncher fakeLauncher = new RecordingFallbackLauncher() {
            @Override
            public String launchApp(String target) {
                launchedTargets.add(target);
                if (launchedTargets.size() == 1) {
                    return "Could not find or launch report.";
                }
                return "Opening file " + target + ".";
            }
        };

        FakeDesktopFileService fakeDesktopFileService = new FakeDesktopFileService();
        fakeDesktopFileService.setSearchableFiles(List.of(
                Path.of("C:/Users/test/Documents/report-q1.pdf"),
                Path.of("C:/Users/test/Desktop/report-summary.docx")));

        LauncherCommandHandler handler = new LauncherCommandHandler(fakeLauncher, new com.edithj.launcher.AppNameResolver(), fakeDesktopFileService);
        String response = handler.handle(new CommandHandler.CommandContext("launch", "report", "typed"));

        assertTrue(response.contains("1)"));
        assertTrue(response.contains("2)"));
        assertTrue(response.toLowerCase().contains("which one to open"));
    }

    @Test
    void handle_whenPayloadStartsWithFilePrefix_stripsPrefixBeforeLaunch() {
        FakeLauncher fakeLauncher = new FakeLauncher();
        LauncherCommandHandler handler = new LauncherCommandHandler(fakeLauncher);

        String response = handler.handle(new CommandHandler.CommandContext("open file os-index", "file os-index", "typed"));

        assertTrue(response != null && !response.isBlank());
        assertEquals("os index", fakeLauncher.lastOpenedApp());
    }

    @Test
    void handle_whenFileFallbackThrows_returnsHelpfulMessageNotGenericError() {
        RecordingFallbackLauncher fakeLauncher = new RecordingFallbackLauncher() {
            @Override
            public String launchApp(String target) {
                launchedTargets.add(target);
                return "Could not find or launch " + target + ".";
            }
        };

        DesktopFileService throwingFileService = new DesktopFileService() {
            @Override
            public Path downloadsPath() {
                return Path.of("C:/Users/test/Downloads");
            }

            @Override
            public List<Path> listRecentFiles(int limit) {
                return List.of();
            }

            @Override
            public List<Path> findFiles(String query, int limit) {
                throw new RuntimeException("simulated file search failure");
            }
        };

        LauncherCommandHandler handler = new LauncherCommandHandler(fakeLauncher, new com.edithj.launcher.AppNameResolver(), throwingFileService);
        String response = handler.handle(new CommandHandler.CommandContext("launch", "word", "typed"));

        assertTrue(response.toLowerCase().contains("could not complete file search"));
        assertTrue(!response.equals(handler.genericError()));
    }

    @Test
    void handle_resolvesWordFromAppCatalogBeforeFallback() {
        FakeLauncher fakeLauncher = new FakeLauncher();
        AppCatalogService catalogService = new AppCatalogService() {
            @Override
            public Optional<AppCatalogEntry> resolve(String query) {
                if (query != null && query.contains("word")) {
                    return Optional.of(new AppCatalogEntry("Microsoft Word", "C:/Program Files/Microsoft Office/root/Office16/WINWORD.EXE", "catalog"));
                }
                return Optional.empty();
            }
        };

        LauncherCommandHandler handler = new LauncherCommandHandler(fakeLauncher, new com.edithj.launcher.AppNameResolver(), catalogService, new FakeDesktopFileService());
        String response = handler.handle(new CommandHandler.CommandContext("launch", "microsoft word", "typed"));

        assertTrue(response != null && !response.isBlank());
        assertEquals("C:/Program Files/Microsoft Office/root/Office16/WINWORD.EXE", fakeLauncher.lastOpenedTarget());
    }

    private static class RecordingFallbackLauncher extends AppLauncherService {

        protected final List<String> launchedTargets = new ArrayList<>();

        @Override
        public String launchApp(String target) {
            launchedTargets.add(target);
            return "Launched " + target + ".";
        }
    }
}
