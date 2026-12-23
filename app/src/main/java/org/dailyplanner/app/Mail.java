package org.dailyplanner.app;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** A small read-only IMAP reader for Gmail. It opens the inbox with EXAMINE, so it can never change or mark mail. */
final class Mail implements AutoCloseable {
    static final class AuthException extends IOException {
        AuthException(String m) { super(m); }
    }

    static final class Msg {
        String id = "", from = "", subject = "", text = "";
        long date;
    }

    private static final Charset RAW = StandardCharsets.ISO_8859_1;
    private static final int MAX_BYTES = 150000;
    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private int tag = 0;

    static Mail gmail(String user, String pass) throws IOException {
        Socket plain = new Socket();
        plain.connect(new InetSocketAddress("imap.gmail.com", 993), 15000);
        plain.setSoTimeout(30000);
        SSLSocket s = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(plain, "imap.gmail.com", 993, true);
        try {
            s.startHandshake();
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify("imap.gmail.com", s.getSession()))
                throw new SSLPeerUnverifiedException("Not Gmail");
            return new Mail(s, user, pass);
        } catch (IOException | RuntimeException e) {
            s.close();
            throw e;
        }
    }

    Mail(Socket s, String user, String pass) throws IOException {
        socket = s;
        in = new BufferedInputStream(s.getInputStream(), 16384);
        out = s.getOutputStream();
        line();
        List<byte[]> r = command("LOGIN " + quote(user) + " " + quote(pass));
        String last = new String(r.get(r.size() - 1), RAW);
        if (!last.startsWith("OK")) throw new AuthException(last);
    }

    private static String quote(String s) {
        return '"' + s.replaceAll("[\\r\\n]", "").replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    /** Reads one line. Literals ({n} at the end) are read whole and kept inside it. */
    private byte[] line() throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int start = 0;
        while (true) {
            int c = in.read();
            if (c < 0) throw new EOFException("Gmail closed the connection");
            if (c != '\n') { b.write(c); continue; }
            byte[] a = b.toByteArray();
            String tail = new String(a, start, a.length - start, RAW);
            Matcher m = Pattern.compile("\\{(\\d+)\\}\\r?$").matcher(tail);
            if (!m.find()) return a;
            b.write('\n');
            int n = Integer.parseInt(m.group(1));
            byte[] buf = new byte[8192];
            while (n > 0) {
                int k = in.read(buf, 0, Math.min(buf.length, n));
                if (k < 0) throw new EOFException("Gmail closed the connection");
                b.write(buf, 0, k);
                n -= k;
            }
            start = b.size();
        }
    }

    /** Sends a command. Returns the untagged lines, then the result line without its tag. */
    private List<byte[]> command(String c) throws IOException {
        String t = "a" + (++tag) + " ";
        out.write((t + c + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
        List<byte[]> r = new ArrayList<>();
        while (true) {
            byte[] l = line();
            if (new String(l, 0, Math.min(l.length, t.length()), RAW).equals(t)) {
                r.add(java.util.Arrays.copyOfRange(l, t.length(), l.length));
                return r;
            }
            r.add(l);
        }
    }

    private List<byte[]> ok(String c) throws IOException {
        List<byte[]> r = command(c);
        String last = new String(r.get(r.size() - 1), RAW);
        if (!last.startsWith("OK")) throw new IOException(last);
        return r;
    }

    List<Msg> recent(String gmailQuery, int max) throws IOException {
        ok("EXAMINE INBOX");
        List<String> ids = new ArrayList<>();
        for (byte[] l : ok("UID SEARCH X-GM-RAW " + quote(gmailQuery))) {
            String s = new String(l, RAW).trim();
            if (s.startsWith("* SEARCH")) for (String x : s.substring(8).trim().split("\\s+")) if (!x.isEmpty()) ids.add(x);
        }
        if (ids.size() > max) ids = ids.subList(ids.size() - max, ids.size());
        List<Msg> res = new ArrayList<>();
        for (String id : ids) {
            for (byte[] l : ok("UID FETCH " + id + " (X-GM-MSGID INTERNALDATE BODY.PEEK[]<0." + MAX_BYTES + ">)")) {
                Msg m = parseFetch(l);
                if (m != null) res.add(m);
            }
        }
        return res;
    }

    @Override public void close() {
        try { command("LOGOUT"); } catch (IOException ignored) { }
        try { socket.close(); } catch (IOException ignored) { }
    }

    static Msg parseFetch(byte[] l) {
        String s = new String(l, RAW);
        if (!s.startsWith("* ") || !s.contains("FETCH")) return null;
        Matcher b = Pattern.compile("BODY\\[\\](?:<\\d+>)? \\{(\\d+)\\}\\r?\\n").matcher(s);
        if (!b.find()) return null;
        String head = s.substring(0, b.start());
        String raw = s.substring(b.end(), Math.min(s.length(), b.end() + Integer.parseInt(b.group(1))));
        String rest = head + s.substring(Math.min(s.length(), b.end() + raw.length()));
        Msg m = new Msg();
        Matcher x = Pattern.compile("X-GM-MSGID (\\d+)").matcher(rest);
        if (x.find()) m.id = x.group(1);
        x = Pattern.compile("INTERNALDATE \"([^\"]+)\"").matcher(rest);
        try {
            if (x.find()) m.date = new SimpleDateFormat("dd-MMM-yyyy HH:mm:ss Z", Locale.ENGLISH).parse(x.group(1).trim()).getTime();
        } catch (java.text.ParseException ignored) { }
        String[] hb = split(raw);
        m.subject = words(header(hb[0], "Subject"));
        m.from = words(header(hb[0], "From")).replaceAll("\\s*<[^>]*>\\s*$", "").replace("\"", "").trim();
        if (m.from.isEmpty()) m.from = header(hb[0], "From").replaceAll("[<>]", "").trim();
        String t = text(hb[0], hb[1], 0);
        t = t.replaceAll("https?://\\S+", " ").replaceAll("[\\u200B-\\u200F\\u034F\\uFEFF\\u00AD\\u2007]", "").replace('\u00A0', ' ')
                .replaceAll("[ \\t\\r]+", " ").replaceAll(" ?\\n[ \\n]*", "\n").trim();
        m.text = t.length() > 12000 ? t.substring(0, 12000) : t;
        return m;
    }

    private static String[] split(String raw) {
        Matcher m = Pattern.compile("\\r?\\n\\r?\\n").matcher(raw);
        if (raw.startsWith("\r\n")) return new String[]{"", raw.substring(2)};
        if (raw.startsWith("\n")) return new String[]{"", raw.substring(1)};
        return m.find() ? new String[]{raw.substring(0, m.start()), raw.substring(m.end())} : new String[]{raw, ""};
    }

    private static String header(String head, String name) {
        for (String h : head.replaceAll("\\r?\\n[ \\t]+", " ").split("\\r?\\n"))
            if (h.regionMatches(true, 0, name + ":", 0, name.length() + 1)) return h.substring(name.length() + 1).trim();
        return "";
    }

    private static String param(String value, String name) {
        Matcher m = Pattern.compile("(?i);\\s*" + name + "\\s*=\\s*(?:\"([^\"]*)\"|([^;\\s]+))").matcher(value);
        return !m.find() ? "" : m.group(1) != null ? m.group(1) : m.group(2);
    }

    private static Charset charset(String n) {
        try { return n.isEmpty() ? StandardCharsets.UTF_8 : Charset.forName(n.trim()); } catch (RuntimeException e) { return StandardCharsets.UTF_8; }
    }

    private static String text(String head, String body, int depth) {
        String type = header(head, "Content-Type"), low = type.toLowerCase(Locale.ROOT);
        if (low.startsWith("multipart/") && depth < 6) {
            String bound = param(type, "boundary"), best = "";
            if (bound.isEmpty()) return "";
            boolean alt = low.startsWith("multipart/alternative");
            StringBuilder all = new StringBuilder();
            String[] parts = ("\n" + body).split("\\r?\\n--" + Pattern.quote(bound));
            for (int i = 1; i < parts.length; i++) {
                if (parts[i].startsWith("--")) break;
                String[] hb = split(parts[i].replaceFirst("^[ \\t]*\\r?\\n", ""));
                String t = text(hb[0], hb[1], depth + 1).trim();
                // Some senders put an empty stub in the plain-text part, so take the first one with real content
                if (alt) { if (best.length() < 200 && t.length() > best.length()) best = t; }
                else if (!t.isEmpty()) all.append(t).append('\n');
            }
            return alt ? best : all.toString();
        }
        if (!type.isEmpty() && !low.startsWith("text/plain") && !low.startsWith("text/html")) return "";
        if (header(head, "Content-Disposition").toLowerCase(Locale.ROOT).startsWith("attachment")) return "";
        String s = new String(decode(body, header(head, "Content-Transfer-Encoding").trim().toLowerCase(Locale.ROOT)), charset(param(type, "charset")));
        return low.startsWith("text/html") ? strip(s) : s;
    }

    private static byte[] decode(String s, String enc) {
        if (enc.equals("base64")) {
            String c = s.replaceAll("[^A-Za-z0-9+/]", "");
            return Base64.getDecoder().decode(c.length() % 4 == 1 ? c.substring(0, c.length() - 1) : c);
        }
        return enc.equals("quoted-printable") ? qp(s.replaceAll("=[ \\t]*\\r?\\n", "")) : s.getBytes(RAW);
    }

    private static byte[] qp(String s) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '=' && i + 2 < s.length()) {
                int h = Character.digit(s.charAt(i + 1), 16), l = Character.digit(s.charAt(i + 2), 16);
                if (h >= 0 && l >= 0) { b.write(h * 16 + l); i += 2; continue; }
            }
            b.write(c);
        }
        return b.toByteArray();
    }

    /** Decodes =?utf-8?B?...?= words in a header. */
    static String words(String s) {
        s = s.replaceAll("(\\?=)\\s+(=\\?)", "$1$2");
        Matcher m = Pattern.compile("=\\?([^?*]+)(?:\\*[^?]*)?\\?([bBqQ])\\?([^?]*)\\?=").matcher(s);
        StringBuilder o = new StringBuilder();
        ByteArrayOutputStream run = new ByteArrayOutputStream();
        String cs = null;
        int at = 0;
        while (m.find()) {
            if (cs != null && (m.start() != at || !cs.equalsIgnoreCase(m.group(1)))) { o.append(new String(run.toByteArray(), charset(cs))); run.reset(); }
            if (m.start() > at) o.append(new String(s.substring(at, m.start()).getBytes(RAW), StandardCharsets.UTF_8));
            byte[] d = m.group(2).equalsIgnoreCase("b") ? decode(m.group(3), "base64") : qp(m.group(3).replace('_', ' '));
            run.write(d, 0, d.length);
            cs = m.group(1);
            at = m.end();
        }
        if (cs != null) o.append(new String(run.toByteArray(), charset(cs)));
        return o.append(new String(s.substring(at).getBytes(RAW), StandardCharsets.UTF_8)).toString().trim();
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
