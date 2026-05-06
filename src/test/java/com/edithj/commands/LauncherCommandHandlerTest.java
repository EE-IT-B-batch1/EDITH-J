package com.edithj.commands;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

import com.edithj.desktop.FakeDesktopFileService;
import com.edithj.launcher.AppLauncherService;
import com.edithj.launcher.FakeLauncher;

class LauncherCommandHandlerTest {

    @Test
    void handle_withApplicationNameReturnsLaunchMessage() {
        FakeLauncher fakeLauncher = new FakeLauncher();
        LauncherCommandHandler handler = new LauncherCommandHandler(fakeLauncher);
        String response = handler.handle(new CommandHandler.CommandContext("launch", "notepad", "typed"));

        assertTrue(response != null && !response.isBlank(), "Response should not be null or blank");
        assertEquals("notepad", fakeLauncher.lastOpenedApp());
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

    private static class RecordingFallbackLauncher extends AppLauncherService {

        protected final List<String> launchedTargets = new ArrayList<>();

        @Override
        public String launchApp(String target) {
            launchedTargets.add(target);
            return "Launched " + target + ".";
        }
    }
}
