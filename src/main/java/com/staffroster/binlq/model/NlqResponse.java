package com.staffroster.binlq.model;

import java.util.List;
import java.util.Map;

public class NlqResponse {
    private String nlQuery;
    private String sqlQuery;
    private List<Map<String, Object>> results;
    private String error;
    private String chainOfThought;


    public NlqResponse(String nlQuery, String sqlQuery, List<Map<String, Object>> results, String error, String chainOfThought) {
        this.nlQuery = nlQuery;
        this.sqlQuery = sqlQuery;
        this.results = results;
        this.error = error;
        this.chainOfThought = chainOfThought;
    }

    public String getNlQuery() {
        return nlQuery;
    }

    public String getSqlQuery() {
        return sqlQuery;
    }

    public String getError() {
        return error;
    }

    public List<Map<String, Object>> getResults() {
        return results;
    }

    public String getChainOfThought() {
        return chainOfThought;
    }

}
