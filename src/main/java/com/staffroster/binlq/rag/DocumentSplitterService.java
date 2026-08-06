package com.staffroster.binlq.rag;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 Trasforma i file del semantic layer + DDL in una lista di Document (content + metadata) di Spring AI.
 I file DDL diventano un documento per tabella, gli YAML del semantic layer vengono spezzati in chunk.
*/

@Service
public class DocumentSplitterService {
    private static final Logger log = LoggerFactory.getLogger(DocumentSplitterService.class);

    // splitta facendo iniziare un chunk con queste key words
    private static final Set<String> SECTION_MARKERS = Set.of("table", "descrizione_it", "relazioni",
            "nome", "gruppo", "note_generali");



    private List<Document> splitByMarkers(String tableName, String content) {
        List<Document> chunks = new ArrayList<>();
        String[] lines = content.split("\n");
        StringBuilder currentChunk = new StringBuilder();
        String currentMarker = null;

        // trova section markers mantenendo indentazione
        Pattern markerLine = Pattern.compile("^\\s*-?\\s*(" + String.join("|", SECTION_MARKERS) + ")\\s*:");

        for (String line : lines) {
            Matcher matcher = markerLine.matcher(line);

            // nuovo chunk
            if (matcher.find()) {
                addChunkDocument(chunks, tableName, currentMarker, currentChunk);
                currentMarker = matcher.group(1);
                currentChunk = new StringBuilder();
            }
            currentChunk.append(line).append("\n");
        }
        addChunkDocument(chunks, tableName, currentMarker, currentChunk);
        return chunks;
    }

    private void addChunkDocument(List<Document> chunks, String tableName, String marker, StringBuilder buffer) {
        String content = buffer.toString().strip();
        if (content.isEmpty() || marker == null) {
            return;
        }
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("source", tableName);
        metadata.put("type", "chunk");
        metadata.put("section", marker);

        chunks.add(new Document(content, metadata));
    }



    public List<Document> buildDocuments() throws IOException {
        List<Document> documents = new ArrayList<>();
        documents.addAll(buildTableDocuments());
        documents.addAll(buildAllChunkDocuments());
        log.info("Built {} documents", documents.size());
        return documents;
    }

    // da ddl
    private List<Document> buildTableDocuments() throws IOException{
        List<Document> documents = new ArrayList<>();
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        Resource[] resources = resolver.getResources("classpath:table_description/*.txt");

        for (Resource resource : resources) {
            String tableName = resource.getFilename().replace(".txt", "");
            try (InputStream stream = resource.getInputStream()) {
                String ddlContent = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
                Map<String, Object> metadata = new HashMap<>();
                metadata.put("source", tableName);
                metadata.put("type", "table");
                documents.add(new Document(ddlContent, metadata));
            }
        }
        log.info("Converted table DDLs to Document files.");
        return documents;
    }

    // da semantic layer
    private Collection<? extends Document> buildAllChunkDocuments() throws IOException {
        List<Document> documents = new ArrayList<>();
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        Resource[] resources = resolver.getResources("classpath:semantic_layer/*.yaml");

        for (Resource resource : resources) {
            String tableName = resource.getFilename().replace(".yaml", "");
            try (InputStream stream = resource.getInputStream()) {
                String content = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
                documents.addAll(splitByMarkers(tableName, content));
            }
        }
        return documents;
    }


}
