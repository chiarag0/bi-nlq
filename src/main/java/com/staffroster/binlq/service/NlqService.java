package com.staffroster.binlq.service;

import com.staffroster.binlq.controller.NlqController;
import com.staffroster.binlq.model.NlqRequest;
import com.staffroster.binlq.model.NlqResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@Service
public class NlqService {

    private final SemanticLayerService semanticLayerService;
    private final LlmService llmService;
    private final QueryService queryService;

    private static final Logger log =
            LoggerFactory.getLogger(NlqService.class);

    public NlqService(SemanticLayerService semanticLayerService, LlmService llmService, QueryService queryService) {
        this.semanticLayerService = semanticLayerService;
        this.llmService = llmService;
        this.queryService = queryService;
    }

    @Value("${llm.max-attempts}")
    private int maxAttempts;

    public NlqResponse queryAndRepair(NlqRequest request) {
        String sql = null;
        String context = semanticLayerService.getFullContext();

        // gen sql with llm -> query the db -> return result
        sql = llmService.generateSql(
                request.getNlQuery(),
                context
        );
        log.info("Generated SQL:\n {}", sql);

        int attempts = 0;
        QueryService.QueryResult queryResults = queryService.execute(sql);

        while (attempts <= maxAttempts) {
            // if no Postgres error
            if (queryResults.error() == null) {
                log.info("Executed query with success. \n Number of returned rows: {}." +
                        " \n Attempts: {}", queryResults.result().size(), attempts + 1);

                return new NlqResponse(request.getNlQuery(), sql, queryResults.result(), null);
            } else {
                log.info("Error found in executed query: {}", queryResults.error());
                log.info("Self-correcting query...");

                String selfcorrectionSql = llmService.generateSelfcorrectionSql(
                        request.getNlQuery(),
                        context,
                        sql,
                        queryResults.error());
                log.info("Generated new SQL after self-correction:\n {}", selfcorrectionSql);
                queryResults = queryService.execute(selfcorrectionSql);
                attempts++;
                sql = selfcorrectionSql;
            }
        }
        return new NlqResponse(request.getNlQuery(), sql, null,
                "Could not repair query in " + maxAttempts + " attempts.\nLast error: " + queryResults.error());
    }
}