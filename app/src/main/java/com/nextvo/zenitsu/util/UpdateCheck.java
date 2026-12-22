package com.nextvo.zenitsu.util;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Asks GitHub which release of this repository is the newest usable one.
 *
 * The app is published as a public GitHub release, so the release list — not a
 * home-grown update server — is the source of truth. Releases whose tag does not
 * parse as a version (the CI {@code zenitsu-debug} build, for example) are skipped
 * rather than treated as newer than everything: a tag that says nothing must never
 * win a comparison against a version the owner is running.
 *
 * A null result means "nothing newer is published" and is the only non-throwing
 * outcome: a transport failure is thrown so the caller can say it could not check,
 * rather than claim the owner is up to date when the truth is simply unknown. An
 * update check is advisory — it never interrupts a call and never blocks anything.
 */
public final class UpdateCheck {
    private static final String RELEASES_API =
            "https://api.github.com/repos/AKIRA14-sys/zenitsu-android-/releases?per_page=10";
    private static final String RELEASES_PAGE =
            "https://github.com/AKIRA14-sys/zenitsu-android-/releases";

    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build();

    private UpdateCheck() {}

    /** A published release that is ahead of the installed build. */
    public static final class Available {
        public final String version;
        public final String url;
        public final String notes;

        Available(String version, String url, String notes) {
            this.version = version;
            this.url = url;
            this.notes = notes;
        }
    }

    /** Returns the newest published release that is newer than {@code currentVersion}, or null. */
    /** Returns the newest published release that is newer than {@code currentVersion}, or null. */
    public static Available check(String currentVersion) throws Exception {
        Request request = new Request.Builder()
                .url(RELEASES_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "ZenitsuAndroid/" + currentVersion)
                .get()
                .build();

        Response response = CLIENT.newCall(request).execute();
        try {
            // A non-2xx is "we could not find out", not "there is nothing newer" — the
            // difference is whether the caller may tell the owner they are current.
            if (!response.isSuccessful()) {
                throw new java.io.IOException("GitHub answered " + response.code());
            }
            ResponseBody body = response.body();
            if (body == null) return null;
            JSONArray releases = new JSONArray(body.string());

            Available best = null;
            for (int i = 0; i < releases.length(); i++) {
                JSONObject release = releases.optJSONObject(i);
                if (release == null) continue;
                if (release.optBoolean("draft", false)) continue;
                if (release.optBoolean("prerelease", false)) continue;

                String tag = release.optString("tag_name", "").trim();
                String version = stripPrefix(tag);
                if (version.isEmpty() || !isNumericVersion(version)) continue;
                if (!isNewer(version, currentVersion)) continue;
                if (best != null && !isNewer(version, best.version)) continue;

                String url = release.optString("html_url", "").trim();
                best = new Available(
                        version,
                        url.isEmpty() ? RELEASES_PAGE : url,
                        release.optString("body", "").trim());
            }
            return best;
        } finally {
            response.close();
        }
    }

    private static String stripPrefix(String tag) {
        if (tag.isEmpty()) return tag;
        if (tag.charAt(0) == 'v' || tag.charAt(0) == 'V') return tag.substring(1);
        return tag;
    }

    /** True when the whole string is dotted decimal — nothing else may enter a comparison. */
    static boolean isNumericVersion(String version) {
        if (version.isEmpty()) return false;
        String[] parts = version.split("\\.", -1);
        for (String part : parts) {
            if (part.isEmpty()) return false;
            for (int i = 0; i < part.length(); i++) {
                if (!Character.isDigit(part.charAt(i))) return false;
            }
        }
        return true;
    }

    /**
     * True when {@code candidate} is strictly ahead of {@code current}. Missing trailing
     * segments count as zero, so 1.1 is newer than 1.0.9 and 1.0 is not newer than 1.0.
     */
    static boolean isNewer(String candidate, String current) {
        String[] left = candidate.split("\\.");
        String[] right = current.split("\\.");
        int length = Math.max(left.length, right.length);
        for (int i = 0; i < length; i++) {
            int a = segment(left, i);
            int b = segment(right, i);
            if (a != b) return a > b;
        }
        return false;
    }

    private static int segment(String[] parts, int index) {
        if (index >= parts.length) return 0;
        try {
            return Integer.parseInt(parts[index]);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
