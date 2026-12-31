package org.dailyplanner.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads recent inbox mail through Google's Gmail API, with a token that only allows reading. */
final class Mail {
    static final class HttpException extends IOException {
        final int code;
        HttpException(int code, String body) { super(body); this.code = code; }
    }

    private static final String API = "https://gmail.googleapis.com/gmail/v1/users/me/messages";

    /** Adds the newest matching messages that have not been looked at before, reading a few at once. */
    static void recent(String token, String query, int max, Set<String> skip, JSONArray into) throws IOException, JSONException {
        List<String> ids = new ArrayList<>();
        String page = "";
        do {
            JSONObject r = get(token, API + "?maxResults=500&q=" + URLEncoder.encode(query, "UTF-8") + (page.isEmpty() ? "" : "&pageToken=" + URLEncoder.encode(page, "UTF-8")));
            JSONArray list = r.optJSONArray("messages");
            for (int i = 0; list != null && i < list.length() && ids.size() < max; i++) {
                String id = list.getJSONObject(i).getString("id");
                if (skip.add(id)) ids.add(id);
            }
            page = r.optString("nextPageToken");
        } while (!page.isEmpty() && ids.size() < max);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<JSONObject>> all = new ArrayList<>();
            for (String id : ids) all.add(pool.submit(() -> one(token, id)));
            for (Future<JSONObject> f : all) if (f.get() != null) into.put(f.get());
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException) throw (IOException) e.getCause();
            throw new IOException(e);
        } catch (InterruptedException e) { throw new IOException(e);
        } finally { pool.shutdownNow(); }
    }

    /** One message, or null if it was deleted meanwhile or is too badly formed to read. */
    private static JSONObject one(String token, String id) throws IOException {
        try { return parse(get(token, API + "/" + id + "?format=full")); }
        catch (HttpException e) { if (e.code == 404) return null; throw e; }
        catch (JSONException | RuntimeException | StackOverflowError e) { return null; }
    }

    /** One request. If Gmail says to slow down, it waits and tries again. */
    static JSONObject get(String token, String url) throws IOException, JSONException {
        for (int go = 0; ; go++) {
            try { return once(token, url); }
            catch (HttpException e) {
                boolean busy = e.code == 429 || e.code >= 500 || e.code == 403 && e.getMessage().contains("ateLimitExceeded");
                if (!busy || go == 3) throw e;
                try { Thread.sleep(1500L << go); } catch (InterruptedException x) { throw new IOException(x); }
            }
        }
    }

    private static JSONObject once(String token, String url) throws IOException, JSONException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        if (!token.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + token);
        try {
            int code = c.getResponseCode();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            try (InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream()) {
                byte[] b = new byte[16384];
                for (int n; in != null && (n = in.read(b)) > 0; ) o.write(b, 0, n);
            }
            String body = new String(o.toByteArray(), StandardCharsets.UTF_8);
            if (code >= 400) throw new HttpException(code, body);
            return new JSONObject(body);
        } finally { c.disconnect(); }
    }

    static JSONObject parse(JSONObject m) throws JSONException {
        JSONObject p = m.getJSONObject("payload");
        String raw = header(p, "From"), from = raw.replaceAll("\\s*<[^>]*>\\s*$", "").replace("\"", "").trim();
        String t = text(p, 0).replaceAll("https?://\\S+", " ").replaceAll("[\\u200B-\\u200F\\u034F\\uFEFF\\u00AD\\u2007]", "").replace('\u00A0', ' ')
                .replaceAll("[ \\t\\r]+", " ").replaceAll(" ?\\n[ \\n]*", "\n").trim();
        return new JSONObject().put("id", m.getString("id")).put("date", Long.parseLong(m.optString("internalDate", "0")))
                .put("from", from.isEmpty() ? raw.replaceAll("[<>]", "").trim() : from).put("subject", header(p, "Subject"))
                .put("text", t.length() > 6000 ? t.substring(0, 6000) : t);
    }

    private static String header(JSONObject part, String name) throws JSONException {
        JSONArray h = part.optJSONArray("headers");
        for (int i = 0; h != null && i < h.length(); i++)
            if (h.getJSONObject(i).optString("name").equalsIgnoreCase(name)) return h.getJSONObject(i).optString("value");
        return "";
    }

    private static String text(JSONObject part, int depth) throws JSONException {
        String type = part.optString("mimeType").toLowerCase(Locale.ROOT);
        JSONArray parts = part.optJSONArray("parts");
        if (parts != null && depth < 8) {
            boolean alt = type.equals("multipart/alternative");
            String best = "";
            StringBuilder all = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                String t = text(parts.getJSONObject(i), depth + 1).trim();
                // Some senders put an empty stub in the plain-text part, so take the first one with real content
                if (alt) { if (best.length() < 200 && t.length() > best.length()) best = t; }
                else if (!t.isEmpty()) all.append(t).append('\n');
            }
            return alt ? best : all.toString();
        }
        JSONObject body = part.optJSONObject("body");
        if (body == null || !body.has("data") || !part.optString("filename").isEmpty() || !type.equals("text/plain") && !type.equals("text/html")) return "";
        String s = new String(Base64.getUrlDecoder().decode(body.getString("data").replace("=", "")), charset(param(header(part, "Content-Type"), "charset")));
        if (s.length() > 400000) s = s.substring(0, 400000);
        return type.equals("text/html") ? strip(s) : s;
    }

    private static String param(String value, String name) {
        Matcher m = Pattern.compile("(?i);\\s*" + name + "\\s*=\\s*(?:\"([^\"]*)\"|([^;\\s]+))").matcher(value);
        return !m.find() ? "" : m.group(1) != null ? m.group(1) : m.group(2);
    }

    private static Charset charset(String n) {
        try { return n.isEmpty() ? StandardCharsets.UTF_8 : Charset.forName(n.trim()); } catch (RuntimeException e) { return StandardCharsets.UTF_8; }
    }

    private static String strip(String h) {
        h = h.replaceAll("(?is)<!--.*?-->|<(style|script|head|title)\\b.*?</\\1\\s*>", " ")
                .replaceAll("\\s+", " ").replaceAll("(?i)<br\\s*/?>|</(p|div|tr|h[1-6]|li|table)\\s*>", "\n").replaceAll("<[^>]*>", " ");
        Matcher m = Pattern.compile("&(#x?[0-9a-fA-F]{1,6}|[a-zA-Z]{2,8});").matcher(h);
        StringBuffer b = new StringBuffer();
        while (m.find()) {
            String e = m.group(1), r;
            if (e.startsWith("#")) {
                try {
                    int c = e.toLowerCase(Locale.ROOT).startsWith("#x") ? Integer.parseInt(e.substring(2), 16) : Integer.parseInt(e.substring(1));
                    r = new String(Character.toChars(c));
                } catch (IllegalArgumentException x) { r = " "; }
            } else switch (e) {
                case "amp": r = "&"; break;
                case "lt": r = "<"; break;
                case "gt": r = ">"; break;
                case "quot": r = "\""; break;
                case "apos": case "rsquo": case "lsquo": r = "'"; break;
                case "pound": r = "£"; break;
                case "euro": r = "€"; break;
                case "ndash": case "mdash": r = "-"; break;
                default: r = " ";
            }
            m.appendReplacement(b, Matcher.quoteReplacement(r));
        }
        return m.appendTail(b).toString();
    }
}
