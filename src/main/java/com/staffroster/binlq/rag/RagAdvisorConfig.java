package com.staffroster.binlq.rag;


import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

@Configuration
public class RagAdvisorConfig {

    @Bean
    public Advisor ragAdvisor(VectorStore vectorStore, @Value("${rag.table-top-k}") int tableTopK,
                              @Value("${rag.chunk-top-k}") int chunkTopK) {

        return RetrievalAugmentationAdvisor.builder()
                .documentRetriever(new TwoStageRetriever(vectorStore, tableTopK, chunkTopK))
                .queryAugmenter(new ChunkQueryAugmenter())
                .build();
    }
}

