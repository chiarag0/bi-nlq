package com.staffroster.binlq.service;


import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
public class QueryService {

    public record QueryResult (
        List<Map<String, Object>> result,
        String error) {
        @Override
        public List<Map<String, Object>> result() {
            return result;
        }
        @Override
        public String error() {
            return error;
        }
    }

    private final JdbcTemplate jdbcTemplate;

    private static final Logger log =
            LoggerFactory.getLogger(QueryService.class);

    public QueryService(JdbcTemplate jdbcTemplate) {this.jdbcTemplate = jdbcTemplate;}

    public QueryResult execute(String sql) {
        String trimmed = sql.strip().toUpperCase();
        String normalized = sql
                .replaceAll("\\s+", " ")
                .trim()
                .toUpperCase();

        if (
                // !normalized.startsWith("SELECT") ||
                        normalized.contains("INSERT")
                        || normalized.contains("UPDATE")
                        || normalized.contains("DELETE")
                        || normalized.contains("DROP")
                        || normalized.contains("ALTER")
                        || normalized.contains("TRUNCATE")
        ) {
            throw new SecurityException(
                    "Unsafe SQL detected"
            );
        }

        log.debug("Executing query:\n{}", sql);

        try {
            List<Map<String, Object>> results = jdbcTemplate.queryForList(sql);

            log.debug("Number of resulting rows: {}", results.size());

            return new QueryResult(results, null);
        } catch (Exception e) {
            log.error("Error in SQL execution: {}",e.getMessage());
            return new QueryResult(null, e.getMessage());
        }
    }
}