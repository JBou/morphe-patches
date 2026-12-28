package app.patches.extension.nzbtarsier;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class NzbKingAuth {

    public static Object search(Object nzbLnkObj) {
        try {
            // extract header (field b) from NZBLnk
            Field f = nzbLnkObj.getClass().getDeclaredField("b");
            f.setAccessible(true);
            String header = (String) f.get(nzbLnkObj);
            if (header == null || header.isEmpty()) return null;

            Context ctx = getContext();
            String username = null;
            String password = null;
            if (ctx != null) {
                SharedPreferences prefs = android.preference.PreferenceManager.getDefaultSharedPreferences(ctx);
                username = prefs.getString("nzbking_username", null);
                password = prefs.getString("nzbking_password", null);
            }

            CookieManager cm = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
            CookieHandler.setDefault(cm);

            // sign in if credentials provided
            if (username != null && !username.isEmpty() && password != null && !password.isEmpty()) {
                doSignIn(cm, username, password);
            }

            // search
            String searchUrl = "https://www.nzbking.com/?q=" + URLEncoder.encode(header, "UTF-8");
            String html = httpGet(searchUrl);
            if (html == null) return null;

            String quoted = Pattern.quote(header);
            Pattern p = Pattern.compile("<div class='search-subject'>.*?" + quoted + ".*?/nzb:([a-f0-9]+)/.*?parts:\\s*(\\d+)\\s*/\\s*(\\d+).*?</div>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
            Matcher m = p.matcher(html);
            if (!m.find()) {
                // fallback: looser match (any result containing the id/parts near subject)
                Pattern p2 = Pattern.compile("/nzb:([a-f0-9]+)/.*?parts:\\s*(\\d+)\\s*/\\s*(\\d+)", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
                m = p2.matcher(html);
                if (!m.find()) return null;
            }
            String id = m.group(1);
            float have = parseFloatSafe(m.group(2), 1f);
            float total = parseFloatSafe(m.group(3), 1f);
            if (total == 0f) total = 1f;
            String url = "https://www.nzbking.com/nzb:" + id + "/";
            return makeQg1(url, have / total);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void doSignIn(CookieManager cm, String username, String password) throws Exception {
        String page = httpGet("https://www.nzbking.com/signin.html");
        if (page == null) return;
        String csrf = null;
        // extract csrfmiddlewaretoken value
        Pattern p = Pattern.compile("name=[\"']csrfmiddlewaretoken[\"'][^>]*value=[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(page);
        if (m.find()) {
            csrf = m.group(1);
        } else {
            // try reversed attribute order
            Pattern p2 = Pattern.compile("value=[\"']([^\"']+)[\"'][^>]*name=[\"']csrfmiddlewaretoken[\"']", Pattern.CASE_INSENSITIVE);
            Matcher m2 = p2.matcher(page);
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
        // read response to complete request (and allow cookies to be stored)
        readStream(code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream());
        conn.disconnect();
    }

    private static String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0");
        conn.setRequestProperty("Accept", "text/html,application/json,*/*");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        int code = conn.getResponseCode();
        String body = readStream(code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream());
        conn.disconnect();
        if (code < 200 || code >= 400) return null;
        return body;
    }

    private static String readStream(InputStream is) throws Exception {
        if (is == null) return null;
        BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[4096];
        int n;
        while ((n = br.read(buf)) != -1) {
            sb.append(buf, 0, n);
            if (sb.length() > 2_000_000) break; // safety cap
        }
        br.close();
        return sb.toString();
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
