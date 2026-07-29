package com.staffroster.binlq.evaluation;
import com.staffroster.binlq.model.NlqResponse;


public record NlqExecutionResult(NlqResponse response, EvalMetrics metrics) {}
