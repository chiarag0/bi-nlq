package com.staffroster.binlq.service;


import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// dead code

@Service
public class LlmService {

    private static final Logger log =
            LoggerFactory.getLogger(LlmService.class);

    @Value("${openai.api.key}")
    private String apiKey;

    @Value("${openai.api.url}")
    private String apiUrl;

    @Value("${openai.model}")
    private String model;


    private static final String SELFCORRECTION_SECTION =
            "\n\n---\n" +
                    "You attempted to generate a SQL query, but it produced a PostgreSQL error.\n\n" +
                    "Generated SQL:\n%s\n\n" +
                    "PostgreSQL error:\n%s\n\n" +
                    "Analyze the error and generate a corrected SQL query, enclosed between ```sql and ```.";



    public String generate(String prompt, String nlQuery){
        Map<String, Object> requestBody = Map.of(
                "model", model,
                "temperature", 0,
                "prompt_cache_retention", "24h",
                "messages", List.of(
                        Map.of("role", "user", "content", prompt)
                )
        );

        log.debug("Sending {} the following NL query:\n{}",model, nlQuery);

        RestClient restClient = RestClient.create();

        Map<?,?> response = restClient.post()
                .uri(apiUrl)
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .body(requestBody)
                .retrieve()
                .body(Map.class);

        log.info("Full response from gateway:\n{}", response);

        List<?> choices = (List<?>) response.get("choices");
        Map<?,?> firstChoice = (Map<?,?>) choices.get(0);
        Map<?,?> message = (Map<?,?>) firstChoice.get("message");
        String content = (String) message.get("content");

        log.debug("Received LLM response:\n{}", content);

        return content;
    }




    public String generateSelfcorrectionSql(String fullPrompt, String generatedSql, String sqlError){
        String selfcorrectionPrompt = fullPrompt + String.format(SELFCORRECTION_SECTION, generatedSql, sqlError);

        Map<String, Object> requestBody = Map.of(
                "model", model,
                "temperature", 0,
                "messages", List.of(
                        Map.of("role", "user", "content", selfcorrectionPrompt)
                )
        );

        log.info("Sending self-correction request to LLM");

        RestClient restClient = RestClient.create();

        Map<?,?> response = restClient.post()
                .uri(apiUrl)
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .body(requestBody)
                .retrieve()
                .body(Map.class);

        List<?> choices = (List<?>) response.get("choices");
        Map<?,?> firstChoice = (Map<?,?>) choices.get(0);
        Map<?,?> message = (Map<?,?>) firstChoice.get("message");
        String content = (String) message.get("content");

        log.debug("Received new LLM response after self-correction:\n{}", content);

        return content;

    }
}
