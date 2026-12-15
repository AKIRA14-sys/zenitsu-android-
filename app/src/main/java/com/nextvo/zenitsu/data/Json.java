package com.nextvo.zenitsu.data;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Small JSON helpers over Android's built-in org.json.
 *
 * Every response getter is null-safe and type-tolerant: a backend that adds a field, or
 * returns null where a string was expected, produces an empty value rather than a crash
 * on a background thread. Nothing here is a general JSON library — it is the small set
 * of reads the API models need.
 */
public final class Json {
    private Json() {}

    public static JSONObject parseObject(String raw) {
        if (raw == null || raw.trim().isEmpty()) return new JSONObject();
        try {
            return new JSONObject(raw);
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    public static JSONObject parseObjectOrNull(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            return new JSONObject(raw);
        } catch (JSONException e) {
            return null;
        }
    }

    public static String str(JSONObject o, String key) {
        if (o == null || o.isNull(key)) return null;
        Object value = o.opt(key);
        if (value == null || value == JSONObject.NULL) return null;
        return String.valueOf(value);
    }

    public static String str(JSONObject o, String key, String fallback) {
        String value = str(o, key);
        return value == null ? fallback : value;
    }

    public static boolean bool(JSONObject o, String key, boolean fallback) {
        if (o == null || o.isNull(key)) return fallback;
        return o.optBoolean(key, fallback);
    }

    public static int integer(JSONObject o, String key, int fallback) {
        if (o == null || o.isNull(key)) return fallback;
        return o.optInt(key, fallback);
    }

    public static Long longOrNull(JSONObject o, String key) {
        if (o == null || o.isNull(key)) return null;
        try {
            return o.getLong(key);
        } catch (JSONException e) {
            return null;
        }
    }

    public static Double doubleOrNull(JSONObject o, String key) {
        if (o == null || o.isNull(key)) return null;
        try {
            double value = o.getDouble(key);
            return Double.isFinite(value) ? value : null;
        } catch (JSONException e) {
            return null;
        }
    }

    public static JSONObject obj(JSONObject o, String key) {
        if (o == null) return null;
        Object value = o.opt(key);
        return value instanceof JSONObject ? (JSONObject) value : null;
    }

    public static JSONArray arr(JSONObject o, String key) {
        if (o == null) return new JSONArray();
        Object value = o.opt(key);
        return value instanceof JSONArray ? (JSONArray) value : new JSONArray();
    }

    public static List<String> stringList(JSONArray array) {
        List<String> out = new ArrayList<>();
        if (array == null) return out;
        for (int i = 0; i < array.length(); i++) {
            Object value = array.opt(i);
            if (value instanceof String && !((String) value).trim().isEmpty()) {
                out.add((String) value);
            }
        }
        return out;
    }

    public static List<JSONObject> objectList(JSONArray array) {
        List<JSONObject> out = new ArrayList<>();
        if (array == null) return out;
        for (int i = 0; i < array.length(); i++) {
            Object value = array.opt(i);
            if (value instanceof JSONObject) out.add((JSONObject) value);
        }
        return out;
    }

    /** Serialises a flat map of string settings into a JSON object body. */
    public static JSONObject of(Object... keyValues) {
        JSONObject out = new JSONObject();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            String key = String.valueOf(keyValues[i]);
            Object value = keyValues[i + 1];
            try {
                if (value == null) out.put(key, JSONObject.NULL);
                else out.put(key, value);
            } catch (JSONException ignored) {
                // A non-serialisable value is skipped rather than crashing the request.
            }
        }
        return out;
    }

    /** Concatenates pending tool names for a readable "read: ..." line, or an empty string. */
    public static String join(Iterable<String> items, String separator) {
        StringBuilder builder = new StringBuilder();
        Iterator<String> it = items.iterator();
        while (it.hasNext()) {
            if (builder.length() > 0) builder.append(separator);
            builder.append(it.next());
        }
        return builder.toString();
    }
}
