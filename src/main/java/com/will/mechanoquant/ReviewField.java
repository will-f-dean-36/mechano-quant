package com.will.mechanoquant;

import com.will.mechanoquant.batch.MeasUnit;
import ij.ImagePlus;
import java.io.File;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Keep one source plane and its review state together. Store the original
 * source and optional measurement pairing separately from the editable binary
 * mask, display limits, draft settings, and settings applied to the mask.
 */
final class ReviewField {
    final ImagePlus source;
    final File input;
    final int series;
    final int slice;
    final int stackSize;
    int stackChannels = 1;
    int stackSlices = 1;
    int stackFrames = 1;
    /** One-based plane for a measurement stack paired plane-for-plane with the RICM stack. */
    int measurementStackPlane;
    final MeasUnit measurement;
    final List<String[]> history = new ArrayList<String[]>();
    byte[] mask;
    boolean hasMask;
    boolean dirty;
    ImagePlus gradient;
    ij.process.FloatProcessor probabilityPlane;
    double probabilityLow, probabilityHigh = 1;
    Settings settings = new Settings();
    Settings applied;
    Settings lastRun;
    final double sourceMin;
    final double sourceMax;
    double sourceLow;
    double sourceHigh;
    double gradientLow = 0;
    double gradientHigh = 1;
    double zoom;
    double panX;
    double panY;

    /** Create the initial review state for one source plane and its optional measurement pairing. */
    ReviewField(ImagePlus source, File input, int series, int slice, int stackSize, MeasUnit measurement) {
        this.source = source;
        this.input = input;
        this.series = series;
        this.slice = slice;
        this.stackSize = stackSize;
        this.measurement = measurement;
        this.mask = new byte[source.getWidth() * source.getHeight()];
        ij.process.ImageStatistics range = source.getProcessor().getStatistics();
        sourceMin = range.min;
        sourceMax = range.max;
        sourceLow = sourceMin;
        sourceHigh = sourceMax;
        record("Input loaded", "");
    }

    /** Build the display name from the source and its one-based slice or series. */
    String name() {
        return input.getName() + (slice > 0 ? " · slice " + slice : " · series " + (series + 1));
    }

    /** Append a timestamped edit or segmentation event to the field's export history. */
    void record(String action, String details) {
        history.add(new String[] {Instant.now().toString(), action, details});
    }

    /** Store draft Classical and U-Net controls and snapshot them before a worker starts. */
    static final class Settings {
        EdgeDetector edge = EdgeDetector.SOBEL;
        String method = "Default";
        boolean bright = true;
        int area = 500;
        boolean classicalAreaFilter = true;
        boolean watershed;
        boolean excludeBorder;
        Double cutoff;
        boolean unet;
        double probability = .5;
        boolean areaFilter = true, gapRepair, fillPockets, frameRepair, notchRepair;
        int unetArea = 500;
        boolean unetWatershed, unetExcludeBorder;

        /** Take a settings snapshot that can be used by a background run or saved with a mask. */
        Settings copy() {
            Settings result = new Settings();
            result.edge = edge;
            result.method = method;
            result.bright = bright;
            result.area = area;
            result.classicalAreaFilter = classicalAreaFilter;
            result.watershed = watershed;
            result.excludeBorder = excludeBorder;
            result.cutoff = cutoff;
            result.unet = unet;
            result.probability = probability;
            result.areaFilter = areaFilter;
            result.gapRepair = gapRepair;
            result.fillPockets = fillPockets;
            result.frameRepair = frameRepair;
            result.notchRepair = notchRepair;
            result.unetArea = unetArea;
            result.unetWatershed = unetWatershed;
            result.unetExcludeBorder = unetExcludeBorder;
            return result;
        }

        /** Translate the editable threshold settings to the Classical pipeline input type. */
        ThresholdConfig threshold() {
            return cutoff == null ? ThresholdConfig.auto(method, bright)
                    : ThresholdConfig.manual(method, bright, bright ? cutoff : 0, bright ? 1 : cutoff);
        }

        /** Provide a compact parameter summary for comparison and history. */
        @Override
        public String toString() {
            if (unet) return "probability " + probability + " / minimum area " + (areaFilter ? unetArea : "off")
                    + " / gap repair " + gapRepair + " / pocket fill " + fillPockets
                    + " / frame repair " + frameRepair + " / notch repair " + notchRepair
                    + " / watershed " + unetWatershed + " / exclude border " + unetExcludeBorder;
            return edge + " / " + (cutoff == null ? method : "cutoff " + cutoff)
                    + " / " + (bright ? "bright" : "dark") + " / area " + (classicalAreaFilter ? area : "off")
                    + " / watershed " + watershed + " / exclude border " + excludeBorder;
        }
    }
}
