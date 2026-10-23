package com.staffroster.binlq.benchmark;

import com.staffroster.binlq.evaluation.EvalMetrics;
import com.staffroster.binlq.evaluation.NlqExecutionResult;
import com.staffroster.binlq.model.NlqRequest;
import com.staffroster.binlq.service.NlqService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

@SpringBootTest
public class ExtraQuestionsTest {
    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) {
        registry.add(
                "spring.ai.openai.chat.options.model",
                () -> System.getProperty("benchmark.model")
        );
        registry.add("semantic.level", () -> System.getProperty("benchmark.semantic-level", "full"));
    }
    @Autowired
    private NlqService nlqService;

    @Value("${spring.ai.openai.chat.options.model}")
    private String model;

    @Autowired
    private ObjectMapper objectMapper;

    @Value("${benchmark.question-ids:}")
    private String questionIdsFilter;

    private static String sanitize(String model) {
        return model.replace("/", "-");
    }

    @Test
    void runExtraQuestions() throws IOException {
        Path outDir = Path.of("benchmark_results").resolve(sanitize(model));
        Files.createDirectories(outDir);
        Path outFile = outDir.resolve("extra_benchmark_results.jsonl");

        Set<String> idsToRun = questionIdsFilter.isBlank()
                ? Set.of()
                : Set.of(questionIdsFilter.split("\\s*,\\s*"));

        try(InputStream inputStream = Files.newInputStream(Path.of("benchmark_extra.json"))){
            JsonNode questions = objectMapper.readTree(inputStream);

            for (JsonNode question : questions) {
                String id = question.get("id").asString();
                if (!idsToRun.isEmpty() && !idsToRun.contains(id)) {
                    continue;
                }

                String nlQuery = question.get("question").asString();
                String category = question.get("category").asString();
                NlqRequest request = new NlqRequest();
                request.setNlQuery(nlQuery);

                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("queryId", id);
                entry.put("model", model);
                entry.put("category", category);
                entry.put("nlQuery", nlQuery);

                try {
                    NlqExecutionResult result = nlqService.queryAndRepair(request);
                    EvalMetrics metrics = result.metrics();

                    entry.put("predRows", result.response().getResults());
                    entry.put("sqlQuery", result.response().getSqlQuery());
                    entry.put("error", result.response().getError());
                    entry.put("chainOfThought", result.response().getChainOfThought());
                } catch (Exception e) {
                    entry.put("sqlQuery", null);
                    entry.put("predRows", null);
                    entry.put("chainOfThought", null);
                    entry.put("error", "Benchmark exception: " + e.getMessage());
                }
                Files.writeString(outFile,objectMapper.writeValueAsString(entry) + System.lineSeparator(),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        }

    }
}
