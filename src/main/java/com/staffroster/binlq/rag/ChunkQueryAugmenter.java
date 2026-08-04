package com.staffroster.binlq.rag;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.generation.augmentation.QueryAugmenter;

import java.util.List;
import java.util.stream.Collectors;

public class ChunkQueryAugmenter implements QueryAugmenter {

    private static final Logger log = LoggerFactory.getLogger(ChunkQueryAugmenter.class);

    @Override
    public Query augment(Query query, List<Document> documents) {
        log.debug("Augmenting query with {} chunks.", documents.size());
        log.debug("\n\n\n\n -------CHUNK: \n\n\n {}", documents);

        String context = documents.stream()
                .map(Document::getText)
                .collect(Collectors.joining("\n\n"));

        String augmentedText = query.text() + "\n\nRetrieved context: \n" + context;

        return query.mutate().text(augmentedText).build();
    }


}
