package de.xclipsen.loader;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.fabricmc.loader.impl.lib.gson.JsonReader;
import net.fabricmc.loader.impl.lib.gson.JsonToken;

/** Minimal JSON for the loader's small files and the release manifest; the game's Gson is not reachable yet. */
final class Json {
	private Json() {
	}

	/** Parses an object into maps, lists, strings, doubles, booleans and nulls. */
	static Map<String, Object> parseObject(String text) throws IOException {
		JsonReader reader = new JsonReader(new StringReader(text));
		Object value = read(reader, 0);
		if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("Trailing JSON content");
		if (!(value instanceof Map)) throw new IOException("Expected a JSON object");
		@SuppressWarnings("unchecked")
		Map<String, Object> map = (Map<String, Object>) value;
		return map;
	}

	private static Object read(JsonReader reader, int depth) throws IOException {
		if (depth > 16) throw new IOException("JSON nested too deeply");
		switch (reader.peek()) {
		case BEGIN_OBJECT: {
			Map<String, Object> map = new LinkedHashMap<>();
			reader.beginObject();
			while (reader.hasNext()) {
				String key = reader.nextName();
				map.put(key, read(reader, depth + 1));
			}
			reader.endObject();
			return map;
		}
		case BEGIN_ARRAY: {
			List<Object> list = new ArrayList<>();
			reader.beginArray();
			while (reader.hasNext()) list.add(read(reader, depth + 1));
			reader.endArray();
			return list;
		}
		case STRING:
			return reader.nextString();
		case NUMBER:
			return Double.parseDouble(reader.nextString());
		case BOOLEAN:
			return reader.nextBoolean();
		case NULL:
			reader.nextNull();
			return null;
		default:
			throw new IOException("Unexpected JSON token " + reader.peek());
		}
	}

	static String string(Map<String, Object> map, String key) {
		Object value = map.get(key);
		return value instanceof String ? (String) value : null;
	}

	static long number(Map<String, Object> map, String key, long fallback) {
		Object value = map.get(key);
		return value instanceof Double ? ((Double) value).longValue() : fallback;
	}

	static boolean bool(Map<String, Object> map, String key, boolean fallback) {
		Object value = map.get(key);
		return value instanceof Boolean ? (Boolean) value : fallback;
	}

	@SuppressWarnings("unchecked")
	static Map<String, Object> object(Map<String, Object> map, String key) {
		Object value = map.get(key);
		return value instanceof Map ? (Map<String, Object>) value : null;
	}

	/** Writes a flat object of strings, numbers and booleans (insertion order), pretty-printed. */
	static String write(Map<String, Object> map) {
		StringBuilder out = new StringBuilder("{\n");
		int index = 0;
		for (Map.Entry<String, Object> entry : map.entrySet()) {
			out.append("  ").append(quote(entry.getKey())).append(": ");
			Object value = entry.getValue();
			if (value == null) out.append("null");
			else if (value instanceof Number || value instanceof Boolean) out.append(value);
			else out.append(quote(value.toString()));
			out.append(++index < map.size() ? ",\n" : "\n");
		}
		return out.append("}\n").toString();
	}

	static String quote(String value) {
		StringBuilder out = new StringBuilder(value.length() + 2).append('"');
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			switch (c) {
			case '"': out.append("\\\""); break;
			case '\\': out.append("\\\\"); break;
			case '\n': out.append("\\n"); break;
			case '\r': out.append("\\r"); break;
			case '\t': out.append("\\t"); break;
			default:
				if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
				else out.append(c);
			}
		}
		return out.append('"').toString();
	}
}
