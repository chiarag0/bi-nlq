package com.staffroster.binlq.evaluation;

import java.util.ArrayList;
import java.util.List;

public class EvalMetrics {

    private long promptTokens = 0;
    private long completionTokens = 0;
    private long totalTokens = 0;
    private long totalLatencyMs = 0;
    private final List<String> calledTools = new ArrayList<>();

    public void addUsage(long prompt, long completion, long total) {
        this.promptTokens += prompt;
        this.completionTokens += completion;
        this.totalTokens += total;
    }

    public void addCalledTools(List<String> toolNames) {
        this.calledTools.addAll(toolNames);
    }

    public long getPromptTokens() { return promptTokens; }
    public long getCompletionTokens() { return completionTokens; }
    public long getTotalTokens() { return totalTokens; }
    public List<String> getCalledTools() { return calledTools; }
    public int getToolCallCount() { return calledTools.size(); }
    public Object getTotalLatencyMs() {return totalLatencyMs;}
    public void addLatency(long elapsedMs) {
        this.totalLatencyMs += elapsedMs;
    }

    @Override
    public String toString() {
        return "EvalMetrics{" +
                "promptTokens=" + promptTokens +
                ", completionTokens=" + completionTokens +
                ", totalTokens=" + totalTokens +
                ", totalLatencyMs=" + totalLatencyMs +
                ", toolCallCount=" + getToolCallCount() +
                ", calledTools=" + calledTools +
                '}';
    }


}