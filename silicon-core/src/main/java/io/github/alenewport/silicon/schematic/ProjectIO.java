package io.github.alenewport.silicon.schematic;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Reads and writes {@code .silicon} project files (JSON, format version {@value #VERSION}).
 *
 * <p>Files are untrusted: every field is type-checked, sizes are bounded and errors name the
 * offending element. Saving writes a temporary file and atomically replaces the target, keeping
 * the previous version as {@code <name>.bak}, so a crash never leaves a truncated project.
 */
public final class ProjectIO {
    public static final String FORMAT = "silicon-project";
    public static final int VERSION = 1;
    public static final long MAX_FILE_BYTES = 64L << 20;
    static final int MAX_STRING = 4 << 20;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private ProjectIO() { }

    public static String toJson(Project p) {
        JsonObject root = new JsonObject();
        root.addProperty("format", FORMAT);
        root.addProperty("version", VERSION);
        root.addProperty("name", p.name());
        root.addProperty("main", p.mainCircuit());
        JsonArray circuits = new JsonArray();
        for (Schematic s : p.circuits().values()) {
            JsonObject c = new JsonObject();
            c.addProperty("name", s.name());
            c.addProperty("description", s.description());
            JsonArray parts = new JsonArray();
            for (Part part : s.parts()) {
                JsonObject o = new JsonObject();
                o.addProperty("id", part.id());
                o.addProperty("type", part.type());
                o.addProperty("x", part.position().x());
                o.addProperty("y", part.position().y());
                if (part.rotation() != Rotation.R0) o.addProperty("rot", part.rotation().name());
                if (part.mirrored()) o.addProperty("mirror", true);
                if (!part.props().isEmpty()) {
                    JsonObject props = new JsonObject();
                    part.props().forEach(props::addProperty);
                    o.add("props", props);
                }
                parts.add(o);
            }
            c.add("parts", parts);
            JsonArray wires = new JsonArray();
            for (Wire w : s.wires()) {
                JsonArray a = new JsonArray();
                a.add(w.a().x());
                a.add(w.a().y());
                a.add(w.b().x());
                a.add(w.b().y());
                wires.add(a);
            }
            c.add("wires", wires);
            JsonArray notes = new JsonArray();
            for (Schematic.Note n : s.notes()) {
                JsonObject o = new JsonObject();
                o.addProperty("x", n.at().x());
                o.addProperty("y", n.at().y());
                o.addProperty("text", n.text());
                notes.add(o);
            }
            c.add("notes", notes);
            circuits.add(c);
        }
        root.add("circuits", circuits);
        JsonArray sources = new JsonArray();
        for (Project.Source src : p.sources()) {
            JsonObject o = new JsonObject();
            o.addProperty("name", src.name());
            o.addProperty("language", src.language());
            o.addProperty("text", src.text());
            sources.add(o);
        }
        root.add("sources", sources);
        return GSON.toJson(root);
    }

    /** Parses a project. Throws {@link IllegalArgumentException} with a precise message on bad input. */
    public static Project fromJson(String json) {
        if (json.length() > MAX_FILE_BYTES) throw new IllegalArgumentException("project file too large");
        JsonObject root;
        try {
            JsonReader reader = new JsonReader(new StringReader(json));
            reader.setStrictness(Strictness.STRICT);
            JsonElement e = JsonParser.parseReader(reader);
            if (!e.isJsonObject()) throw new IllegalArgumentException("project file must be a JSON object");
            root = e.getAsJsonObject();
        } catch (JsonParseException | IllegalStateException e) {
            throw new IllegalArgumentException("malformed JSON: " + e.getMessage(), e);
        }
        if (!FORMAT.equals(str(root, "format", "file"))) throw new IllegalArgumentException("not a Silicon project file");
        int version = integer(root, "version", "file");
        if (version < 1 || version > VERSION)
            throw new IllegalArgumentException("unsupported project version " + version + " (this build reads up to " + VERSION + ")");
        Project p = new Project(str(root, "name", "project"));
        for (JsonElement ce : array(root, "circuits", "project")) {
            JsonObject c = obj(ce, "circuit");
            Schematic s = new Schematic(str(c, "name", "circuit"));
            String where = "circuit '" + s.name() + "'";
            if (c.has("description")) s.setDescription(str(c, "description", where));
            Set<String> ids = new HashSet<>();   // Schematic.add scans linearly, too slow for 10^5 parts
            for (JsonElement pe : array(c, "parts", where)) {
                JsonObject o = obj(pe, where + " part");
                Part part = new Part(str(o, "id", where + " part"), str(o, "type", where + " part"),
                        new Point(integer(o, "x", where), integer(o, "y", where)));
                String pw = where + " part '" + part.id() + "'";
                if (o.has("rot")) {
                    try {
                        part.rotate(Rotation.valueOf(str(o, "rot", pw)));
                    } catch (IllegalArgumentException e) {
                        throw new IllegalArgumentException(pw + ": bad rotation");
                    }
                }
                if (o.has("mirror")) part.mirror(bool(o, "mirror", pw));
                if (o.has("props"))
                    for (Map.Entry<String, JsonElement> e : obj(o.get("props"), pw + " props").entrySet())
                        part.set(e.getKey(), prim(e.getValue(), pw + " property " + e.getKey()));
                if (!ids.add(part.id())) throw new IllegalArgumentException("duplicate part id " + part.id());
                s.parts().add(part);
            }
            for (JsonElement we : array(c, "wires", where)) {
                JsonArray a = we.isJsonArray() ? we.getAsJsonArray() : null;
                if (a == null || a.size() != 4) throw new IllegalArgumentException(where + ": wire must be [x1, y1, x2, y2]");
                int[] v = new int[4];
                for (int i = 0; i < 4; i++) v[i] = asInt(a.get(i), where + " wire");
                s.wire(v[0], v[1], v[2], v[3]);
            }
            if (c.has("notes"))
                for (JsonElement ne : array(c, "notes", where)) {
                    JsonObject o = obj(ne, where + " note");
                    s.notes().add(new Schematic.Note(new Point(integer(o, "x", where), integer(o, "y", where)), str(o, "text", where)));
                }
            p.addCircuit(s);
        }
        if (root.has("main") && !root.get("main").isJsonNull()) p.setMainCircuit(str(root, "main", "project"));
        if (root.has("sources"))
            for (JsonElement se : array(root, "sources", "project")) {
                JsonObject o = obj(se, "source");
                p.sources().add(new Project.Source(str(o, "name", "source"), str(o, "language", "source"), str(o, "text", "source")));
            }
        return p;
    }

    public static Project load(Path file) throws IOException {
        if (Files.size(file) > MAX_FILE_BYTES) throw new IOException(file.getFileName() + " is larger than " + (MAX_FILE_BYTES >> 20) + " MiB");
        try {
            return fromJson(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            throw new IOException(file.getFileName() + ": " + e.getMessage(), e);
        }
    }

    /** Atomically saves, keeping the previous file as {@code .bak}. */
    public static void save(Project p, Path file) throws IOException {
        Path dir = file.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, ".silicon-", ".tmp");
        try {
            Files.writeString(tmp, toJson(p), StandardCharsets.UTF_8);
            if (Files.exists(file)) Files.copy(file, file.resolveSibling(file.getFileName() + ".bak"), StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static JsonElement field(JsonObject o, String key, String where) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) throw new IllegalArgumentException(where + ": missing '" + key + "'");
        return e;
    }

    private static String str(JsonObject o, String key, String where) {
        JsonElement e = field(o, key, where);
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) throw new IllegalArgumentException(where + ": '" + key + "' must be a string");
        String s = e.getAsString();
        if (s.length() > MAX_STRING) throw new IllegalArgumentException(where + ": '" + key + "' is too long");
        return s;
    }

    private static String prim(JsonElement e, String where) {
        if (!e.isJsonPrimitive()) throw new IllegalArgumentException(where + " must be a string, number or boolean");
        String s = e.getAsString();
        if (s.length() > 100_000) throw new IllegalArgumentException(where + " is too long");
        return s;
    }

    private static int integer(JsonObject o, String key, String where) {
        return asInt(field(o, key, where), where + " '" + key + "'");
    }

    private static int asInt(JsonElement e, String where) {
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException(where + " must be a number");
        JsonPrimitive p = e.getAsJsonPrimitive();
        double d = p.getAsDouble();
        if (d != Math.rint(d) || Math.abs(d) > 1_000_000_000) throw new IllegalArgumentException(where + " must be an integer within ±1e9");
        return (int) d;
    }

    private static boolean bool(JsonObject o, String key, String where) {
        JsonElement e = field(o, key, where);
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isBoolean()) throw new IllegalArgumentException(where + ": '" + key + "' must be true or false");
        return e.getAsBoolean();
    }

    private static JsonArray array(JsonObject o, String key, String where) {
        JsonElement e = field(o, key, where);
        if (!e.isJsonArray()) throw new IllegalArgumentException(where + ": '" + key + "' must be an array");
        if (e.getAsJsonArray().size() > Elaborator.MAX_PARTS) throw new IllegalArgumentException(where + ": '" + key + "' has too many entries");
        return e.getAsJsonArray();
    }

    private static JsonObject obj(JsonElement e, String where) {
        if (!e.isJsonObject()) throw new IllegalArgumentException(where + " must be an object");
        return e.getAsJsonObject();
    }
}
