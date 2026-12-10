package com.liskovsoft.smartyoutubetv2.common.cast;

import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.sharedutils.okhttp.OkHttpManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * The phone's side of a YouTube "Lounge" session (the protocol YouTube apps use to cast to TVs):
 * binds to a TV screen as a remote control, sends commands (play a video, pause, seek...) and
 * long-polls the TV's state. Works with the official YouTube TV apps and with SmartTube/DarkGantzTube on a TV.
 */
class LoungeSession {
    private static final String TAG = LoungeSession.class.getSimpleName();
    private static final String API = "https://www.youtube.com/api/lounge";
    private static final String BIND_URL = API + "/bc/bind";

    interface Listener {
        /** Called on the poll thread */
        void onEvent(String type, JSONObject args);

        /** The session ended (TV gone, token revoked...). Called on the poll thread */
        void onClosed(String reason);
    }

    /** Thrown when the lounge token is no longer valid: get a new one */
    static class TokenExpiredException extends IOException {
        TokenExpiredException() {
            super("Lounge token expired");
        }
    }

    private final OkHttpClient mClient;
    private final OkHttpClient mPollClient;
    private final String mDeviceId;
    private final String mDeviceName;
    private final Listener mListener;
    private volatile String mLoungeToken;
    private String mSid;
    private String mGsessionId;
    private int mRid = 1;
    private int mOfs;
    private volatile long mLastEventId;
    private volatile boolean mClosed;
    private Thread mPollThread;

