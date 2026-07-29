package com.staffroster.binlq.config;

import io.modelcontextprotocol.client.McpSyncClient;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Map;

@Configuration
public class LlmConfig {

    @Value("${openai.api.key}")
    private String apiKey;
    @Value("${openai.api.url}")
    private String apiUrl;
    @Value("${openai.model}")
    private String model;

    @Bean
    public ToolCallbackProvider mcpToolCallbackProvider(List<McpSyncClient> mcpSyncClients) {
        return SyncMcpToolCallbackProvider.builder()
                .mcpClients(mcpSyncClients)
                .build();
    }


    @Bean
    public ChatClient chatClient(OpenAiChatModel chatModel,
                                 ToolCallbackProvider mcpToolCallbackProvider) {

        ToolCallback[] callbacks = mcpToolCallbackProvider.getToolCallbacks();

        return ChatClient.builder(chatModel)
                .defaultOptions(
                        OpenAiChatOptions.builder()
                                .extraBody(Map.of(
                                        "caching", "auto"
                                ))
                )
                .defaultTools((Object[]) callbacks)
                .build();
    }
}
