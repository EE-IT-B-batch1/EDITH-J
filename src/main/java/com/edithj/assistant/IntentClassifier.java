package com.edithj.assistant;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.edithj.integration.llm.LlmClient;

/**
 * Two-stage classifier for EDITH intents: rule-based first, then optional
 * online LLM refinement when the rule-based result is ambiguous and the
 * networked model can help disambiguate.
 */
public class IntentClassifier {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final double HIGH_CONFIDENCE = 0.90d;
    private static final double MEDIUM_CONFIDENCE = 0.78d;
    private static final double LOW_CONFIDENCE = 0.45d;
    private static final long ONLINE_NLP_FAILURE_COOLDOWN_MILLIS = 30_000L;

    private final LlmClient llmClient;
    private final AtomicLong onlineNlpRetryAfterMillis = new AtomicLong(0L);

    public IntentClassifier(LlmClient llmClient) {
        this.llmClient = Objects.requireNonNull(llmClient, "llmClient");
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

        if (ruleEvaluation.ambiguous() || confidenceScore < MEDIUM_CONFIDENCE) {
            LlmRefinement refinement = refineWithLlm(normalized, ruleEvaluation);
            if (refinement != null) {
                finalIntent = refinement.intent();
                targets = refinement.targets().isEmpty() ? targets : new ArrayList<>(refinement.targets());
                refinedByLlm = true;
                confidenceScore = Math.max(confidenceScore, refinement.confidenceScore());
            }
        }

        return new Classification(finalIntent, List.copyOf(targets), normalized, refinedByLlm, ruleEvaluation.candidates(), confidenceScore);
    }

    private LlmRefinement refineWithLlm(String normalizedInput, RuleEvaluation ruleEvaluation) {
        if (llmClient == null) {
            return null;
        }

        long now = System.currentTimeMillis();
        long retryAfter = onlineNlpRetryAfterMillis.get();
        if (retryAfter > now) {
            return null;
        }

        String prompt = buildRefinementPrompt(normalizedInput, ruleEvaluation);
        String reply;
        try {
            reply = llmClient.generateReply(prompt);
        } catch (RuntimeException exception) {
            onlineNlpRetryAfterMillis.set(now + ONLINE_NLP_FAILURE_COOLDOWN_MILLIS);
            return null;
        }

        if (reply == null || reply.isBlank() || looksLikeProviderFailure(reply)) {
            onlineNlpRetryAfterMillis.set(now + ONLINE_NLP_FAILURE_COOLDOWN_MILLIS);
            return null;
        }

        try {
            String cleaned = stripCodeFences(reply.trim());
            JsonNode root = OBJECT_MAPPER.readTree(cleaned);
            String intentValue = root.path("intent").asText("").trim();
            Intent intent = parseIntent(intentValue);
            if (intent == null) {
                onlineNlpRetryAfterMillis.set(now + ONLINE_NLP_FAILURE_COOLDOWN_MILLIS);
                return null;
            }

            List<String> targets = new ArrayList<>();
            JsonNode targetsNode = root.path("targets");
            if (targetsNode.isArray()) {
                for (JsonNode node : targetsNode) {
                    String value = node.asText("").trim();
                    if (!value.isBlank()) {
                        targets.add(value);
                    }
                }
            }

            double confidence = root.path("confidence").asDouble(HIGH_CONFIDENCE);
            if (confidence <= 0.0d) {
                confidence = HIGH_CONFIDENCE;
            }

            onlineNlpRetryAfterMillis.set(0L);
            return new LlmRefinement(intent, List.copyOf(targets), confidence);
        } catch (IOException exception) {
            onlineNlpRetryAfterMillis.set(now + ONLINE_NLP_FAILURE_COOLDOWN_MILLIS);
            return null;
        } catch (RuntimeException exception) {
            onlineNlpRetryAfterMillis.set(now + ONLINE_NLP_FAILURE_COOLDOWN_MILLIS);
            return null;
        }
    }

    private String buildRefinementPrompt(String normalizedInput, RuleEvaluation ruleEvaluation) {
        String candidates = ruleEvaluation.candidates().stream()
                .map(Enum::name)
                .reduce((left, right) -> left + ", " + right)
                .orElse("GENERAL_CHAT");

        return "You are an intent classifier for EDITH-J. "
                + "Return strict JSON only with keys intent, targets, confidence. "
                + "Allowed intents: " + candidates + ". "
                + "Choose the single best intent for the user input. "
                + "If the request is for opening an app, use OPEN_APP and put the app name in targets. "
                + "If the request is for searching or opening a file, use FILE_SEARCH or DESKTOP_TOOLS as appropriate and put the search phrase in targets. "
                + "If the request is general chat, use GENERAL_CHAT and an empty targets array. "
                + "Input: " + normalizedInput;
    }

    private Intent parseIntent(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }

        try {
            return Intent.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private boolean looksLikeProviderFailure(String reply) {
        String lower = reply.toLowerCase(Locale.ROOT);
        return lower.startsWith("missing api key")
                || lower.startsWith("invalid provider endpoint")
                || lower.startsWith("unable to reach")
                || lower.contains("request failed with http")
                || lower.startsWith("ai provider failover attempted")
                || lower.startsWith("i could not generate a response")
                || lower.contains("failed to fetch");
    }

    private String stripCodeFences(String reply) {
        String trimmed = reply == null ? "" : reply.trim();
        if (trimmed.startsWith("```")) {
            trimmed = trimmed.replaceFirst("(?s)^```(?:json)?\\s*", "");
            trimmed = trimmed.replaceFirst("(?s)\\s*```$", "");
        }
        return trimmed.trim();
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

    private record LlmRefinement(Intent intent,
            List<String> targets,
            double confidenceScore) {

    }

}
