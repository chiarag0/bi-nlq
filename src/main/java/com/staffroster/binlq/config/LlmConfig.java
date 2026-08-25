package com.staffroster.binlq.config;

import io.modelcontextprotocol.client.McpSyncClient;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.restclient.RestClientCustomizer;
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

    // separated bean instead of ChatClient.builder(chatModel).defaultTools((Object[]) callbacks) in  so MCP can be disabled
    @Bean
    public ToolCallback[] customMcpToolCallbacks(ToolCallbackProvider mcpToolCallbackProvider) {
        return mcpToolCallbackProvider.getToolCallbacks();
    }

    @Bean
    public OpenAiHttpClientBuilderCustomizer gatewayCachingCustomizer(
            CachingInterceptor interceptor) {

        return builder -> builder.interceptor(interceptor);
    }

    @Bean
    public ChatClient chatClient(OpenAiChatModel chatModel) {

        return ChatClient.builder(chatModel)
                .defaultOptions(OpenAiChatOptions.builder())
                .build();
    }
}
