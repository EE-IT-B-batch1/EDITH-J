package com.edithj.speech;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;

public class AudioCapture {

    private static final int BUFFER_SIZE = 4_096;

    private final AudioFormat format;
    private final String preferredInputDeviceName;

    private volatile boolean recording;
    private volatile TargetDataLine microphone;
    private volatile Thread captureThread;

    private ByteArrayOutputStream pcmBuffer;
    private byte[] lastRecordingWav = new byte[0];

    public AudioCapture() {
        this(new AudioFormat(16_000.0f, 16, 1, true, false),
                SpeechAudioConfig.resolveInputDeviceName().orElse(null));
    }

    public AudioCapture(AudioFormat format) {
        this(format, null);
    }

    public AudioCapture(AudioFormat format, String preferredInputDeviceName) {
        this.format = format;
        this.preferredInputDeviceName = preferredInputDeviceName;
    }

    public synchronized void startRecording() {
        if (recording) {
            return;
        }

        TargetDataLine line = null;
        try {
            DataLine.Info info = new DataLine.Info(TargetDataLine.class, format);
            line = resolveInputLine(info);
            line.open(format);
            line.start();

            microphone = line;
            pcmBuffer = new ByteArrayOutputStream();
            recording = true;

            Thread thread = new Thread(this::captureLoop, "edithj-audio-capture");
            thread.setDaemon(true);
            captureThread = thread;
            thread.start();
        } catch (javax.sound.sampled.LineUnavailableException exception) {
            // Clean up audio line if it was partially initialized
            if (line != null) {
                try {
                    line.stop();
                    line.close();
                } catch (Exception ignored) {
                }
            }
            recording = false;
            microphone = null;
            pcmBuffer = null;
            captureThread = null;
            throw new IllegalStateException("Unable to start audio recording", exception);
        }
    }

    public synchronized byte[] stopRecording() {
        if (!recording) {
            return lastRecordingWav.clone();
        }

        recording = false;

        TargetDataLine line = microphone;
        if (line != null) {
            try {
                line.stop();
                line.close();
            } catch (Exception ignored) {
            }
        }

        Thread thread = captureThread;
        if (thread != null) {
            try {
                thread.join(300);
            } catch (InterruptedException interruptedException) {
                Thread.currentThread().interrupt();
            }
        }

        microphone = null;
        captureThread = null;

        byte[] pcmBytes = new byte[0];
        if (pcmBuffer != null) {
            try {
                pcmBytes = pcmBuffer.toByteArray();
            } catch (Exception ignored) {
            }
            pcmBuffer = null;
        }

        if (pcmBytes.length == 0) {
            lastRecordingWav = new byte[0];
            return new byte[0];
        }

        lastRecordingWav = toWav(pcmBytes);
        return lastRecordingWav.clone();
    }

    public synchronized boolean isRecording() {
        return recording;
    }

    public synchronized byte[] getLastRecordingWav() {
        return lastRecordingWav.clone();
    }

    private void captureLoop() {
        byte[] buffer = new byte[BUFFER_SIZE];
        while (recording) {
            TargetDataLine line = microphone;
            if (line == null) {
                break;
            }

            int read = line.read(buffer, 0, buffer.length);
            if (read > 0) {
                synchronized (this) {
                    if (pcmBuffer != null) {
                        pcmBuffer.write(buffer, 0, read);
                    }
                }
            }
        }
    }

    private byte[] toWav(byte[] pcmBytes) {
        try (ByteArrayInputStream input = new ByteArrayInputStream(pcmBytes); AudioInputStream audioStream = new AudioInputStream(input, format, pcmBytes.length / format.getFrameSize()); ByteArrayOutputStream output = new ByteArrayOutputStream()) {

            AudioSystem.write(audioStream, AudioFileFormat.Type.WAVE, output);
            return output.toByteArray();
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to encode recorded audio as WAV", exception);
        }
    }

    private TargetDataLine resolveInputLine(DataLine.Info info) throws javax.sound.sampled.LineUnavailableException {
        TargetDataLine preferredLine = resolvePreferredLine(info);
        if (preferredLine != null) {
            return preferredLine;
        }
        return (TargetDataLine) AudioSystem.getLine(info);
    }

    private TargetDataLine resolvePreferredLine(DataLine.Info info) throws javax.sound.sampled.LineUnavailableException {
        if (preferredInputDeviceName == null || preferredInputDeviceName.isBlank()) {
            return null;
        }

        String expectedName = preferredInputDeviceName.trim();
        for (Mixer.Info mixerInfo : AudioSystem.getMixerInfo()) {
            if (!mixerInfo.getName().equalsIgnoreCase(expectedName)) {
                continue;
            }

            Mixer mixer = AudioSystem.getMixer(mixerInfo);
            if (!mixer.isLineSupported(info)) {
                continue;
            }

            return (TargetDataLine) mixer.getLine(info);
        }
        return null;
    }
}
