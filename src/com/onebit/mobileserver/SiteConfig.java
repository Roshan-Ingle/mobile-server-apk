package com.onebit.mobileserver;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public class SiteConfig {
    public static final String MODE_STATIC = "static";
    public static final String MODE_NODE = "node";
    private static final String PREFS = "mobile_server_v2";
    private static final String KEY_SITES = "sites_json";

    public String id;
    public String name;
    public String mode;          // "static" or "node"
    public String treeUri;
    public String folderName;
    public String entryFile;     // for node mode, e.g. "index.js"
    public int port;
    public String customDomain;  // optional, e.g. "app.1bit.sbs"
    public boolean autoStart;    // restart on boot / keep active

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            o.put("mode", mode);
            o.put("treeUri", treeUri);
            o.put("folderName", folderName);
            o.put("entryFile", entryFile == null ? "index.js" : entryFile);
            o.put("port", port);
            o.put("customDomain", customDomain == null ? "" : customDomain);
            o.put("autoStart", autoStart);
        } catch (Exception ignored) {
        }
        return o;
    }

    public static SiteConfig fromJson(JSONObject o) {
        SiteConfig s = new SiteConfig();
        s.id = o.optString("id", "s" + System.currentTimeMillis());
        s.name = o.optString("name", "Site");
        s.mode = o.optString("mode", MODE_STATIC);
        s.treeUri = o.optString("treeUri", "");
        s.folderName = o.optString("folderName", "Folder");
        s.entryFile = o.optString("entryFile", "index.js");
        s.port = o.optInt("port", 8080);
        s.customDomain = o.optString("customDomain", "");
        s.autoStart = o.optBoolean("autoStart", false);
        return s;
    }

    public static List<SiteConfig> loadAll(Context ctx) {
        List<SiteConfig> list = new ArrayList<>();
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String raw = sp.getString(KEY_SITES, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                list.add(fromJson(arr.getJSONObject(i)));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public static void saveAll(Context ctx, List<SiteConfig> sites) {
        JSONArray arr = new JSONArray();
        for (SiteConfig s : sites) {
            arr.put(s.toJson());
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_SITES, arr.toString())
                .apply();
    }

    public static SiteConfig findById(Context ctx, String id) {
        for (SiteConfig s : loadAll(ctx)) {
            if (s.id.equals(id)) return s;
        }
        return null;
    }

    public static int nextFreePort(List<SiteConfig> sites) {
        int port = 8080;
        boolean used = true;
        while (used && port < 65000) {
            used = false;
            for (SiteConfig s : sites) {
                if (s.port == port) {
                    used = true;
                    port++;
                    break;
                }
            }
        }
        return port;
    }
}
