package com.eddyizm.tempus.util;

import com.eddyizm.tempus.subsonic.models.Line;

import java.util.List;

/**
 * Pure helpers for synced-lyrics UI: active line index, word-fill weights and scroll target.
 * Kept free of Android views so it can be unit-tested on the JVM.
 */
public final class LyricsTimeline {
    private LyricsTimeline() {
    }

    /** Index of the line playing at positionMs: last line whose start <= positionMs; -1 before the first. */
    public static int activeLineIndex(List<Line> lines, long positionMs) {
        if (lines == null || lines.isEmpty()) return -1;
        int idx = -1;
        for (int i = 0; i < lines.size(); i++) {
            Integer start = lines.get(i).getStart();
            if (start != null && start <= positionMs) {
                idx = i;
            } else {
                break;
            }
        }
        return idx;
    }

    /** Cumulative sweep weights for a line (see Player Skins sweep_weights). */
    public static double[] sweepWeights(String text) {
        if (text == null) text = "";
        double[] cum = new double[text.length() + 1];
        cum[0] = 0.0;
        boolean prevSpace = true;
        String vowels = "aeiouyAEIOUYаеёиоуыэюяАЕЁИОУЫЭЮЯіїєІЇЄáéíóúàèìòùäöüâêîôûÁÉÍÓÚÀÈÌÒÙÄÖÜÂÊÎÔÛ";
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            double w;
            if (Character.isWhitespace(ch)) w = 0.0;
            else if (vowels.indexOf(ch) >= 0) w = 1.6;
            else if (Character.isLetterOrDigit(ch)) w = 0.55;
            else w = 0.2;
            if (w > 0 && prevSpace) w += 0.6;
            prevSpace = Character.isWhitespace(ch);
            cum[i + 1] = cum[i] + w;
        }
        return cum;
    }

    /** Characters fully lit and fractional progress of the next one for line progress p in [0,1]. */
    public static double[] sweepAt(double[] cum, double p) {
        if (cum == null || cum.length == 0) return new double[]{0, 0.0};
        double total = cum[cum.length - 1];
        if (total <= 0 || p <= 0) return new double[]{0, 0.0};
        if (p >= 1) return new double[]{cum.length - 1, 0.0};
        double target = p * total;
        int k = 0;
        while (k + 1 < cum.length && cum[k + 1] <= target) k++;
        if (k > cum.length - 2) k = cum.length - 2;
        if (k < 0) k = 0;
        double w = cum[k + 1] - cum[k];
        double frac = (w > 0) ? (target - cum[k]) / w : 0.0;
        if (frac < 0) frac = 0;
        if (frac > 1) frac = 1;
        return new double[]{k, frac};
    }

    /** Scroll position so the active line center sits at fraction (0..1) of the viewport height. */
    public static int scrollTarget(int lineTop, int lineBottom, int scrollViewHeight, double fraction) {
        int center = (lineTop + lineBottom) / 2;
        int target = center - (int) (scrollViewHeight * fraction);
        return Math.max(target, 0);
    }
}