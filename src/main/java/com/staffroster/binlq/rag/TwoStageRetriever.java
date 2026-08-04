package com.staffroster.binlq.rag;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;

import java.util.List;

public class TwoStageRetriever implements DocumentRetriever {

    private static final Logger log = LoggerFactory.getLogger(TwoStageRetriever.class);

    private final VectorStore vectorStore;
    private final int tableTopK;
    private final int chunkTopK;

    public TwoStageRetriever(VectorStore vectorStore, int tableTopK, int chunkTopK) {
        this.vectorStore = vectorStore;
        this.tableTopK = tableTopK;
        this.chunkTopK = chunkTopK;
    }

    // chiamato automaticamente da advisor rag
    @Override
    public List<Document> retrieve(Query query) {

        // filtro su metadata
        FilterExpressionBuilder builder = new FilterExpressionBuilder();
        DocumentRetriever tableRetriever = VectorStoreDocumentRetriever.builder()
                .vectorStore(vectorStore)
                .topK(tableTopK)
                .filterExpression(builder.eq("type", "table").build())
                .build();

        List<Document> tableMatches = tableRetriever.retrieve(query);
        List<String> candidateTables = tableMatches.stream()
                .map(d -> d.getMetadata().get("source").toString())
                .toList();

        log.debug("Top {} tables: {} ", tableTopK, candidateTables);

        if (candidateTables.isEmpty()) {
            log.warn("No tables found");
            return List.of();
        }

        FilterExpressionBuilder.Op typeFilter = builder.eq("type", "chunk");
        FilterExpressionBuilder.Op sourceFilter = builder.in("source", candidateTables.toArray());
        DocumentRetriever chunkRetriever = VectorStoreDocumentRetriever.builder()
                .vectorStore(vectorStore)
                .topK(chunkTopK)
                .filterExpression(builder.and(typeFilter, sourceFilter).build())
                .build();
        List<Document> chunkMatches = chunkRetriever.retrieve(query);

        List<String> confirmedTables = chunkMatches.stream()
                .map(d -> d.getMetadata().get("source").toString())
                .distinct()
                .toList();
        log.debug("Selected {} chunks from tables: {}", chunkTopK, confirmedTables);

        return chunkMatches;
    }
}
