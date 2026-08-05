package com.staffroster.binlq.evaluation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.staffroster.binlq.model.NlqRequest;
import com.staffroster.binlq.model.NlqResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class EvaluationService {

    private static final Logger log = LoggerFactory.getLogger(EvaluationService.class);
    private static final Path LOG_FILE = Path.of("evaluation_results.jsonl");
    private static final ObjectMapper objectMapper = new ObjectMapper();

    public static void log(NlqRequest request, NlqResponse response, EvalMetrics metrics) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("timestamp", Instant.now().toString());
        entry.put("nlQuery", request.getNlQuery());
        entry.put("sqlQuery", response.getSqlQuery());
        entry.put("error", response.getError());
        entry.put("model", metrics.getModel());
        entry.put("promptTokens", metrics.getPromptTokens());
        entry.put("completionTokens", metrics.getCompletionTokens());
        entry.put("totalTokens", metrics.getTotalTokens());
        entry.put("latencyMs", metrics.getTotalLatencyMs());
        entry.put("toolCallCount", metrics.getToolCallCount());
        entry.put("calledTools", metrics.getCalledTools());
        entry.put("selfCorrectionAttempts", metrics.getSelfCorrectionAttempts());

        try {
            String line = objectMapper.writeValueAsString(entry) + System.lineSeparator();
            Files.writeString(LOG_FILE, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            log.error("Error in writing in JSONL file {}", e.getMessage());
        }
    }
}