package com.staffroster.binlq.controller;

import com.staffroster.binlq.service.NlqService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.staffroster.binlq.model.NlqRequest;
import com.staffroster.binlq.model.NlqResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/nlq")
public class NlqController {

    private final NlqService nlqService;

    private static final Logger log =
            LoggerFactory.getLogger(NlqController.class);

    public NlqController(NlqService nlqService) {
        this.nlqService = nlqService;
    }

    @Value("${llm.max-attempts}")
    private int maxAttempts;


    @PostMapping("/query")
    public ResponseEntity<NlqResponse> query(@RequestBody NlqRequest request) {

        log.info("Received NL query: {}", request.getNlQuery());

        if (request.getNlQuery() == null || request.getNlQuery().isBlank()) {
            log.warn("Empty NL query received");
            return ResponseEntity.badRequest().body(
                    new NlqResponse(request.getNlQuery(), null, null,
                            "Need to write a question first!", null)
            );
        }

        // gen SQL with llm -> query the db -> return result
        try {
            NlqResponse nlqResponse = nlqService.queryAndRepair(request);


            return ResponseEntity.ok(nlqResponse);

        } catch (SecurityException e) {
            log.warn("Security error: {}", e.getMessage());
            return ResponseEntity.badRequest().body(
                    new NlqResponse(request.getNlQuery(), null, null,
                            "Security error: " + e.getMessage(), null)
            );
        } catch (Exception e) {
            log.error("Error: ", e);
            return ResponseEntity.internalServerError().body(
                    new NlqResponse(request.getNlQuery(), null, null,
                            "Error: " + e.getMessage(), null)
            );
        }
    }

}