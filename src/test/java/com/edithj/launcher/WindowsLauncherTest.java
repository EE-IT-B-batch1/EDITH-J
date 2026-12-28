package com.edithj.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;

class WindowsLauncherTest {

    @Test
    void previewLaunchCommand_mapsWordAliasToWinwordBinary() {
        WindowsLauncher launcher = new WindowsLauncher();

        assertEquals("winword.exe", launcher.previewLaunchCommand("word"));
        assertEquals("winword.exe", launcher.previewLaunchCommand("microsoft word"));
        assertEquals("winword.exe", launcher.previewLaunchCommand("ms word"));
    }
}
