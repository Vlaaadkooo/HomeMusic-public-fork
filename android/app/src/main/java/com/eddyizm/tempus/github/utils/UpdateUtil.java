package com.eddyizm.tempus.github.utils;

import com.eddyizm.tempus.BuildConfig;
import com.eddyizm.tempus.github.models.Assets;
import com.eddyizm.tempus.github.models.LatestRelease;

import java.util.List;
import java.util.Locale;

public class UpdateUtil {

    /**
     * Picks the HomeMusic APK from a release: prefers a {@code .apk} asset whose name contains
     * {@code homemusic}, falling back to the first {@code .apk} asset.
     */
    public static Assets selectApkAsset(LatestRelease release) {
        if (release == null) return null;
        return selectApkAsset(release.getAssets());
    }

    public static Assets selectApkAsset(List<Assets> assets) {
        if (assets == null) return null;
        Assets firstApk = null;
        for (Assets asset : assets) {
            if (asset == null || asset.getName() == null) continue;
            String lowerName = asset.getName().toLowerCase(Locale.ROOT);
            if (!lowerName.endsWith(".apk")) continue;
            if (lowerName.contains("homemusic")) return asset;
            if (firstApk == null) firstApk = asset;
        }
        return firstApk;
    }

    public static boolean showUpdateDialog(LatestRelease release) {
        if (release == null || release.getTagName() == null) return false;
        return isNewerVersion(BuildConfig.VERSION_NAME, release.getTagName());
    }

    /**
     * Compares the installed numeric version with a release tag such as {@code v1.0.11}.
     * Returns false when the versions are equal, the tag is older, or either side cannot be parsed.
     */
    public static boolean isNewerVersion(String localVersion, String remoteTag) {
        int[] local = parseVersion(localVersion, false);
        int[] remote = parseVersion(remoteTag, true);
        if (local == null || remote == null) return false;

        int length = Math.max(local.length, remote.length);
        for (int i = 0; i < length; i++) {
            int localPart = i < local.length ? local[i] : 0;
            int remotePart = i < remote.length ? remote[i] : 0;
            if (localPart < remotePart) return true;
            if (localPart > remotePart) return false;
        }
        return false;
    }

    private static int[] parseVersion(String version, boolean allowPrefix) {
        if (version == null) return null;
        String text = version.trim();
        if (allowPrefix) {
            int start = 0;
            while (start < text.length() && (text.charAt(start) < '0' || text.charAt(start) > '9')) {
                start++;
            }
            text = text.substring(start);
        }
        if (text.isEmpty()) return null;

        int dash = text.indexOf('-');
        if (dash >= 0) {
            String suffix = text.substring(dash + 1).toLowerCase(java.util.Locale.ROOT);
            if (suffix.startsWith("beta") || suffix.startsWith("alpha") || suffix.startsWith("rc") || suffix.startsWith("pre")) {
                text = text.substring(0, dash);
            }
        }
        int space = text.indexOf(' ');
        if (space >= 0) text = text.substring(0, space);
        if (text.isEmpty()) return null;

        String[] parts = text.split("\\.", -1);
        int[] numbers = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.isEmpty()) return null;
            for (int j = 0; j < part.length(); j++) {
                char c = part.charAt(j);
                if (c < '0' || c > '9') return null;
            }
            try {
                numbers[i] = Integer.parseInt(part);
            } catch (NumberFormatException exception) {
                return null;
            }
        }
        return numbers;
    }
}
