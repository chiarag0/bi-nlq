package com.staffroster.binlq.service;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.util.ResourceUtils;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

@Service
public class SemanticLayerService {
    private String fullContext;

    private String ExplorationRegister;

    private static final Logger log =
            LoggerFactory.getLogger(SemanticLayerService.class);

    public String getContext(String filename) throws IOException {
        File file = ResourceUtils.getFile("classpath:semantic_layer/" + filename);
        Files.readAllBytes(file.toPath());
        return new String(Files.readAllBytes(file.toPath()));
    }

    public String getExplorationRegister() throws IOException {

        File file = ResourceUtils.getFile("classpath:ExplorationRegister.txt");
        Files.readAllBytes(file.toPath());
        return new String(Files.readAllBytes(file.toPath()));
    }


    @PostConstruct
    public void load() throws IOException {
        PathMatchingResourcePatternResolver resolver =
                new PathMatchingResourcePatternResolver();

        Resource[] resources = resolver
                .getResources("classpath:semantic_layer/*yaml");

        if (resources.length == 0) {
            log.warn("No yaml file found");
            fullContext = " ";
            return;
        }

        StringBuilder sb = new StringBuilder();

        for(Resource resource : resources) {
            String content = new String(resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

            sb.append("\n")
                    .append(content)
                    .append("\n\n");

            log.debug("File {} loaded", resource.getFilename());
        }

        fullContext = sb.toString();
        log.info("Semantic layer ready");
    }


    public String getFullContext(){
        return fullContext;
    }


}
