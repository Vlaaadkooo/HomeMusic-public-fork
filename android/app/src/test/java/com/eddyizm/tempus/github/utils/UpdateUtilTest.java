package com.eddyizm.tempus.github.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.eddyizm.tempus.BuildConfig;
import com.eddyizm.tempus.github.models.Assets;
import com.eddyizm.tempus.github.models.LatestRelease;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class UpdateUtilTest {

    private static LatestRelease release(String tagName) {
        LatestRelease release = new LatestRelease();
        release.setTagName(tagName);
        return release;
    }

    @Test
    public void equalVersionsDoNotOfferAnUpdate() {
        assertFalse(UpdateUtil.isNewerVersion("1.0.11", "v1.0.11"));
        assertFalse(UpdateUtil.isNewerVersion("1.0.11", "1.0.11"));
        assertFalse(UpdateUtil.isNewerVersion("1.0.11", "v1.0.11.0"));
    }

    @Test
    public void newerRemoteTagsOfferAnUpdate() {
        assertTrue(UpdateUtil.isNewerVersion("1.0.11", "v1.0.12"));
        assertTrue(UpdateUtil.isNewerVersion("1.0.11", "v1.1.0"));
        assertTrue(UpdateUtil.isNewerVersion("1.0.9", "v1.0.11"));
        assertTrue(UpdateUtil.isNewerVersion("1.0", "v1.0.1"));
    }

    @Test
    public void olderRemoteTagsDoNotOfferAnUpdate() {
        assertFalse(UpdateUtil.isNewerVersion("1.0.11", "v1.0.10"));
        assertFalse(UpdateUtil.isNewerVersion("1.0.11", "v1.0.9"));
        assertFalse(UpdateUtil.isNewerVersion("1.0.11", "v0.9.99"));
        assertFalse(UpdateUtil.isNewerVersion("1.0", "v1.0.0"));
    }

    @Test
    public void unifiedTagsWithOrWithoutPrefixAreCompared() {
        assertTrue(UpdateUtil.isNewerVersion("1.0.11", "1.0.12"));
        assertTrue(UpdateUtil.isNewerVersion("1.0.11", "v1.0.12"));
        assertTrue(UpdateUtil.isNewerVersion("1.0.11", "V1.0.12"));
        assertTrue(UpdateUtil.isNewerVersion("1.0.11", "release-1.0.12"));
        assertTrue(UpdateUtil.isNewerVersion("1.0.11", "  v1.0.12  "));
        assertFalse(UpdateUtil.isNewerVersion("1.0.11", "1.0.11"));
        assertFalse(UpdateUtil.isNewerVersion("1.0.11", "release-1.0.11"));
    }

    @Test
    public void invalidVersionsReturnFalse() {
        assertFalse(UpdateUtil.isNewerVersion("1.0.11", null));
        assertFalse(UpdateUtil.isNewerVersion("1.0.11", ""));
        assertFalse(UpdateUtil.isNewerVersion("1.0.11", "v"));
        assertFalse(UpdateUtil.isNewerVersion("1.0.11", "v1..12"));
        assertFalse(UpdateUtil.isNewerVersion("1.0.11", "v1.0.x"));
        assertFalse(UpdateUtil.isNewerVersion("1.0.11", "v1.0.12-fork"));
        assertFalse(UpdateUtil.isNewerVersion("1.0.11", "v99999999999999999999.0.0"));
        assertFalse(UpdateUtil.isNewerVersion(null, "v1.0.12"));
        assertFalse(UpdateUtil.isNewerVersion("1.0.11-fork", "v1.0.12"));
    }

    @Test
    public void dialogCheckUsesInstalledVersionAndValidTag() {
        assertFalse(UpdateUtil.showUpdateDialog(null));
        assertFalse(UpdateUtil.showUpdateDialog(release(null)));
        assertFalse(UpdateUtil.showUpdateDialog(release("v" + BuildConfig.VERSION_NAME)));
        assertFalse(UpdateUtil.showUpdateDialog(release("v1.0.12-fork")));
        assertTrue(UpdateUtil.showUpdateDialog(release("v99.0.0")));
    }

    private static Assets asset(String name) {
        Assets asset = new Assets();
        asset.setName(name);
        asset.setBrowserDownloadUrl("https://example.com/" + name);
        return asset;
    }

    @Test
    public void selectApkAssetPrefersHomeMusicApk() {
        LatestRelease release = new LatestRelease();
        release.setAssets(new ArrayList<>(Arrays.asList(
                asset("app-release.apk"),
                asset("notes.txt"),
                asset("app-homemusic-release-1.0.11.apk"))));
        assertEquals("app-homemusic-release-1.0.11.apk",
                UpdateUtil.selectApkAsset(release).getName());
    }

    @Test
    public void selectApkAssetFallsBackToFirstApk() {
        LatestRelease release = new LatestRelease();
        release.setAssets(new ArrayList<>(Arrays.asList(
                asset("notes.txt"),
                asset("app-release.apk"),
                asset("other.apk"))));
        assertEquals("app-release.apk", UpdateUtil.selectApkAsset(release).getName());
    }

    @Test
    public void selectApkAssetMatchesNameHintsCaseInsensitively() {
        List<Assets> assets = Arrays.asList(
                asset("other.apk"),
                asset("App-HomeMusic-Release-1.0.12.APK"));
        assertEquals("App-HomeMusic-Release-1.0.12.APK", UpdateUtil.selectApkAsset(assets).getName());
    }

    @Test
    public void selectApkAssetIgnoresNonApkNamesWithHomeMusicHint() {
        List<Assets> assets = Arrays.asList(
                asset("homemusic.apk.sha256"),
                asset("homemusic.zip"),
                asset("app-release.apk"));
        assertEquals("app-release.apk", UpdateUtil.selectApkAsset(assets).getName());
    }

    @Test
    public void selectApkAssetReturnsNullWhenNoApk() {
        assertNull(UpdateUtil.selectApkAsset((LatestRelease) null));
        assertNull(UpdateUtil.selectApkAsset((List<Assets>) null));
        assertNull(UpdateUtil.selectApkAsset(Collections.<Assets>emptyList()));
        assertNull(UpdateUtil.selectApkAsset(Arrays.asList(null, asset(null), asset("notes.txt"))));
        LatestRelease release = new LatestRelease();
        release.setAssets(new ArrayList<>(Arrays.asList(asset("notes.txt"))));
        assertNull(UpdateUtil.selectApkAsset(release));
    }

    @Test
    public void preReleaseVersionsAreOrderedBelowStable() {
        assertTrue(UpdateUtil.isNewerVersion("1.0.31-beta.3", "v1.0.31"));
        assertTrue(UpdateUtil.isNewerVersion("1.0.31-beta.3", "v1.0.31-beta.4"));
        assertTrue(UpdateUtil.isNewerVersion("1.0.31-alpha", "v1.0.31-beta.1"));
        assertFalse(UpdateUtil.isNewerVersion("1.0.31", "v1.0.31-beta.3"));
        assertFalse(UpdateUtil.isNewerVersion("1.0.31-beta.3", "v1.0.31-beta.3"));
        assertFalse(UpdateUtil.isNewerVersion("1.0.31-beta.3", "v1.0.31-beta.2"));
    }

    @Test
    public void preReleaseComparisonHandlesVPrefixAndBuildMetadata() {
        assertTrue(UpdateUtil.isNewerVersion("1.0.31-beta.3", "V1.0.31+build.5"));
        assertTrue(UpdateUtil.isNewerVersion("1.0.31-beta.3+exp", "v1.0.31"));
        assertFalse(UpdateUtil.isNewerVersion("1.0.31+build.1", "v1.0.31+build.2"));
    }

}
