package com.liskovsoft.smartyoutubetv2.common.cast;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * A TV we can cast to: found on the network (DIAL) and/or linked before (saved screen).
 */
public class CastDevice {
    private static final String PREFS = "cast_devices";
    private static final String KEY_SAVED = "saved";

    /** Stable key: the lounge screen id once known, else the DIAL id */
    public final String id;
    public final String name;
    /** Lounge screen, known after the first connection */
    public final String screenId;
    /** DIAL launch URL, when found on the network */
    public final String dialAppUrl;

    private CastDevice(String id, String name, String screenId, String dialAppUrl) {
        this.id = id;
        this.name = name;
        this.screenId = screenId;
        this.dialAppUrl = dialAppUrl;
    }

    static CastDevice dial(String udn, String name, String appUrl) {
        return new CastDevice("dial:" + udn, name, null, appUrl);
    }

    static CastDevice screen(String screenId, String name) {
        return new CastDevice(screenId, name, screenId, null);
    }

    public boolean isOnNetwork() {
        return dialAppUrl != null;
    }

    // ---------------- Saved TVs ----------------

    static synchronized List<CastDevice> loadSaved(Context context) {
        List<CastDevice> result = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(prefs(context).getString(KEY_SAVED, "[]"));
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.getJSONObject(i);
                result.add(screen(item.getString("screenId"), item.optString("name", "TV")));
            }
        } catch (JSONException ignored) {
        }
        return result;
    }

    static synchronized void save(Context context, String screenId, String name) {
        List<CastDevice> devices = loadSaved(context);
        JSONArray array = new JSONArray();

        try {
            array.put(new JSONObject().put("screenId", screenId).put("name", name));
            for (CastDevice device : devices) {
                if (!device.screenId.equals(screenId)) {
                    array.put(new JSONObject().put("screenId", device.screenId).put("name", device.name));
                }
            }
        } catch (JSONException ignored) {
        }

        prefs(context).edit().putString(KEY_SAVED, array.toString()).apply();
    }

    static synchronized void forget(Context context, String screenId) {
        JSONArray array = new JSONArray();

        try {
            for (CastDevice device : loadSaved(context)) {
                if (!device.screenId.equals(screenId)) {
                    array.put(new JSONObject().put("screenId", device.screenId).put("name", device.name));
                }
            }
        } catch (JSONException ignored) {
        }

        prefs(context).edit().putString(KEY_SAVED, array.toString()).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
