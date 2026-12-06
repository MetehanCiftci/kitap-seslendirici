package com.metehan.kitapseslendirici.tts;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Küçük JSON okuyucu (yalnızca okuma). Edge'in zamanlama mesajlarını çözmek için;
 * org.json'a bağlı olmadığı için masaüstü Java testlerinde de çalışır.
 * Nesne → Map, dizi → List, sayı → Double/Long, metin → String, true/false → Boolean, null → null.
 */
public final class MiniJson {
    private final String s;
    private int i;

    private MiniJson(String s) { this.s = s; }

    public static Object parse(String s) {
        MiniJson p = new MiniJson(s);
        p.bosluk();
        Object v = p.deger();
        p.bosluk();
        if (p.i != s.length()) throw new IllegalArgumentException("JSON sonunda fazlalık var (konum " + p.i + ")");
        return v;
    }

    private void bosluk() {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
    }

    private char bak() {
        if (i >= s.length()) throw new IllegalArgumentException("JSON beklenmedik şekilde bitti");
        return s.charAt(i);
    }

    private Object deger() {
        char c = bak();
        switch (c) {
            case '{': return nesne();
            case '[': return dizi();
            case '"': return metin();
            case 't': beklenen("true"); return Boolean.TRUE;
            case 'f': beklenen("false"); return Boolean.FALSE;
            case 'n': beklenen("null"); return null;
            default: return sayi();
        }
    }

    private void beklenen(String k) {
        if (!s.startsWith(k, i)) throw new IllegalArgumentException("JSON hatası: '" + k + "' bekleniyordu (konum " + i + ")");
        i += k.length();
    }

    private Map<String, Object> nesne() {
        Map<String, Object> m = new LinkedHashMap<>();
        i++;
        bosluk();
        if (bak() == '}') { i++; return m; }
        while (true) {
            bosluk();
            String k = metin();
            bosluk();
            if (bak() != ':') throw new IllegalArgumentException("JSON hatası: ':' bekleniyordu (konum " + i + ")");
            i++;
            bosluk();
            m.put(k, deger());
            bosluk();
            char c = bak();
            i++;
            if (c == '}') return m;
            if (c != ',') throw new IllegalArgumentException("JSON hatası: ',' ya da '}' bekleniyordu (konum " + (i - 1) + ")");
        }
    }

    private List<Object> dizi() {
        List<Object> l = new ArrayList<>();
        i++;
        bosluk();
        if (bak() == ']') { i++; return l; }
        while (true) {
            bosluk();
            l.add(deger());
            bosluk();
            char c = bak();
            i++;
            if (c == ']') return l;
            if (c != ',') throw new IllegalArgumentException("JSON hatası: ',' ya da ']' bekleniyordu (konum " + (i - 1) + ")");
        }
    }

    private String metin() {
        if (bak() != '"') throw new IllegalArgumentException("JSON hatası: metin bekleniyordu (konum " + i + ")");
        i++;
        StringBuilder b = new StringBuilder();
        while (true) {
            char c = bak();
            i++;
            if (c == '"') return b.toString();
            if (c != '\\') { b.append(c); continue; }
            char e = bak();
            i++;
            switch (e) {
                case '"': b.append('"'); break;
                case '\\': b.append('\\'); break;
                case '/': b.append('/'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'n': b.append('\n'); break;
                case 'r': b.append('\r'); break;
                case 't': b.append('\t'); break;
                case 'u':
                    b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                    i += 4;
                    break;
                default: throw new IllegalArgumentException("JSON hatası: geçersiz kaçış \\" + e);
            }
        }
    }

    private Object sayi() {
        int bas = i;
        while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
        String t = s.substring(bas, i);
        if (t.isEmpty()) throw new IllegalArgumentException("JSON hatası: beklenmeyen karakter '" + s.charAt(bas) + "' (konum " + bas + ")");
        if (t.indexOf('.') < 0 && t.indexOf('e') < 0 && t.indexOf('E') < 0) {
            try { return Long.parseLong(t); } catch (NumberFormatException ignored) { }
        }
        return Double.parseDouble(t);
    }

    // ── kısa yardımcılar ──
    @SuppressWarnings("unchecked")
    public static Map<String, Object> obj(Object o) { return o instanceof Map ? (Map<String, Object>) o : null; }

    @SuppressWarnings("unchecked")
    public static List<Object> arr(Object o) { return o instanceof List ? (List<Object>) o : null; }

    public static long num(Object o, long varsayilan) { return o instanceof Number ? ((Number) o).longValue() : varsayilan; }

    /** JSON metni için kaçış uygular (yazmak için). */
    public static String quote(String s) {
        StringBuilder b = new StringBuilder(s.length() + 16).append('"');
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20 || c == 0x2028 || c == 0x2029) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
