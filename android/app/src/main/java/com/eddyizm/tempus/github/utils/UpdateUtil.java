package com.eddyizm.tempus.github.utils;

import com.eddyizm.tempus.BuildConfig;
import com.eddyizm.tempus.github.models.Assets;
import com.eddyizm.tempus.github.models.LatestRelease;

import java.util.ArrayList;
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
     * Compares the installed numeric version with a release tag such as {@code v1.0.11} or
     * {@code v1.0.11-beta.3}. Returns false when the versions are equal, the tag is older, or
     * either side cannot be parsed. Pre-release versions (beta/alpha/rc/pre) are ordered below
     * their stable counterparts, per SemVer.
     */
    public static boolean isNewerVersion(String localVersion, String remoteTag) {
        ParsedVersion local = parseVersion(localVersion, false);
        ParsedVersion remote = parseVersion(remoteTag, true);
        if (local == null || remote == null) return false;

        int length = Math.max(local.core.length, remote.core.length);
        for (int i = 0; i < length; i++) {
            int localPart = i < local.core.length ? local.core[i] : 0;
            int remotePart = i < remote.core.length ? remote.core[i] : 0;
            if (localPart < remotePart) return true;
            if (localPart > remotePart) return false;
        }

        // Core versions are equal: a pre-release is older than the stable release.
        boolean localPre = local.preRelease != null;
        boolean remotePre = remote.preRelease != null;
        if (localPre && !remotePre) return true;
        if (!localPre && remotePre) return false;
        if (!localPre && !remotePre) return false;

        // Both are pre-releases: compare pre-release identifiers.
        return comparePreRelease(local.preRelease, remote.preRelease) < 0;
    }

    private static int comparePreRelease(String a, String b) {
        String[] aParts = a.split("[.\\-]");
        String[] bParts = b.split("[.\\-]");
        int length = Math.max(aParts.length, bParts.length);
        for (int i = 0; i < length; i++) {
            if (i >= aParts.length) return -1;
            if (i >= bParts.length) return 1;
            String ap = aParts[i];
            String bp = bParts[i];
            boolean aNum = isNumeric(ap);
            boolean bNum = isNumeric(bp);
            if (aNum && bNum) {
                int ai = Integer.parseInt(ap);
                int bi = Integer.parseInt(bp);
                if (ai != bi) return Integer.compare(ai, bi);
            } else if (aNum != bNum) {
                // Numeric pre-release identifiers have lower precedence than alphanumeric.
                return aNum ? -1 : 1;
            } else {
                int cmp = ap.compareToIgnoreCase(bp);
                if (cmp != 0) return cmp;
            }
        }
        return 0;
    }

    private static boolean isNumeric(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) < '0' || s.charAt(i) > '9') return false;
        }
        return true;
    }

    private static class ParsedVersion {
        final int[] core;
        final String preRelease;

        ParsedVersion(int[] core, String preRelease) {
            this.core = core;
            this.preRelease = preRelease;
        }
    }

    private static ParsedVersion parseVersion(String version, boolean allowPrefix) {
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

        // Strip build metadata.
        int plus = text.indexOf('+');
        if (plus >= 0) text = text.substring(0, plus);

        String preRelease = null;
        int dash = text.indexOf('-');
        if (dash >= 0) {
            String suffix = text.substring(dash + 1).trim().toLowerCase(Locale.ROOT);
            if (!(suffix.startsWith("beta") || suffix.startsWith("alpha") || suffix.startsWith("rc") || suffix.startsWith("pre"))) {
                return null;
            }
            preRelease = suffix;
            text = text.substring(0, dash);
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
        return new ParsedVersion(numbers, preRelease);
    }
}