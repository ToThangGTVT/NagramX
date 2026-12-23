package tw.nekomimi.nekogram.helpers.remote;

import android.os.Build;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;

import java.io.File;

import okhttp3.Request;
import okhttp3.Response;
import tw.nekomimi.nekogram.utils.HttpClient;
import xyz.nextalone.nagram.NaConfig;

/**
 * Looks for new versions in the GitHub Releases that release.yml publishes for every v* tag.
 * The update has no Telegram document, only the url of the APK for this device.
 */
public class UpdateHelper {

    public static final int UPDATE_OFF = 0;
    public static final int UPDATE_CHANNEL_RELEASE = 1;
    public static final int UPDATE_CHANNEL_BETA = 2;

    private static final String RELEASES_URL = "https://api.github.com/repos/ToThangGTVT/NagramX/releases?per_page=20";

    public static UpdateHelper getInstance() {
        return InstanceHolder.instance;
    }

    public static void cleanAppUpdate() {
        if (SharedConfig.pendingAppUpdate != null && SharedConfig.pendingAppUpdate.document != null) {
            File path = FileLoader.getInstance(UserConfig.selectedAccount).getPathToAttach(SharedConfig.pendingAppUpdate.document, true);
            if (path != null && path.exists()) {
                Utilities.globalQueue.postRunnable(() -> {
                    try {
                        if (!path.delete()) path.deleteOnExit();
                    } catch (Exception ignored) {
                    }
                });
            }
        }
        SharedConfig.pendingAppUpdate = null;
        SharedConfig.saveConfig();
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.appUpdateAvailable);
    }

    public void checkNewVersionAvailable(BaseRemoteHelper.Delegate delegate) {
        checkNewVersionAvailable(delegate, false);
    }

    /** @param updateAlways offer the newest release even if it is not newer than this build */
    public void checkNewVersionAvailable(BaseRemoteHelper.Delegate delegate, boolean updateAlways) {
        // a thread of its own: the request may take up to 30 seconds
        new Thread(() -> {
            TLRPC.TL_help_appUpdate update = null;
            String error = null;
            try {
                update = findUpdate(updateAlways);
            } catch (Exception e) {
                FileLog.e(e);
                error = TextUtils.isEmpty(e.getMessage()) ? e.getClass().getSimpleName() : e.getMessage();
            }
            delegate.onTLResponse(update, error);
        }, "UpdateHelper").start();
    }

    private static TLRPC.TL_help_appUpdate findUpdate(boolean updateAlways) throws Exception {
        final Request request = new Request.Builder()
                .url(RELEASES_URL)
                .header("Accept", "application/vnd.github+json")
                .build();
        final JSONArray releases;
        try (Response response = HttpClient.INSTANCE.getInstance().newCall(request).execute()) {
            if (!response.isSuccessful()) {
                throw new Exception("GitHub: HTTP " + response.code());
            }
            releases = new JSONArray(response.body().string());
        }

        final boolean beta = NaConfig.INSTANCE.getAutoUpdateChannel().Int() == UPDATE_CHANNEL_BETA;
        JSONObject newest = null, newestApk = null;
        int[] newestVersion = null;
        for (int i = 0; i < releases.length(); i++) {
            final JSONObject release = releases.getJSONObject(i);
            if (release.optBoolean("draft") || release.optBoolean("prerelease") && !beta) {
                continue;
            }
            final int[] version = parseVersion(release.optString("tag_name"));
            if (version == null || newestVersion != null && compareVersions(version, newestVersion) <= 0) {
                continue;
            }
            final JSONObject apk = findApk(release.optJSONArray("assets"));
            if (apk == null) {
                continue; // published without APKs, or they are still being uploaded
            }
            newest = release;
            newestApk = apk;
            newestVersion = version;
        }
        if (newest == null) {
            return null;
        }
        final int[] currentVersion = parseVersion(TextUtils.isEmpty(BuildConfig.RELEASE_TAG) ? BuildConfig.OFFICIAL_VERSION : BuildConfig.RELEASE_TAG);
        if (!updateAlways && currentVersion != null && compareVersions(newestVersion, currentVersion) <= 0) {
            return null;
        }

        final TLRPC.TL_help_appUpdate update = new TLRPC.TL_help_appUpdate();
        update.version = stripPrefix(newest.getString("tag_name"));
        update.text = newest.isNull("body") ? "" : newest.optString("body").trim();
        update.url = newestApk.getString("browser_download_url");
        update.flags |= 4;
        return update;
    }

    /** The APK of this device's ABI, or the universal one. */
    private static JSONObject findApk(JSONArray assets) {
        if (assets == null) {
            return null;
        }
        for (String abi : Build.SUPPORTED_ABIS) {
            final JSONObject apk = findAsset(assets, "-" + abi + ".apk");
            if (apk != null) {
                return apk;
            }
        }
        return findAsset(assets, "-universal.apk");
    }

    private static JSONObject findAsset(JSONArray assets, String suffix) {
        for (int i = 0; i < assets.length(); i++) {
            final JSONObject asset = assets.optJSONObject(i);
            if (asset != null && asset.optString("name").endsWith(suffix) && "uploaded".equals(asset.optString("state"))) {
                return asset;
            }
        }
        return null;
    }

    private static String stripPrefix(String tag) {
        return tag.startsWith("v") ? tag.substring(1) : tag;
    }

    /** "v13.4.6" or "13.4.6.1" (anything after a '-' is ignored); null when it is not a version, such as old "1261" tags. */
    private static int[] parseVersion(String tag) {
        if (tag == null) {
            return null;
        }
        final String[] parts = stripPrefix(tag).split("-", 2)[0].split("\\.");
        if (parts.length < 2) {
            return null;
        }
        final int[] version = new int[parts.length];
        try {
            for (int i = 0; i < parts.length; i++) {
                version[i] = Integer.parseInt(parts[i]);
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return version;
    }

    private static int compareVersions(int[] a, int[] b) {
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            final int result = Integer.compare(i < a.length ? a[i] : 0, i < b.length ? b[i] : 0);
            if (result != 0) {
                return result;
            }
        }
        return 0;
    }

    private static final class InstanceHolder {
        private static final UpdateHelper instance = new UpdateHelper();
    }
}
