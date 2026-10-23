package com.staffroster.binlq.benchmark;

import com.staffroster.binlq.evaluation.EvalMetrics;
import com.staffroster.binlq.evaluation.NlqExecutionResult;
import com.staffroster.binlq.evaluation.ResultNormalizer;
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
import java.nio.file.StandardCopyOption;
import java.util.*;

@SpringBootTest
public abstract class BenchmarkRunnerTest {

    @Autowired
    private NlqService nlqService;

    @Value("${spring.ai.openai.chat.options.model}")
    private String model;

    @Value("${semantic.level}")
    private String semanticLevel;

    @Value("${mcp.enabled}")
    private boolean mcpEnabled;

    @Autowired
    private ObjectMapper objectMapper;

    // se si vuole runnare solo delle question specifiche
    // es: "Q001" o "Q001,Q002". se vuoto = tutte
    @Value("${benchmark.question-ids:}")
    private String questionIdsFilter;

    // se si vuole cambiare il numero di ripetizioni per query, 3 di default
    @Value("${benchmark.reps-count:3}")
    private int numReps;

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

        Set<String> idsToRun = questionIdsFilter.isBlank()
                ? Set.of()
                : Set.of(questionIdsFilter.split("\\s*,\\s*"));

        // righe già presenti, raggruppate per queryId, e prossimo indice di rep per ciascuna
        Map<String, List<String>> linesById = new LinkedHashMap<>();
        Map<String, Integer> nextRep = new HashMap<>();
        if (Files.exists(outFile)) {
            for (String line : Files.readAllLines(outFile)) {
                if (line.isBlank()) continue;
                JsonNode n = objectMapper.readTree(line);
                String qid = n.get("queryId").asString();
                int rep = n.get("rep").asInt();
                linesById.computeIfAbsent(qid, k -> new ArrayList<>()).add(line);
                nextRep.merge(qid, rep + 1, Math::max);
            }
        }

        try (InputStream inputStream = Files.newInputStream(Path.of("benchmark.json"))) {
            JsonNode questions = objectMapper.readTree(inputStream);

            // ordine delle domande nel benchmark, usato per riscrivere il file
            List<String> orderedIds = new ArrayList<>();
            for (JsonNode q : questions) orderedIds.add(q.get("id").asString());

            for (JsonNode question : questions) {
                String id = question.get("id").asString();
                if (!idsToRun.isEmpty() && !idsToRun.contains(id)) {
                    continue;
                }

                String nlQuery = question.get("question").asString();
                int startRep = Math.max(nextRep.getOrDefault(id, 0),
                        linesById.getOrDefault(id, List.of()).size());
                List<String> newLines = new ArrayList<>();

                for (int r = 0; r < numReps; r++) {
                    int rep = startRep + r;
                    NlqRequest request = new NlqRequest();
                    request.setNlQuery(nlQuery);

                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("queryId", id);
                    entry.put("condition", condition);
                    entry.put("rep", rep);
                    entry.put("model", model);
                    entry.put("semanticLevel", semanticLevel);
                    entry.put("mcpEnabled", mcpEnabled);
                    entry.put("nlQuery", nlQuery);

                    try {
                        NlqExecutionResult result = nlqService.queryAndRepair(request);
                        EvalMetrics metrics = result.metrics();

                        var rawResults = result.response().getResults();
                        entry.put("predRows", rawResults != null ? ResultNormalizer.normalize(rawResults) : null);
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
                        entry.put("predRows", null);
                        entry.put("error", "Benchmark exception: " + e.getMessage());
                    }

                    newLines.add(objectMapper.writeValueAsString(entry));
                }

                linesById.computeIfAbsent(id, k -> new ArrayList<>()).addAll(newLines);
                writeGrouped(outFile, linesById, orderedIds);
            }
        }
    }

    // riscrive l'intero file raggruppato per domanda (ordine del benchmark), in modo atomico
    private void writeGrouped(Path outFile, Map<String, List<String>> linesById,
                              List<String> orderedIds) throws IOException {
        StringBuilder sb = new StringBuilder();
        Set<String> written = new HashSet<>();
        for (String id : orderedIds) {
            List<String> lines = linesById.get(id);
            if (lines == null) continue;
            lines.forEach(l -> sb.append(l).append(System.lineSeparator()));
            written.add(id);
        }
        // eventuali id non più presenti nel benchmark: in coda, senza perderli
        linesById.forEach((id, lines) -> {
            if (!written.contains(id)) {
                lines.forEach(l -> sb.append(l).append(System.lineSeparator()));
            }
        });

        Path tmp = outFile.resolveSibling(outFile.getFileName() + ".tmp");
        Files.writeString(tmp, sb.toString());
        Files.move(tmp, outFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

}
