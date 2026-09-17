package com.staffroster.binlq.benchmark;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

public class ConfigE4Test extends BenchmarkRunnerTest{

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry){
        registry.add("semantic.level", () -> "ddl");
        registry.add("rag.enabled", () -> "true");
        registry.add("mcp.enabled", () -> "false");
        registry.add("spring.ai.openai.chat.options.model", () -> System.getProperty("benchmark.model"));
    }

    @Override
    protected String condition() {
        return "E4";
    }
}