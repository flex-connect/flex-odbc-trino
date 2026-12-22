package dev.flexconnect.odbc.backend.trino;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Dynamic-proxy JDBC fakes for the Trino backend tests. */
final class FakeJdbc {
    private FakeJdbc() {
    }

    interface Handler {
        Object apply(Object proxy, Object[] args) throws Exception;
    }

    static final class Handlers {
        private final Map<String, Handler> map = new HashMap<>();

        Handlers on(String name, Handler handler) {
            map.put(name, handler);
            return this;
        }

        Map<String, Handler> build() {
            return map;
        }
    }

    static Handlers handlers() {
        return new Handlers();
    }

    static <T> T proxy(Class<T> type, Map<String, Handler> handlers) {
        return type.cast(Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (proxy, method, args) -> {
                Handler handler = handlers.get(method.getName());
                if (handler != null) {
                    return handler.apply(proxy, args == null ? new Object[0] : args);
                }
                String name = method.getName();
                if (name.equals("toString")) {
                    return type.getSimpleName() + "Proxy";
                }
                if (name.equals("hashCode")) {
                    return System.identityHashCode(proxy);
                }
                if (name.equals("equals")) {
                    return proxy == args[0];
                }
                Class<?> returnType = method.getReturnType();
                if (returnType == boolean.class) {
                    return false;
                }
                if (returnType == int.class) {
                    return 0;
                }
                if (returnType == long.class) {
                    return 0L;
                }
                if (returnType == double.class) {
                    return 0.0;
                }
                if (returnType == float.class) {
                    return 0.0f;
                }
                if (returnType == short.class) {
                    return (short) 0;
                }
                if (returnType == byte.class) {
                    return (byte) 0;
                }
                return null;
            }));
    }

    record ColumnDef(
            String label, int jdbcType, String typeName, int precision, int scale, int nullable) {
    }

    static ResultSetMetaData meta(ColumnDef... defs) {
        return proxy(ResultSetMetaData.class, handlers()
            .on("getColumnCount", (proxy, args) -> defs.length)
            .on("getColumnType", (proxy, args) -> defs[(int) args[0] - 1].jdbcType())
            .on("getColumnTypeName", (proxy, args) -> defs[(int) args[0] - 1].typeName())
            .on("getPrecision", (proxy, args) -> defs[(int) args[0] - 1].precision())
            .on("getScale", (proxy, args) -> defs[(int) args[0] - 1].scale())
            .on("isNullable", (proxy, args) -> defs[(int) args[0] - 1].nullable())
            .on("getColumnLabel", (proxy, args) -> defs[(int) args[0] - 1].label())
            .on("getColumnName", (proxy, args) -> defs[(int) args[0] - 1].label())
            .on("getTableName", (proxy, args) -> "t")
            .on("getSchemaName", (proxy, args) -> "s")
            .on("getCatalogName", (proxy, args) -> "c")
            .build());
    }

    static ResultSet resultSet(ResultSetMetaData meta, List<Object[]> rows) {
        int[] index = {-1};
        boolean[] lastNull = {false};
        return proxy(ResultSet.class, handlers()
            .on("next", (proxy, args) -> {
                index[0]++;
                return index[0] < rows.size();
            })
            .on("getMetaData", (proxy, args) -> meta)
            .on("wasNull", (proxy, args) -> lastNull[0])
            .on("getObject", (proxy, args) -> {
                Object value = rows.get(index[0])[(int) args[0] - 1];
                lastNull[0] = value == null;
                return value;
            })
            .on("getString", (proxy, args) -> {
                Object value = rows.get(index[0])[(int) args[0] - 1];
                lastNull[0] = value == null;
                return value == null ? null : value.toString();
            })
            .on("getLong", (proxy, args) -> {
                Object value = rows.get(index[0])[(int) args[0] - 1];
                lastNull[0] = value == null;
                return value == null ? 0L : ((Number) value).longValue();
            })
            .on("getInt", (proxy, args) -> {
                Object value = rows.get(index[0])[(int) args[0] - 1];
                lastNull[0] = value == null;
                return value == null ? 0 : ((Number) value).intValue();
            })
            .on("getDouble", (proxy, args) -> {
                Object value = rows.get(index[0])[(int) args[0] - 1];
                lastNull[0] = value == null;
                return value == null ? 0.0 : ((Number) value).doubleValue();
            })
            .on("getBoolean", (proxy, args) -> {
                Object value = rows.get(index[0])[(int) args[0] - 1];
                lastNull[0] = value == null;
                return value != null && (Boolean) value;
            })
            .on("getBigDecimal", (proxy, args) -> {
                Object value = rows.get(index[0])[(int) args[0] - 1];
                lastNull[0] = value == null;
                return (BigDecimal) value;
            })
            .on("getBytes", (proxy, args) -> {
                Object value = rows.get(index[0])[(int) args[0] - 1];
                lastNull[0] = value == null;
                return (byte[]) value;
            })
            .on("close", (proxy, args) -> null)
            .build());
    }
}
