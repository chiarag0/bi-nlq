package com.staffroster.binlq.evaluation;

import java.util.ArrayList;
import java.util.List;

public class EvalMetrics {

    private String model;
    private int promptTokens = 0;
    private int completionTokens = 0;
    private int totalTokens = 0;
    private long totalLatencyMs = 0;
    private final List<String> calledTools = new ArrayList<>();



    private int selfCorrectionAttempts = 0;

    public void addUsage(int prompt, int completion, int total) {
        this.promptTokens += prompt;
        this.completionTokens += completion;
        this.totalTokens += total;
    }

    public void addCalledTools(List<String> toolNames) {this.calledTools.addAll(toolNames);}

    public void incrementSelfCorrectionAttempts() {this.selfCorrectionAttempts++;}

    public void setModel(String model){this.model = model;}

    public String getModel() {return model;};
    public int getPromptTokens() {return promptTokens;}
    public int getCompletionTokens() {return completionTokens;}
    public int getTotalTokens() {return totalTokens;}
    public List<String> getCalledTools() {return calledTools;}
    public int getToolCallCount() {return calledTools.size();}
    public Object getTotalLatencyMs() {return totalLatencyMs;}
    public void addLatency(long elapsedTime) {this.totalLatencyMs += elapsedTime;}
    public int getSelfCorrectionAttempts() {return selfCorrectionAttempts;}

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