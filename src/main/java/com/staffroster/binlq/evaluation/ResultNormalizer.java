package com.staffroster.binlq.evaluation;

import org.postgresql.util.PGobject;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;


public final class ResultNormalizer {

    private static final int FLOAT_ROUND_DECIMALS = 2;

    private ResultNormalizer() {}

    public static List<Map<String, Object>> normalize(List<Map<String, Object>> rows) {
        return rows.stream().map(ResultNormalizer::normalizeRow).collect(Collectors.toList());
    }

    private static Map<String, Object> normalizeRow(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : row.entrySet()) {
            out.put(e.getKey(), normalizeCell(e.getValue()));
        }
        return out;
    }

    private static Object normalizeCell(Object v) {
        return switch (v) {
            case null -> null;
            case Boolean b -> b;
            case Integer i -> i;
            case Long l -> l;
            case BigDecimal bd -> round(bd.doubleValue());
            case Double d -> round(d);
            case Timestamp ts -> ts.toLocalDateTime().toString();
            case LocalDateTime ldt -> ldt.toString();
            case OffsetDateTime odt -> odt.toLocalDateTime().toString();
            case LocalDate ld -> ld.toString();
            case Map<?, ?> m -> {Map<String, Object> out = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : m.entrySet()) {
                    out.put(String.valueOf(entry.getKey()), normalizeCell(entry.getValue()));
                }
                yield out;}
            case List<?> l -> l.stream().map(ResultNormalizer::normalizeCell).collect(Collectors.toList());
            case PGobject pg -> pg.getValue();
            case String s -> {
                try {
                    // se stringa prima si vede se contiene un numero e nel caso si ritorna un double
                    yield round(Double.parseDouble(s));
                } catch (NumberFormatException ex) {
                    yield s.strip();
                }
            }
            default -> v.toString();
        };
    }

    private static double round(double v) {
        return BigDecimal.valueOf(v).setScale(FLOAT_ROUND_DECIMALS, RoundingMode.HALF_UP).doubleValue();
    }
}
