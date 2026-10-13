package com.staffroster.binlq.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.staffroster.binlq.evaluation.ResultNormalizer;
import com.staffroster.binlq.service.QueryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;


@SpringBootTest
public class GoldRunnerTest {

    @Autowired
    private QueryService queryService;


    @Value("${benchmark.question-ids:}")
    private String questionIdsFilter;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void runGoldQueries() throws IOException {
        Set<String> idsToRun = questionIdsFilter.isBlank()
                ? Set.of()
                : Set.of(questionIdsFilter.split("\\s*,\\s*"));

        Path outFile = Path.of("gold_results.jsonl");

        try (InputStream inputStream = Files.newInputStream(Path.of("benchmark.json"))) {
            JsonNode questions = objectMapper.readTree(inputStream);

            for (JsonNode question : questions) {
                String id = question.get("id").asText();
                if (!idsToRun.isEmpty() && !idsToRun.contains(id)) {
                    continue;
                }

                String goldSql = question.get("gold_sql").asText();

                ObjectNode entry = objectMapper.createObjectNode();
                entry.put("queryId", id);

                if (goldSql == null || goldSql.isBlank()) {
                    entry.putNull("rows");
                    entry.put("error", "gold_sql mancante");
                } else {
                    QueryService.QueryResult result = queryService.execute(goldSql);
                    if (result.error() != null) {
                        entry.putNull("rows");
                        entry.put("error", result.error());
                    } else {
                        entry.set("rows", objectMapper.valueToTree(ResultNormalizer.normalize(result.result())));
                        entry.putNull("error");
                    }
                }

                Files.writeString(outFile, objectMapper.writeValueAsString(entry) + System.lineSeparator(),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        }
    }
}
