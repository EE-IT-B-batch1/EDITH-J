package com.edithj.assistant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.edithj.integration.llm.LlmClient;

class IntentClassifierTest {

    @Test
    void classify_blankInputFallsBackToGeneralChatWithoutLlmRefinement() {
        IntentClassifier classifier = new IntentClassifier(prompt -> {
            throw new AssertionError("LLM should not be called for blank input");
        });

        IntentClassifier.Classification classification = classifier.classify("   ");

        assertEquals(Intent.GENERAL_CHAT, classification.intent());
        assertTrue(classification.targets().isEmpty());
        assertFalse(classification.llmRefined());
        assertTrue(classification.confidenceScore() <= 0.50d);
    }

    @Test
    void classify_openCommandExtractsLaunchTarget() {
        IntentClassifier classifier = new IntentClassifier(prompt -> "unused");

        IntentClassifier.Classification classification = classifier.classify("Open calculator");

        assertEquals(Intent.OPEN_APP, classification.intent());
        assertEquals("calculator", classification.targets().get(0));
        assertFalse(classification.llmRefined());
        assertTrue(classification.confidenceScore() >= 0.80d);
    }

    @Test
    void classify_ambiguousInputUsesLlmRefinementWhenAvailable() {
        LlmClient llmClient = prompt -> """
                {
                  "intent": "ASK_LOCAL_KB",
                  "targets": ["architecture notes"]
                }
                """;
        IntentClassifier classifier = new IntentClassifier(llmClient);

        IntentClassifier.Classification classification = classifier.classify("open notes from our documents");

        assertEquals(Intent.ASK_LOCAL_KB, classification.intent());
        assertEquals("architecture notes", classification.targets().get(0));
        assertTrue(classification.llmRefined());
        assertTrue(classification.candidates().size() > 1);
        assertTrue(classification.confidenceScore() >= 0.80d);
    }

    @Test
    void classify_onlineNlpFailureUsesCooldownToAvoidRepeatedProviderHits() {
        AtomicInteger callCount = new AtomicInteger();
        IntentClassifier classifier = new IntentClassifier(prompt -> {
            callCount.incrementAndGet();
            return "Groq request failed with HTTP 503";
        });

        IntentClassifier.Classification first = classifier.classify("open notes from our documents");
        IntentClassifier.Classification second = classifier.classify("open notes from our documents");

        assertEquals(Intent.OPEN_APP, first.intent());
        assertEquals(Intent.OPEN_APP, second.intent());
        assertEquals(1, callCount.get());
        assertFalse(first.llmRefined());
        assertFalse(second.llmRefined());
    }
}
