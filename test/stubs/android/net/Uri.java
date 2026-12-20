package android.net;

/** Just enough of Uri for the JVM tests. */
public final class Uri {
    private final java.net.URI u;
    private Uri(java.net.URI u) { this.u = u; }
    public static Uri parse(String s) { return new Uri(java.net.URI.create(s)); }
    public String getHost() { return u.getHost(); }
    public String getQueryParameter(String name) {
        String query = u.getRawQuery();
        if (query == null) return null;
        for (String part : query.split("&")) {
            int equals = part.indexOf('=');
            String key = equals < 0 ? part : part.substring(0, equals);
            if (decode(key).equals(name))
                return decode(equals < 0 ? "" : part.substring(equals + 1));
        }
        return null;
    }
    private static String decode(String value) {
        try { return java.net.URLDecoder.decode(value, "UTF-8"); }
        catch (Exception ignored) { return value; }
    }
}
