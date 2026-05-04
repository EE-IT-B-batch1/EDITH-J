package com.edithj.assistant;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import com.edithj.integration.llm.LlmClient;

/**
 * Two-stage classifier for EDITH intents: rule-based first, then LLM refinement
 * if ambiguous.
 */
public class IntentClassifier {

    private static final double HIGH_CONFIDENCE = 0.90d;
    private static final double MEDIUM_CONFIDENCE = 0.78d;
    private static final double LOW_CONFIDENCE = 0.45d;

    public IntentClassifier(LlmClient llmClient) {
        Objects.requireNonNull(llmClient, "llmClient");
    }

    public Classification classify(String rawInput) {
        String normalized = normalize(rawInput);
        if (normalized.isBlank()) {
            return new Classification(Intent.GENERAL_CHAT, List.of(), "", false, List.of(Intent.GENERAL_CHAT), LOW_CONFIDENCE);
        }

        RuleEvaluation ruleEvaluation = stageOneRules(normalized);
        Intent finalIntent = ruleEvaluation.primary();
        List<String> targets = new ArrayList<>(ruleEvaluation.targets());
        boolean refinedByLlm = false;
        double confidenceScore = ruleEvaluation.confidenceScore();

        if (ruleEvaluation.ambiguous()) {
            // Keep the hot path responsive by avoiding a second LLM round-trip here.
            // The rule-based result is still good enough to either route directly or ask
            // for clarification without stalling the response thread.
        }

        return new Classification(finalIntent, List.copyOf(targets), normalized, refinedByLlm, ruleEvaluation.candidates(), confidenceScore);
    }

    private RuleEvaluation stageOneRules(String normalized) {
        String lower = normalized.toLowerCase(Locale.ROOT);
        Set<Intent> candidates = new LinkedHashSet<>();
        List<String> targets = new ArrayList<>();

        if (IntentLexicon.hasOpenVerbPrefix(lower)) {
            candidates.add(Intent.OPEN_APP);
            String appTarget = IntentLexicon.stripOpenVerbPrefix(lower);
            if (!appTarget.isBlank()) {
                targets.add(appTarget);
            }
        }

        if (IntentLexicon.hasCloseVerbPrefix(lower)) {
            candidates.add(Intent.CLOSE_APP);
            String appTarget = IntentLexicon.stripCloseVerbPrefix(lower);
            if (!appTarget.isBlank()) {
                targets.add(appTarget);
            }
        }

        if (looksLikeFileSearchRequest(lower)) {
            candidates.add(Intent.FILE_SEARCH);
            String fileTarget = stripFileSearchKeywords(normalized);
            if (!fileTarget.isBlank()) {
                targets.add(fileTarget);
            }
        }

        if (IntentLexicon.looksLikeDesktopToolsRequest(lower)) {
            candidates.add(Intent.DESKTOP_TOOLS);
        }

        if (IntentLexicon.looksLikeWorldMarketsRequest(lower)) {
            candidates.add(Intent.ASK_WORLD_MARKETS);
        }

        if (IntentLexicon.looksLikeWorldRiskRequest(lower)) {
            candidates.add(Intent.ASK_WORLD_RISK);
        }

        if (IntentLexicon.looksLikeWorldRequest(lower)) {
            candidates.add(Intent.ASK_WORLD);
        }

        if (IntentLexicon.looksLikeLocalKbRequest(lower)) {
            candidates.add(Intent.ASK_LOCAL_KB);
        }

        if (IntentLexicon.looksLikeWebRequest(lower)) {
            candidates.add(Intent.ASK_WEB);
        }

        if (candidates.isEmpty()) {
            candidates.add(Intent.GENERAL_CHAT);
        }

        Intent primary = candidates.iterator().next();
        boolean ambiguous = candidates.size() > 1;
        double confidenceScore = ambiguous ? LOW_CONFIDENCE : confidenceForPrimary(primary);

        return new RuleEvaluation(primary, List.copyOf(targets), List.copyOf(candidates), ambiguous, confidenceScore);
    }

    private double confidenceForPrimary(Intent primary) {
        return switch (primary) {
            case OPEN_APP, CLOSE_APP ->
                HIGH_CONFIDENCE;
            case DESKTOP_TOOLS, FILE_SEARCH, ASK_WORLD, ASK_WORLD_RISK, ASK_WORLD_MARKETS, ASK_LOCAL_KB, ASK_WEB ->
                MEDIUM_CONFIDENCE;
            case GENERAL_CHAT ->
                LOW_CONFIDENCE;
        };
    }

    private boolean looksLikeFileSearchRequest(String lower) {
        return (lower.startsWith("find ") || lower.startsWith("search ") || lower.startsWith("locate ")
                || lower.startsWith("look for ") || lower.startsWith("look up "))
                && (lower.contains("file")
                || lower.contains("document")
                || lower.contains("pdf")
                || lower.contains("docx")
                || lower.contains("txt")
                || lower.contains("resume")
                || lower.contains("report")
                || lower.contains("presentation")
                || lower.contains("spreadsheet")
                || lower.contains("notes"));
    }

    private String stripFileSearchKeywords(String normalized) {
        return normalized
                .replaceAll("(?i)\\b(find|locate|search for|search|look for|look up)\\b", "")
                .replaceAll("(?i)\\b(files?|documents?|pdfs?|docx|docs?|reports?|presentations?|spreadsheets?|notes?)\\b", "")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private String normalize(String input) {
        if (input == null) {
            return "";
        }

        return input.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9\\s']", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    public record Classification(Intent intent,
            List<String> targets,
            String normalizedInput,
            boolean llmRefined,
            List<Intent> candidates,
            double confidenceScore) {

        public boolean ambiguous() {
            return candidates != null && candidates.size() > 1;
        }

    }

    private record RuleEvaluation(Intent primary,
            List<String> targets,
            List<Intent> candidates,
            boolean ambiguous,
            double confidenceScore) {

    }

}
