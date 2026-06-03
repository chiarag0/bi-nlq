package com.staffroster.binlq.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.staffroster.binlq.model.NlqRequest;
import com.staffroster.binlq.model.NlqResponse;
import com.staffroster.binlq.service.LlmService;
import com.staffroster.binlq.service.QueryService;
import com.staffroster.binlq.service.SemanticLayerService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/nlq")
public class NlqController {

    private final SemanticLayerService semanticLayerService;
    private final LlmService llmService;
    private final QueryService queryService;


    private static final Logger log =
            LoggerFactory.getLogger(NlqController.class);

    public NlqController(SemanticLayerService semanticLayerService, LlmService llmService, QueryService queryService) {
        this.semanticLayerService = semanticLayerService;
        this.llmService = llmService;
        this.queryService = queryService;
    }

    @PostMapping("/query")
    public ResponseEntity<NlqResponse> query(@RequestBody NlqRequest request) {

        log.info("Received NL query: {}", request.getNlQuery());

        String sql = null;

        // gen sql with llm -> query the db -> return result
        try {
            sql = llmService.generateSql(
                    request.getNlQuery(),
                    semanticLayerService.getFullContext()
            );
            System.out.println("Generated SQL:\n" + sql);

            List<Map<String, Object>> results = queryService.execute(sql);
            log.info("Executed query, number of returned rows: {}", results.size());

            return ResponseEntity.ok(
                    new NlqResponse(request.getNlQuery(), sql, results, null)
            );

        } catch (SecurityException e) {
            log.warn("Security error: {}", e.getMessage());
            return ResponseEntity.badRequest().body(
                    new NlqResponse(request.getNlQuery(), sql, null,
                            "Security error: " + e.getMessage())
            );

        } catch (Exception e) {
            log.error("Error: ", e);
            return ResponseEntity.internalServerError().body(
                    new NlqResponse(request.getNlQuery(), sql, null,
                            "Error: " + e.getMessage())
            );
        }
    }

}