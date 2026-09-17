package com.staffroster.binlq.benchmark;

import com.staffroster.binlq.evaluation.EvalMetrics;
import com.staffroster.binlq.evaluation.NlqExecutionResult;
import com.staffroster.binlq.model.NlqRequest;
import com.staffroster.binlq.service.NlqService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;

@SpringBootTest
public abstract class BenchmarkRunnerTest {

    private final int REPS = 3;

    @Autowired
    private NlqService nlqService;

    @Value("${spring.ai.openai.chat.options.model}")
    private String model;

    @Value("${semantic.level}")
    private String semanticLayer;

    @Autowired
    private ObjectMapper objectMapper;

    protected abstract String condition();

    private static String sanitize(String model) {
        return model.replace("/", "-");
    }

    @Test
    void runBenchmark() throws IOException {
        String condition = condition();
        Path outDir = Path.of("benchmark_results").resolve(sanitize(model));
        Files.createDirectories(outDir);
        Path outFile = outDir.resolve("benchmark_results_" + condition + ".jsonl");

        try(InputStream inputStream = Files.newInputStream(Path.of("benchmark.json"))){
            JsonNode questions = objectMapper.readTree(inputStream);

            for (JsonNode question : questions){
                String id = question.get("id").asString();
                String nlQuery = question.get("question").asString();

                for(int r = 0; r < REPS; r++){
                    NlqRequest request = new NlqRequest();
                    request.setNlQuery(nlQuery);

                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("queryId",id);
                    entry.put("condition",condition);
                    entry.put("rep",r);
                    entry.put("model",model);
                    entry.put("nlQuery",nlQuery);

                    try{
                        NlqExecutionResult result = nlqService.queryAndRepair(request);
                        EvalMetrics metrics = result.metrics();

                        entry.put("sqlQuery", result.response().getSqlQuery());
                        entry.put("error", result.response().getError());
                        entry.put("promptTokens", metrics.getPromptTokens());
                        entry.put("completionTokens", metrics.getCompletionTokens());
                        entry.put("totalTokens", metrics.getTotalTokens());
                        entry.put("latencyMs", metrics.getTotalLatencyMs());
                        entry.put("toolCallCount", metrics.getToolCallCount());
                        entry.put("calledTools", metrics.getCalledTools());
                        entry.put("selfCorrectionAttempts", metrics.getSelfCorrectionAttempts());

                    } catch (Exception e) {
                        entry.put("sqlQuery", null);
                        entry.put("error", "Benchmark exception: " + e.getMessage());
                    }

                    Files.writeString(outFile,objectMapper.writeValueAsString(entry) + System.lineSeparator(),
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                }
            }

        }
    }

}
