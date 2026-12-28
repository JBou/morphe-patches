package app.patches.extension.nzbtarsier;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class NzbKingAuth {

    private static String strField(Object obj, String name) throws Exception {
        Field f = obj.getClass().getDeclaredField(name);
        f.setAccessible(true);
        Object v = f.get(obj);
        return v == null ? null : v.toString();
    }

    public static Object search(Object nzbLnkObj) {
        try {
            String header = strField(nzbLnkObj, "b"); // NZBLnk.header
            String title = strField(nzbLnkObj, "a");  // NZBLnk.title
            String password = strField(nzbLnkObj, "d"); // NZBLnk.password
            String linkCategory = strField(nzbLnkObj, "e"); // NZBLnk.category
            if (header == null || header.isEmpty()) return null;
            if (title == null || title.isEmpty()) title = header;

            Context ctx = getContext();
            SharedPreferences prefs = ctx == null ? null
                    : android.preference.PreferenceManager.getDefaultSharedPreferences(ctx);
            String username = prefs == null ? null : prefs.getString("nzbking_username", null);
            String passwordCfg = prefs == null ? null : prefs.getString("nzbking_password", null);

            CookieManager cm = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
            CookieHandler.setDefault(cm);
            loadCookies(cm, prefs);

            boolean hasCreds = username != null && !username.isEmpty()
                    && passwordCfg != null && !passwordCfg.isEmpty();
            // Sign in only when there is no cached session cookie.
            if (hasCreds && !hasSessionCookie(cm)) {
                doSignIn(username, passwordCfg);
                saveCookies(cm, prefs);
            }

            String html = httpGet("https://www.nzbking.com/?q=" + URLEncoder.encode(header, "UTF-8"));
            Matcher m = matchResult(html, header);
            if (m == null && hasCreds) {
                // Session may have expired: sign in fresh and retry once.
                doSignIn(username, passwordCfg);
                saveCookies(cm, prefs);
                html = httpGet("https://www.nzbking.com/?q=" + URLEncoder.encode(header, "UTF-8"));
                m = matchResult(html, header);
            }
            if (m == null) return null;

            String id = m.group(1);
            float have = parseFloatSafe(m.group(2), 1f);
            float total = parseFloatSafe(m.group(3), 1f);
            if (total == 0f) total = 1f;
            String url = "https://www.nzbking.com/nzb:" + id + "/";

            // Like NZBDonkey: download the NZB ourselves (with the session
            // cookie) and push the file content to the target servers.
            // Sending the URL to SABnzbd/NZBGet (mode=addurl / append with URL)
            // fails, because those servers cannot log in to NZBKing.
            byte[] nzbBytes = httpGetBytes(url);
            if (nzbBytes == null || nzbBytes.length == 0) {
                // Fall back to the old behaviour (URL); works for anonymous access.
                return makeQg1(url, have / total);
            }
            boolean pushed = pushToTargets(ctx, prefs, title, password, linkCategory, header, nzbBytes, have / total);
            if (pushed) {
                // Already transmitted by us; returning null prevents the app
                // from sending the (unfetchable) NZBKing URL to the servers again.
                return null;
            }
            // No active SABnzbd/NZBGet target we could push to: fall back to URL.
            return makeQg1(url, have / total);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Matcher matchResult(String html, String header) {
        if (html == null) return null;
        String quoted = Pattern.quote(header);
        Pattern p = Pattern.compile("<div class='search-subject'>.*?" + quoted + ".*?/nzb:([a-f0-9]+)/.*?parts:\\s*(\\d+)\\s*/\\s*(\\d+).*?</div>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
        Matcher m = p.matcher(html);
        if (m.find()) return m;
        Pattern p2 = Pattern.compile("/nzb:([a-f0-9]+)/.*?parts:\\s*(\\d+)\\s*/\\s*(\\d+)", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
        m = p2.matcher(html);
        return m.find() ? m : null;
    }

    // ---- cookie cache (persisted in default SharedPreferences) ----

    private static boolean hasSessionCookie(CookieManager cm) {
        try {
            List<HttpCookie> cookies = cm.getCookieStore().get(new URI("https://www.nzbking.com/"));
            for (HttpCookie c : cookies) {
                if ("__Host-nzbking".equals(c.getName())) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static void loadCookies(CookieManager cm, SharedPreferences prefs) {
        if (prefs == null) return;
        try {
            String saved = prefs.getString("nzbking_cookies", null);
            if (saved == null || saved.isEmpty()) return;
            for (String part : saved.split(";")) {
                int eq = part.indexOf('=');
                if (eq <= 0) continue;
                HttpCookie c = new HttpCookie(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
                c.setDomain("www.nzbking.com");
                c.setPath("/");
                c.setSecure(true);
                cm.getCookieStore().add(new URI("https://www.nzbking.com/"), c);
            }
        } catch (Throwable ignored) {}
    }

    private static void saveCookies(CookieManager cm, SharedPreferences prefs) {
        if (prefs == null) return;
        try {
            List<HttpCookie> cookies = cm.getCookieStore().get(new URI("https://www.nzbking.com/"));
            StringBuilder sb = new StringBuilder();
            for (HttpCookie c : cookies) {
                if (sb.length() > 0) sb.append("; ");
                sb.append(c.getName()).append("=").append(c.getValue());
            }
            prefs.edit().putString("nzbking_cookies", sb.toString()).apply();
        } catch (Throwable ignored) {}
    }

    // ---- NZBKing sign-in ----

    private static void doSignIn(String username, String password) throws Exception {
        String page = httpGet("https://www.nzbking.com/signin.html");
        if (page == null) return;
        String csrf = null;
        Matcher m = Pattern.compile("name=[\"']csrfmiddlewaretoken[\"'][^>]*value=[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE).matcher(page);
        if (m.find()) csrf = m.group(1);
        if (csrf == null) {
            Matcher m2 = Pattern.compile("value=[\"']([^\"']+)[\"'][^>]*name=[\"']csrfmiddlewaretoken[\"']", Pattern.CASE_INSENSITIVE).matcher(page);
            if (m2.find()) csrf = m2.group(1);
        }
        if (csrf == null) return;

        String body = "csrfmiddlewaretoken=" + URLEncoder.encode(csrf, "UTF-8")
                + "&currenturl="
                + "&user=" + URLEncoder.encode(username, "UTF-8")
                + "&current-password=" + URLEncoder.encode(password, "UTF-8");

        HttpURLConnection conn = (HttpURLConnection) new URL("https://www.nzbking.com/signin/").openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        conn.setRequestProperty("Origin", "https://www.nzbking.com");
        conn.setRequestProperty("Referer", "https://www.nzbking.com/signin.html");
        conn.setRequestProperty("X-Requested-With", "XMLHttpRequest");
        conn.setRequestProperty("User-Agent", "Mozilla/5.0");
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        conn.setRequestProperty("Content-Length", String.valueOf(bytes.length));
        OutputStream os = conn.getOutputStream();
        os.write(bytes);
        os.flush();
        os.close();
        int code = conn.getResponseCode();
        readStream(code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream());
        conn.disconnect();
    }

    // ---- direct push to targets (like NZBDonkey) ----

    private static boolean pushToTargets(Context ctx, SharedPreferences prefs, String title,
                                         String password, String linkCategory, String header,
                                         byte[] nzbBytes, float health) {
        if (prefs == null) return false;
        boolean pushed = false;
        try {
            SharedPreferences sab = ctx.getSharedPreferences("server_plugin_sabnzbd", Context.MODE_PRIVATE);
            if (sab.getBoolean("active", false)) {
                pushed |= pushSabnzbd(sab, title, password, linkCategory, nzbBytes);
            }
        } catch (Throwable ignored) {}
        try {
            SharedPreferences get = ctx.getSharedPreferences("server_plugin_nzbget", Context.MODE_PRIVATE);
            if (get.getBoolean("active", false)) {
                pushed |= pushNzbget(get, title, password, linkCategory, header, nzbBytes, health);
            }
        } catch (Throwable ignored) {}
        return pushed;
    }

    private static boolean pushSabnzbd(SharedPreferences sab, String title, String password,
                                       String linkCategory, byte[] nzbBytes) {
        try {
            String host = sab.getString("host", null);
            String apikey = sab.getString("apikey", null);
            if (host == null || apikey == null) return false;
            String base = host.endsWith("/") ? host.substring(0, host.length() - 1) : host;
            String filename = title + ".nzb";
            String category = linkCategory != null && !linkCategory.isEmpty()
                    ? linkCategory : sab.getString("category", "*");
            boolean paused = sab.getBoolean("paused", false);

            String url = base + "/api?mode=addfile&output=json"
                    + "&apikey=" + URLEncoder.encode(apikey, "UTF-8")
                    + "&nzbname=" + URLEncoder.encode(filename, "UTF-8")
                    + "&cat=" + URLEncoder.encode(category == null ? "*" : category, "UTF-8")
                    + "&priority=" + (paused ? "-2" : "-100")
                    + (password != null && !password.isEmpty()
                        ? "&password=" + URLEncoder.encode(password, "UTF-8") : "");

            String boundary = "----NzbKingAuthBoundary" + System.nanoTime();
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            if (sab.getBoolean("rp_active", false)) {
                String user = sab.getString("rp_user", "");
                String pass = sab.getString("rp_pass", "");
                String token = Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                conn.setRequestProperty("Authorization", "Basic " + token);
            }
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bos.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
            bos.write(("Content-Disposition: form-data; name=\"name\"; filename=\"" + filename + "\"\r\n").getBytes(StandardCharsets.UTF_8));
            bos.write("Content-Type: text/xml\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            bos.write(nzbBytes);
            bos.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            byte[] body = bos.toByteArray();
            conn.setRequestProperty("Content-Length", String.valueOf(body.length));
            OutputStream os = conn.getOutputStream();
            os.write(body);
            os.flush();
            os.close();
            int code = conn.getResponseCode();
            String resp = readStream(code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream());
            conn.disconnect();
            return resp != null && resp.contains("\"status\":true");
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean pushNzbget(SharedPreferences get, String title, String password,
                                      String linkCategory, String header, byte[] nzbBytes, float health) {
        try {
            String host = get.getString("host", null);
            if (host == null) return false;
            String base = host.endsWith("/") ? host.substring(0, host.length() - 1) : host;
            String category = linkCategory != null && !linkCategory.isEmpty()
                    ? linkCategory : get.getString("category", "");
            if (category == null) category = "";
            boolean paused = get.getBoolean("paused", false);
            String user = get.getString("username", "");
            String pass = get.getString("password", "");

            JSONArray params = new JSONArray();
            params.put(title + ".nzb");
            params.put(Base64.encodeToString(nzbBytes, Base64.NO_WRAP));
            params.put(category);
            params.put(0);
            params.put(false);
            params.put(paused);
            params.put(header);
            params.put((int) Math.ceil(health * 100));
            params.put("Score");
            JSONArray extra = new JSONArray();
            if (password != null && !password.isEmpty()) {
                extra.put(new JSONObject().put("*Unpack:password", password));
            }
            params.put(extra);

            JSONObject req = new JSONObject();
            req.put("method", "append");
            req.put("params", params);
            byte[] body = req.toString().getBytes(StandardCharsets.UTF_8);

            HttpURLConnection conn = (HttpURLConnection) new URL(base).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            String token = Base64.encodeToString(((user == null ? "" : user) + ":" + (pass == null ? "" : pass)).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            conn.setRequestProperty("Authorization", "Basic " + token);
            conn.setRequestProperty("Content-Length", String.valueOf(body.length));
            OutputStream os = conn.getOutputStream();
            os.write(body);
            os.flush();
            os.close();
            int code = conn.getResponseCode();
            String resp = readStream(code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream());
            conn.disconnect();
            return resp != null && !resp.contains("\"error\":{");
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- http helpers ----

    private static String httpGet(String urlStr) throws Exception {
        byte[] b = httpGetBytes(urlStr);
        return b == null ? null : new String(b, StandardCharsets.UTF_8);
    }

    private static byte[] httpGetBytes(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0");
        conn.setRequestProperty("Accept", "text/html,application/json,*/*");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        int code = conn.getResponseCode();
        InputStream is = code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
        byte[] body = readBytes(is);
        conn.disconnect();
        if (code < 200 || code >= 400) return null;
        return body;
    }

    private static String readStream(InputStream is) throws Exception {
        byte[] b = readBytes(is);
        return b == null ? null : new String(b, StandardCharsets.UTF_8);
    }

    private static byte[] readBytes(InputStream is) throws Exception {
        if (is == null) return null;
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) != -1) {
            bos.write(buf, 0, n);
            if (bos.size() > 5_000_000) break;
        }
        is.close();
        return bos.toByteArray();
    }

    private static float parseFloatSafe(String s, float def) {
        try { return Float.parseFloat(s); } catch (Throwable t) { return def; }
    }

    private static Object makeQg1(String url, float health) throws Exception {
        Class<?> cls = Class.forName("qg1");
        Constructor<?> ctor = cls.getConstructor(String.class, float.class);
        return ctor.newInstance(url, health);
    }

    private static Context getContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Application app = (Application) at.getMethod("currentApplication").invoke(null);
            return app;
        } catch (Throwable t) {
            return null;
        }
    }
}
