package com.staffroster.binlq.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class QueryDbService {

    private final JdbcTemplate jdbcTemplate;

    public QueryDbService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }



    // [1] activity.name - distinct values
    List<String> getActivityNames() {
        String sql = "SELECT DISTINCT name FROM activity ORDER BY name";
        return jdbcTemplate.queryForList(sql, String.class);
    }

    // [2] employee.properties - keys of the JSONB fields (structure, not values)
    List<String> getEmployeeProperties() {
        String sql = "SELECT DISTINCT jsonb_object_keys(properties) FROM employee";
        return jdbcTemplate.queryForList(sql, String.class);
    }

    // [3] employee.skills - distinct values of the 'id' key in the JSONB array
    List<String> getEmployeeSkillsValues() {
        String sql = "SELECT DISTINCT jsonb_array_elements(skills)->>'id' AS skill FROM employee ORDER BY jsonb_array_elements(skills)->>'id'";
        return jdbcTemplate.queryForList(sql, String.class);
    }

    // [4] employee.skills - keys of the JSONB fields (structure, not values)
    List<String> getEmployeeSkillsKeys() {
        String sql = "SELECT DISTINCT jsonb_object_keys(elem) FROM employee, LATERAL jsonb_array_elements(skills) AS elem";
        return jdbcTemplate.queryForList(sql, String.class);
    }

    // [5] employee.positions - distinct values of the 'id' key in the JSONB array
    List<String> getEmployeePositionsValues() {
        String sql = "SELECT DISTINCT jsonb_array_elements(positions)->>'id' FROM employee";
        return jdbcTemplate.queryForList(sql, String.class);
    }

    // [6] employee.positions - keys of the JSONB fields (structure, not values)
    List<String> getEmployeePositionsKeys() {
        String sql = "SELECT DISTINCT jsonb_object_keys(elem) FROM employee, LATERAL jsonb_array_elements(positions) AS elem";
        return jdbcTemplate.queryForList(sql, String.class);
    }

    // [7] employee.divisions - keys of the JSONB fields (structure, not values)
    List<String> getEmployeeDivisionsKeys() {
        String sql = "SELECT DISTINCT jsonb_object_keys(elem) FROM employee, LATERAL jsonb_array_elements(divisions) AS elem";
        return jdbcTemplate.queryForList(sql, String.class);
    }

    // [8] employee.external_divisions - keys of the JSONB fields (structure, not values)
    List<String> getEmployeeExtDivisionsKeys() {
        String sql = "SELECT DISTINCT jsonb_object_keys(elem) FROM employee, LATERAL jsonb_array_elements(external_divisions) AS elem";
        return jdbcTemplate.queryForList(sql, String.class);
    }

    // [9] breakdown.cause - distinct values
    List<String> getBreakdownCauses() {
        String sql = "SELECT DISTINCT cause FROM breakdown ORDER BY cause";
        return jdbcTemplate.queryForList(sql, String.class);
    }

    // [10] justification.cause - distinct values
    List<String> getJustificationCauses() {
        String sql = "SELECT DISTINCT cause FROM justification ORDER BY cause";
        return jdbcTemplate.queryForList(sql, String.class);
    }

    // [11] division.tags - distinct values
    List<String> getDivisionTags() {
        String sql = "SELECT DISTINCT jsonb_array_elements(tags) FROM division";
        return jdbcTemplate.queryForList(sql, String.class);
    }

    // [12] division.properties - keys of the JSONB fields (structure, not values)
    List<String> getDivisionPropertiesKeys() {
        String sql = "SELECT DISTINCT jsonb_object_keys(properties) FROM division";
        return jdbcTemplate.queryForList(sql, String.class);
    }


}
