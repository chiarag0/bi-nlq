package com.staffroster.binlq.test1;


import com.staffroster.binlq.service.LlmService;
import com.staffroster.binlq.service.QueryService;
import com.staffroster.binlq.service.SemanticLayerService;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.util.List;
import java.util.Map;

@SpringBootTest
public class Test1 {

    @Autowired
    private LlmService llmService;

    @Autowired
    private QueryService queryService;

    @Autowired
    private SemanticLayerService semanticLayerService;

    @Test
    public void testQuery1() throws IOException {
        //given
        String nlQuery = "conta il numero di dipendenti di sesso maschile, femminile, e altro. vorrei che i sessi fossero i nomi delle colonne";
        // String context = semanticLayerService.getContext("employee.yaml");
        String context = semanticLayerService.getFullContext();
        String sql = llmService.generateSql(nlQuery, context);

        //when
        QueryService.QueryResult queryResult = queryService.execute(sql);

        //then
        Assertions.assertNull(queryResult.error(), queryResult.error());
        Assertions.assertEquals(1L, queryResult.result().size());
        Map<String, Object> r = queryResult.result().get(0);
        Assertions.assertTrue(r.values().stream().anyMatch(x -> x.equals(240L)));
        Assertions.assertTrue(r.values().stream().anyMatch(x -> x.equals(396L)));
        Assertions.assertTrue(r.values().stream().anyMatch(x -> x.equals(0L)));

    }

    @Test
    public void testQuery2() throws IOException {
        //given
        String nlQuery = "conta il numero di dipendenti di sesso maschile, femminile, e altro su una sola riga";
        String context = semanticLayerService.getContext("employee.yaml");
        String sql = llmService.generateSql(nlQuery, context);

        //when
        QueryService.QueryResult queryResult = queryService.execute(sql);

        //then
        Assertions.assertEquals(1L, queryResult.result().size());
        Map<String, Object> r = queryResult.result().get(0);
        Assertions.assertTrue(r.values().stream().anyMatch(x -> x.equals(240L)));
        Assertions.assertTrue(r.values().stream().anyMatch(x -> x.equals(396L)));
        Assertions.assertTrue(r.values().stream().anyMatch(x -> x.equals(0L)));

    }

    @Test
    public void testQuery3() throws IOException {
        //given
        String nlQuery = "conta il numero di responsabili";
        String context = semanticLayerService.getContext("employee.yaml");
        String sql = llmService.generateSql(nlQuery, context);

        //when
        QueryService.QueryResult queryResult = queryService.execute(sql);

        //then
        Assertions.assertEquals(1L, queryResult.result().size());
        Map<String, Object> r = queryResult.result().get(0);
        Assertions.assertTrue(r.values().stream().anyMatch(x -> x.equals(26L)));


    }

}
