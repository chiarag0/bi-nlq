package com.staffroster.binlq.service;


import org.postgresql.util.PGobject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.staffroster.binlq.evaluation.EvaluationService.objectMapper;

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
        String normalized = sql
                .replaceAll("\\s+", " ")
                .trim()
                .toUpperCase();

        if (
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

            results = normalizeJsonbValues(results);

            return new QueryResult(results, null);
        } catch (Exception e) {
            log.error("Error in SQL execution: {}",e.getMessage());
            return new QueryResult(null, e.getMessage());
        }
    }


    private List<Map<String, Object>> normalizeJsonbValues(List<Map<String, Object>> rows) {
        List<Map<String, Object>> normalized = new ArrayList<>(rows.size());

        for (Map<String, Object> row : rows) {
            Map<String, Object> normalizedRow = new java.util.LinkedHashMap<>();

            for (Map.Entry<String, Object> entry : row.entrySet()) {
                normalizedRow.put(entry.getKey(), normalizeValue(entry.getValue()));
            }

            normalized.add(normalizedRow);
        }

        return normalized;
    }

    private Object normalizeValue(Object value) {
        if (!(value instanceof PGobject pgObject)) {
            return value;
        }

        String type = pgObject.getType();
        String rawValue = pgObject.getValue();

        if (rawValue == null) {
            return null;
        }

        if ("json".equalsIgnoreCase(type) || "jsonb".equalsIgnoreCase(type)) {
            try {
                return objectMapper.readValue(rawValue, Object.class);
            } catch (Exception e) {
                log.warn("Could not parse {} value, falling back to raw string: {}", type, e.getMessage());
                return rawValue;
            }
        }

        // altri tipi PGobject (es. hstore) -> fallback alla stringa
        return rawValue;
    }
}