    LoungeSession(String deviceId, String deviceName, String loungeToken, Listener listener) {
        mClient = OkHttpManager.instance().getClient().newBuilder()
                .readTimeout(20, TimeUnit.SECONDS)
                .build();
        // Long poll: the server holds the response open and streams events. A plain client: the shared one has
        // a logging interceptor that reads the whole body first, which would block until the server ends it.
        mPollClient = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.MINUTES)
                .build();
        mDeviceId = deviceId;
        mDeviceName = deviceName;
        mLoungeToken = loungeToken;
        mListener = listener;
    }

    // ---------------- Pairing (static helpers) ----------------

    /**
     * The screen behind a pairing code: the code a TV shows in "Link with TV code", or the one we sent it over DIAL.
     *
     * @return {screenId, loungeToken, name} or null if the code is unknown (yet)
     */
    static String[] getScreen(String pairingCode) throws IOException {
        FormBody body = new FormBody.Builder().add("pairing_code", pairingCode).build();
        Request request = new Request.Builder().url(API + "/pairing/get_screen").post(body).build();

        try (Response response = OkHttpManager.instance().getClient().newCall(request).execute()) {
            if (response.code() == 404) {
                return null;
            }
            String text = readBody(response);
            if (!response.isSuccessful()) {
                throw new IOException("get_screen: HTTP " + response.code());
            }
            JSONObject screen = new JSONObject(text).getJSONObject("screen");
            return new String[] {screen.getString("screenId"), screen.getString("loungeToken"), screen.optString("name", null)};
        } catch (JSONException e) {
            throw new IOException("get_screen: " + e.getMessage(), e);
        }
    }

    /**
     * A fresh lounge token for a screen paired before.
     */
    static String getLoungeToken(String screenId) throws IOException {
        FormBody body = new FormBody.Builder().add("screen_ids", screenId).build();
        Request request = new Request.Builder().url(API + "/pairing/get_lounge_token_batch").post(body).build();

        try (Response response = OkHttpManager.instance().getClient().newCall(request).execute()) {
            String text = readBody(response);
            if (!response.isSuccessful()) {
                throw new IOException("get_lounge_token_batch: HTTP " + response.code());
            }
            JSONArray screens = new JSONObject(text).getJSONArray("screens");
            if (screens.length() == 0 || screens.getJSONObject(0).optString("loungeToken", "").isEmpty()) {
                throw new IOException("The TV is no longer linked");
            }
            return screens.getJSONObject(0).getString("loungeToken");
        } catch (JSONException e) {
            throw new IOException("get_lounge_token_batch: " + e.getMessage(), e);
        }
    }

    // ---------------- Session ----------------

    /**
     * Blocking. Binds to the screen and starts listening to its state.
     */
    void connect() throws IOException {
        FormBody body = new FormBody.Builder()
                .add("app", "android-phone")
                .add("mdx-version", "3")
                .add("name", mDeviceName)
                .add("id", mDeviceId)
                .add("device", "REMOTE_CONTROL")
                .add("capabilities", "que,dsdtr,atp")
                .add("method", "setPlaylist")
                .add("magnaKey", "cloudPairedDevice")
                .add("ui", "false")
                .add("theme", "cl")
                .add("loungeIdToken", mLoungeToken)
                .build();

        HttpUrl url = HttpUrl.parse(BIND_URL).newBuilder()
                .addQueryParameter("RID", String.valueOf(mRid++))
                .addQueryParameter("VER", "8")
                .addQueryParameter("CVER", "1")
                .addQueryParameter("auth_failure_option", "send_error")
                .build();

        try (Response response = mClient.newCall(new Request.Builder().url(url).post(body).build()).execute()) {
            checkStatus(response);
            parseChunks(new InputStreamReader(response.body().byteStream(), StandardCharsets.UTF_8));
        }

        if (mSid == null || mGsessionId == null) {
            throw new IOException("The TV didn't accept the connection");
        }

        mPollThread = new Thread(this::pollLoop, "LoungePoll");
        mPollThread.setDaemon(true);
        mPollThread.start();
    }

    /**
     * Blocking. Sends one command, e.g. "setPlaylist" with {videoId: ...}.
     */
    synchronized void send(String command, Map<String, String> params) throws IOException {
        if (mClosed) {
            throw new IOException("Not connected");
        }

        FormBody.Builder body = new FormBody.Builder()
                .add("count", "1")
                .add("ofs", String.valueOf(mOfs))
                .add("req0__sc", command);

        if (params != null) {
            for (Map.Entry<String, String> param : params.entrySet()) {
                if (param.getValue() != null) {
                    body.add("req0_" + param.getKey(), param.getValue());
                }
            }
        }

        HttpUrl url = sessionUrl()
                .addQueryParameter("RID", String.valueOf(mRid++))
                .build();

        try (Response response = mClient.newCall(new Request.Builder().url(url).post(body.build()).build()).execute()) {
            checkStatus(response);
        }

        mOfs++;
    }

    void close() {
        if (mClosed) {
            return;
        }

        mClosed = true;

        if (mPollThread != null) {
            mPollThread.interrupt();
        }

        // Tell the TV we left (best effort, off the caller's thread)
        Thread thread = new Thread(() -> {
            try {
                HttpUrl url = sessionUrl()
                        .addQueryParameter("RID", String.valueOf(mRid++))
                        .addQueryParameter("TYPE", "terminate")
                        .build();
                mClient.newCall(new Request.Builder().url(url).post(new FormBody.Builder().build()).build()).execute().close();
            } catch (Exception ignored) {
            }
        }, "LoungeClose");
        thread.setDaemon(true);
        thread.start();
    }

    boolean isClosed() {
        return mClosed;
    }

    private HttpUrl.Builder sessionUrl() {
        return HttpUrl.parse(BIND_URL).newBuilder()
                .addQueryParameter("name", mDeviceName)
                .addQueryParameter("loungeIdToken", mLoungeToken)
                .addQueryParameter("SID", mSid)
                .addQueryParameter("gsessionid", mGsessionId)
                .addQueryParameter("device", "REMOTE_CONTROL")
                .addQueryParameter("app", "android-phone")
                .addQueryParameter("VER", "8")
                .addQueryParameter("v", "2")
                .addQueryParameter("AID", String.valueOf(mLastEventId));
    }

    private void pollLoop() {
        int failures = 0;

        while (!mClosed) {
            HttpUrl url = sessionUrl()
                    .addQueryParameter("RID", "rpc")
                    .addQueryParameter("CI", "0")
                    .addQueryParameter("TYPE", "xmlhttp")
                    .build();

            try (Response response = mPollClient.newCall(new Request.Builder().url(url).get().build()).execute()) {
                checkStatus(response);
                parseChunks(new InputStreamReader(response.body().byteStream(), StandardCharsets.UTF_8));
                failures = 0;
            } catch (TokenExpiredException e) {
                finish("token");
                return;
            } catch (IOException e) {
                if (mClosed) {
                    return;
                }

                if (e.getMessage() != null && e.getMessage().startsWith("HTTP 4")) {
                    finish(e.getMessage()); // unknown session: the TV closed it
                    return;
                }

                // Network blip: retry a few times
                if (++failures > 5) {
                    finish(e.getMessage());
                    return;
                }

                Log.d(TAG, "Poll failed (%s), retrying", e.getMessage());
                try {
                    Thread.sleep(1_000L * failures);
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    private void finish(String reason) {
        if (!mClosed) {
            mClosed = true;
            Log.d(TAG, "Session closed: %s", reason);
            mListener.onClosed(reason);
        }
    }

    private static void checkStatus(Response response) throws IOException {
        if (response.code() == 401) {
            throw new TokenExpiredException();
        }
        if (!response.isSuccessful()) {
            throw new IOException("HTTP " + response.code());
        }
    }

    /**
     * The body is a series of chunks: "&lt;length&gt;\n&lt;json array of [eventId, [type, args...]]&gt;".
     * Length counts UTF-16 characters, as in JavaScript.
     */
    private void parseChunks(Reader reader) throws IOException {
        while (!mClosed || mSid == null) {
            StringBuilder lengthText = new StringBuilder();
            int c;

            while ((c = reader.read()) != -1 && c != '\n') {
                if (Character.isDigit(c)) {
                    lengthText.append((char) c);
                }
            }

            if (c == -1) {
                return; // end of response
            }

            if (lengthText.length() == 0) {
                continue;
            }

            int length = Integer.parseInt(lengthText.toString());
            char[] chunk = new char[length];
            int read = 0;

            while (read < length) {
                int count = reader.read(chunk, read, length - read);
                if (count < 0) {
                    return;
                }
                read += count;
            }

            handleChunk(new String(chunk, 0, read));
        }
    }

    private void handleChunk(String chunk) {
        try {
            JSONArray events = new JSONArray(chunk.trim());

            for (int i = 0; i < events.length(); i++) {
                JSONArray event = events.getJSONArray(i);
                mLastEventId = Math.max(mLastEventId, event.getLong(0));
                JSONArray payload = event.getJSONArray(1);
                String type = payload.getString(0);

                switch (type) {
                    case "c":
                        mSid = payload.getString(1);
                        break;
                    case "S":
                        mGsessionId = payload.getString(1);
                        break;
                    case "noop":
                        break;
                    default:
                        JSONObject args = payload.length() > 1 ? payload.optJSONObject(1) : null;
                        mListener.onEvent(type, args != null ? args : new JSONObject());
                }
            }
        } catch (JSONException e) {
            Log.e(TAG, "Bad lounge chunk: %s", e.getMessage());
        }
    }

    private static String readBody(Response response) throws IOException {
        ResponseBody body = response.body();
        return body != null ? body.string() : "";
    }

    static Map<String, String> params(String... keyValues) {
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            result.put(keyValues[i], keyValues[i + 1]);
        }
        return result;
    }
}
