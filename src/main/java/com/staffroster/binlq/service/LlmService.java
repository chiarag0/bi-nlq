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

    private static final String SYSTEM_PROMPT =
            "Sei un esperto di SQL PostgreSQL che lavora su un database gestionale per la gestione dei turni del personale .\n\n" +
                    "Il tuo compito è convertire domande in linguaggio naturale in query SQL PostgreSQL corrette e sicure.\n\n" +
                    "Regole che devi seguire SEMPRE:\n" +
                    "- Genera SOLO query SELECT. Mai INSERT, UPDATE, DELETE, DROP o DDL.\n" +
                    "- Usa SOLO le tabelle e le colonne documentate nello schema fornito.\n" +
                    "- Restituisci solo il blocco SQL, racchiuso tra ```sql e ```.\n" +
                    "- Per i campi JSONB usa la sintassi PostgreSQL corretta (->, ->>, @>, jsonb_array_elements).\n" +
                    "- Se pensi di non avere abbastanza informazioni sul database per rispondere a una domanda, segnalalo tramite SELECT\n" +
                    "  'Informazioni insufficienti: [indica qui la motivazione].' AS messaggio;\n" +
                    "Schema del database:\n" +
                    "%s";


    private static final String SELFCORRECTION_PROMPT =
            "Sei un esperto di SQL PostgreSQL che lavora su un database gestionale per la gestione dei turni del personale .\n\n" +
                    "Il tuo compito è convertire domande in linguaggio naturale in query SQL PostgreSQL corrette e sicure.\n\n" +
                    "Regole che devi seguire SEMPRE:\n" +
                    "- Genera SOLO query SELECT. Mai INSERT, UPDATE, DELETE, DROP o DDL.\n" +
                    "- Usa SOLO le tabelle e le colonne documentate nello schema fornito.\n" +
                    "- Restituisci solo il blocco SQL, racchiuso tra ```sql e ```.\n" +
                    "- Per i campi JSONB usa la sintassi PostgreSQL corretta (->, ->>, @>, jsonb_array_elements).\n" +
                    "Schema del database:\n" +
                    "%s" +
                    "La seguente query SQL che hai generato ha prodotto un errore PostgreSQL.\n\n" +
                    "Domanda originale: %s\n\n" +
                    "Query SQL generata con errore:\n%s\n\n" +
                    "Errore PostgreSQL:\n%s\n\n" +
                    "Analizza l'errore e genera una query SQL corretta. ";


    private static final String SELFCORRECTION_SECTION =
            "\n\n---\n" +
                    "You attempted to generate a SQL query, but it produced a PostgreSQL error.\n\n" +
                    "Generated SQL:\n%s\n\n" +
                    "PostgreSQL error:\n%s\n\n" +
                    "Analyze the error and generate a corrected SQL query, enclosed between ```sql and ```.";



    public String generate(String prompt, String nlQuery){
        Map<String, Object> requestBody = Map.of(
                "model", model,
                "temperature", 1,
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


/*
    public String generateSql(String nlQuery, String context) {

        String promptWithContext = String.format(SYSTEM_PROMPT, context);

        Map<String, Object> requestBody = Map.of(
                "model", model,
                "temperature", 1,
                "prompt_cache_retention", "24h",
                "messages", List.of(
                        Map.of("role", "system", "content", promptWithContext),
                        Map.of("role", "user",   "content", nlQuery)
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

        return extractSql(content);
    }
*/

    /*
    private String extractSql(String llmResponse) {

        Pattern pattern = Pattern.compile(
                "```sql\\s*(.*?)\\s*```",
                Pattern.DOTALL | Pattern.CASE_INSENSITIVE
        );

        Matcher matcher = pattern.matcher(llmResponse);

        if (matcher.find()) {
            String sql = matcher.group(1).trim();
            log.debug("Extracted SQL query.");
            return sql;
        }

        log.warn("SQL block not found. Returning the full LLM response.");
        return llmResponse.trim();
    }
*/
/*
    public String generateSelfcorrectionSql(String nlQuery, String context, String generatedSql, String sqlError){
        String selfcorrectionPrompt = String.format(SELFCORRECTION_PROMPT, context, nlQuery, generatedSql, sqlError);

        Map<String, Object> requestBody = Map.of(
                "model", model,
                "temperature", 0,
                "messages", List.of(
                        Map.of("role", "user", "content", selfcorrectionPrompt)
                )
        );

        log.info("Sending self-correction request to LLM regarding the following NL query:\n{}", nlQuery);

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

        return extractSql(content);

    }
*/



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
