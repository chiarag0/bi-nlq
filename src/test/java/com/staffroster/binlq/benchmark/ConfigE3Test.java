package com.staffroster.binlq.benchmark;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

public class ConfigE3Test extends BenchmarkRunnerTest{

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry){
        registry.add("semantic.level", () -> "full");
        registry.add("rag.enabled", () -> "false");
        registry.add("mcp.enabled", () -> "false");
        registry.add("spring.ai.openai.chat.options.model", () -> System.getProperty("benchmark.model"));
    }

    @Override
    protected String condition() {
        return "E3";
    }
}