package com.staffroster.binlq.config;

import com.staffroster.binlq.evaluation.EvalMetrics;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
public class MetricsCollectorAdvisor implements CallAdvisor {

    private final ThreadLocal<EvalMetrics> metricsHolder =
            ThreadLocal.withInitial(EvalMetrics::new);

    public void reset() {
        metricsHolder.set(new EvalMetrics());
    }

    public EvalMetrics getMetrics() {
        return metricsHolder.get();
    }

    public void clear() {
        metricsHolder.remove();
    }


    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        ChatClientResponse response = chain.nextCall(request);

        Usage usage = response.chatResponse().getMetadata().getUsage();
        String modelName = response.chatResponse().getMetadata().getModel();
        List<String> toolNames = response.chatResponse().getResult()
                .getOutput().getToolCalls().stream()
                .map(AssistantMessage.ToolCall::name)
                .toList();

        EvalMetrics metrics = metricsHolder.get();
        metrics.setModel(modelName);
        metrics.addUsage(usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens());

        // lista vuota se non ne ha richiesti (quando genera l'sql)
        if (!toolNames.isEmpty()) {
            metrics.addCalledTools(toolNames);
        }

        return response;
    }

    @Override
    public String getName() {
        return this.getClass().getSimpleName();
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
