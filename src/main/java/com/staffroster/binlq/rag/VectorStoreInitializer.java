package com.staffroster.binlq.rag;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;


@Component
public class VectorStoreInitializer {
    @Value("${rag.store-path}")
    private String storePath;

    @Value("${rag.enabled}")
    private boolean ragEnabled;

    private static final Logger log = LoggerFactory.getLogger(VectorStoreInitializer.class);
    private final VectorStore vectorStore;
    private final DocumentSplitterService documentSplitterService;

    public VectorStoreInitializer(VectorStore vectorStore, DocumentSplitterService documentSplitterService) {
        this.vectorStore = vectorStore;
        this.documentSplitterService = documentSplitterService;
    }

    @PostConstruct
    public void init() throws IOException {
        if (!ragEnabled) {
            log.info("RAG option is disabled.");
            return;
        }

        Path path = Path.of(storePath);
        SimpleVectorStore simpleVectorStore = (SimpleVectorStore) vectorStore;

        if (Files.exists(path)) {
            simpleVectorStore.load(path.toFile());
            log.info("Loaded vector store.");
        } else {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }

            List<Document> documents = documentSplitterService.buildDocuments();
            vectorStore.add(documents);
            simpleVectorStore.save(path.toFile());
            log.info("Created Document files from semantic layer, computed their embeddings and populated vector store.");
        }
    }
}
