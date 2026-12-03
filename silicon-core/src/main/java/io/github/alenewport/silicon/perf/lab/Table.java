package io.github.alenewport.silicon.perf.lab;

import com.google.gson.GsonBuilder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** A result table (one row per configuration) exportable as CSV or JSON. Missing values are null. */
public record Table(List<String> columns, List<List<Object>> rows) {
    public Table {
        columns = List.copyOf(columns);
        List<List<Object>> copy = new ArrayList<>();
        for (List<Object> r : rows) {
            if (r.size() != columns.size()) throw new IllegalArgumentException("row has " + r.size() + " cells, expected " + columns.size());
            copy.add(java.util.Collections.unmodifiableList(new ArrayList<>(r)));
        }
        rows = List.copyOf(copy);
    }

    /** The cell of {@code row} in the named column. */
    public Object get(int row, String column) {
        int c = columns.indexOf(column);
        if (c < 0) throw new IllegalArgumentException("no column " + column);
        return rows.get(row).get(c);
    }

    /** Header line, then one line per row; doubles use 6 significant digits, null is empty. */
    public String toCsv() {
        StringBuilder sb = new StringBuilder();
        line(sb, new ArrayList<>(columns));
        for (List<Object> r : rows) line(sb, r);
        return sb.toString();
    }

    /** An array of objects keyed by column name. */
    public String toJson() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (List<Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (int i = 0; i < columns.size(); i++) m.put(columns.get(i), r.get(i) instanceof Enum<?> e ? e.name() : r.get(i));
            out.add(m);
        }
        return new GsonBuilder().serializeNulls().setPrettyPrinting().create().toJson(out);
    }

    private static void line(StringBuilder sb, List<?> cells) {
        for (int i = 0; i < cells.size(); i++) {
            Object v = cells.get(i);
            String s = v == null ? "" : v instanceof Double d ? String.format(Locale.ROOT, "%.6g", d) : String.valueOf(v);
            if (s.contains(",") || s.contains("\"") || s.contains("\n")) s = '"' + s.replace("\"", "\"\"") + '"';
            sb.append(i == 0 ? "" : ",").append(s);
        }
        sb.append('\n');
    }
}
