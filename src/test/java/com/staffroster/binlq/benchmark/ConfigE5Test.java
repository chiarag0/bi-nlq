package com.staffroster.binlq.benchmark;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

public class ConfigE5Test extends BenchmarkRunnerTest{

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry){
        registry.add("semantic.level", () -> "ddl");
        registry.add("rag.enabled", () -> "false");
        registry.add("mcp.enabled", () -> "true");
        registry.add("spring.ai.openai.chat.options.model", () -> System.getProperty("benchmark.model"));
    }

    @Override
    protected String condition() {
        return "E5";
    }
}