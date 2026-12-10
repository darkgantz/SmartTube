package com.liskovsoft.smartyoutubetv2.common.cast;

import android.content.Context;
import android.net.wifi.WifiManager;

import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.sharedutils.okhttp.OkHttpManager;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Finds TVs with a YouTube app on the local network (DIAL: SSDP search + a small HTTP API), and launches
 * YouTube on one of them with a pairing code, the way the YouTube app does from its cast button.
 */
class DialDiscovery {
    private static final String TAG = DialDiscovery.class.getSimpleName();
    private static final String SSDP_ADDRESS = "239.255.255.250";
    private static final int SSDP_PORT = 1900;
    private static final String DIAL_ST = "urn:dial-multiscreen-org:service:dial:1";
    private static final Pattern FRIENDLY_NAME = Pattern.compile("<friendlyName>([^<]*)</friendlyName>", Pattern.CASE_INSENSITIVE);
    private static final Pattern UDN = Pattern.compile("<UDN>([^<]*)</UDN>", Pattern.CASE_INSENSITIVE);

    interface Callback {
        /** Called on the search thread for each TV that runs a YouTube app */
        void onFound(CastDevice device);
    }

    private final Context mContext;
    private final OkHttpClient mClient;

    DialDiscovery(Context context) {
        mContext = context.getApplicationContext();
        mClient = OkHttpManager.instance().getClient().newBuilder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build();
    }

    /**
     * Blocking: searches for about {@code durationMs}.
     */
    void search(long durationMs, Callback callback) {
        WifiManager wifi = (WifiManager) mContext.getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock lock = wifi != null ? wifi.createMulticastLock(TAG) : null;
        Set<String> seen = new HashSet<>();

        try (MulticastSocket socket = new MulticastSocket()) {
            if (lock != null) {
                lock.setReferenceCounted(false);
                lock.acquire();
            }

            String search = "M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: " + SSDP_ADDRESS + ":" + SSDP_PORT + "\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "MX: 2\r\n" +
                    "ST: " + DIAL_ST + "\r\n" +
                    "\r\n";
            byte[] data = search.getBytes(StandardCharsets.UTF_8);
            InetAddress group = InetAddress.getByName(SSDP_ADDRESS);
            socket.setSoTimeout(500);

            long end = System.currentTimeMillis() + durationMs;
            long nextSend = 0;
            byte[] buffer = new byte[2048];

            while (System.currentTimeMillis() < end) {
                if (System.currentTimeMillis() >= nextSend) {
                    // UDP can be lost: ask a few times
                    socket.send(new DatagramPacket(data, data.length, group, SSDP_PORT));
                    nextSend = System.currentTimeMillis() + 1_500;
                }

                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(packet);
                } catch (SocketTimeoutException e) {
                    continue;
                }

                String response = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8);
                String location = getHeader(response, "LOCATION");

                if (location != null && seen.add(location)) {
                    CastDevice device = describe(location);
                    if (device != null) {
                        callback.onFound(device);
                    }
                }
            }
        } catch (IOException e) {
            Log.e(TAG, "Search failed: %s", e.getMessage());
        } finally {
            if (lock != null && lock.isHeld()) {
                lock.release();
            }
        }
    }

    /**
     * Reads the device description and checks it has a YouTube app.
     */
    private CastDevice describe(String location) {
        try (Response response = mClient.newCall(new Request.Builder().url(location).build()).execute()) {
            String appUrl = response.header("Application-URL");
            String xml = response.body() != null ? response.body().string() : "";

            if (!response.isSuccessful() || appUrl == null) {
                return null;
            }

            if (!appUrl.endsWith("/")) {
                appUrl += "/";
            }

            String youTubeUrl = appUrl + "YouTube";

            try (Response app = mClient.newCall(new Request.Builder().url(youTubeUrl).build()).execute()) {
                if (!app.isSuccessful()) {
                    return null; // no YouTube app on this device
                }
            }

            String name = find(FRIENDLY_NAME, xml);
            String udn = find(UDN, xml);
            return CastDevice.dial(udn != null ? udn : location, name != null ? unescape(name) : "TV", youTubeUrl);
        } catch (Exception e) {
            Log.d(TAG, "Not a DIAL device %s: %s", location, e.getMessage());
            return null;
        }
    }

    /**
     * Blocking. Opens YouTube on the TV and waits until it is ready for a remote.
     *
     * @return {screenId, loungeToken, name}
     */
    String[] launch(CastDevice device) throws IOException {
        String pairingCode = UUID.randomUUID().toString();
        String body = "pairingCode=" + pairingCode + "&theme=cl&dialLaunch=watch";

        Request request = new Request.Builder()
                .url(device.dialAppUrl)
                .post(RequestBody.create(MediaType.parse("text/plain; charset=utf-8"), body))
                .build();

        try (Response response = mClient.newCall(request).execute()) {
            if (response.code() >= 400) {
                throw new IOException("The TV refused to open YouTube (HTTP " + response.code() + ")");
            }
        }

        // The TV registers our code with YouTube once its app is up
        for (int i = 0; i < 20; i++) {
            try {
                Thread.sleep(1_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted");
            }

            String[] screen = LoungeSession.getScreen(pairingCode);
            if (screen != null) {
                return screen;
            }
        }

        throw new IOException("The TV didn't answer");
    }

    private static String getHeader(String message, String name) {
        for (String line : message.split("\r\n")) {
            int colon = line.indexOf(':');
            if (colon > 0 && line.substring(0, colon).trim().toUpperCase(Locale.ROOT).equals(name)) {
                return line.substring(colon + 1).trim();
            }
        }
        return null;
    }

    private static String find(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1).trim() : null;
    }

    private static String unescape(String value) {
        return value.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
    }
}
