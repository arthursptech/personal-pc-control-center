package com.personalpc.controlcenter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

@Component
final class SqlRows implements RowMapper<Map<String, Object>> {
    private final ObjectMapper mapper;

    SqlRows(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Map<String, Object> mapRow(ResultSet row, int rowNum) throws SQLException {
        var metadata = row.getMetaData();
        var result = new LinkedHashMap<String, Object>();
        for (int column = 1; column <= metadata.getColumnCount(); column++) {
            String type = metadata.getColumnTypeName(column);
            Object value;
            if ("json".equals(type) || "jsonb".equals(type)) {
                value = parse(row.getString(column));
            } else if ("timestamptz".equals(type) || metadata.getColumnType(column) == Types.TIMESTAMP_WITH_TIMEZONE) {
                value = instant(row, column);
            } else if (metadata.getColumnType(column) == Types.ARRAY) {
                var array = row.getArray(column);
                value = array == null ? null : array.getArray();
                if (array != null) {
                    array.free();
                }
            } else {
                value = row.getObject(column);
            }
            result.put(camelCase(metadata.getColumnLabel(column)), value);
        }
        return result;
    }

    String json(Object value) {
        return mapper.valueToTree(value).toString();
    }

    private Object parse(String json) throws SQLException {
        try {
            return json == null ? null : mapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new SQLException("Invalid JSON stored in database", e);
        }
    }

    static Instant instant(ResultSet row, int column) throws SQLException {
        OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    static OffsetDateTime timestamp(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    static String camelCase(String name) {
        var result = new StringBuilder(name.length());
        boolean uppercase = false;
        for (char character : name.toCharArray()) {
            if (character == '_') {
                uppercase = true;
            } else {
                result.append(uppercase ? Character.toUpperCase(character) : character);
                uppercase = false;
            }
        }
        return result.toString();
    }
}
