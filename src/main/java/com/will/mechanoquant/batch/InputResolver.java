package com.will.mechanoquant.batch;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Convert a batch input layout into ordered segmentation and measurement pairs. Use the supplied
 * metadata reader to expand containers and validate their channels.
 */
public final class InputResolver {

    // The resolver is intentionally decoupled from Bio-Formats. It only needs enough
    // metadata to map user-selected files into segmentation/measurement pairs.
    public interface MetadataProvider {
        int getSeriesCount(File file) throws Exception;
        SeriesMetadata getSeriesMetadata(File file, int seriesIndex) throws Exception;
    }

    private InputResolver() {}

    /** Dispatch the requested layout and return the ordered input pairs. */
    public static List<PairedUnit> resolve(
            InputMode mode,
            File ricmContainerFile,
            File fluorContainerFile,
            File[] ricmFiles,
            File[] fluorFiles,
            File[] combinedFiles,
            int sameFileSegChannelIndex1Based,
            boolean allTimepoints,
            MetadataProvider metadataProvider) throws Exception {

        // All input modes are normalized into the same `PairedUnit` model so the
        // batch runner does not need mode-specific branching later.
        switch (mode) {
            case RICM_FILE_LIST:
                return resolveRicmFileList(ricmFiles, allTimepoints);
            case RICM_CONTAINER_SERIES:
                return resolveRicmContainerSeries(ricmContainerFile, allTimepoints, metadataProvider);
            case CONTAINER_SERIES_PAIR:
                return resolveMode1(ricmContainerFile, fluorContainerFile, allTimepoints, metadataProvider);
            case FILE_LIST_PAIR:
                return resolveMode2(ricmFiles, fluorFiles, allTimepoints);
            case SAME_FILE_CHANNELS:
                return resolveMode3(combinedFiles,
                        sameFileSegChannelIndex1Based,
                        allTimepoints,
                        metadataProvider);
            default:
                throw new IllegalArgumentException("Unsupported input mode: " + mode);
        }
    }

    /** Build one segmentation unit for each RICM file. */
    private static List<PairedUnit> resolveRicmFileList(File[] ricmFiles, boolean allTimepoints) throws Exception {
        final File[] ricm = cleanFiles(ricmFiles);
        if (ricm.length == 0) {
            throw new IllegalArgumentException("RICM file list requires at least one RICM file.");
        }

        final List<PairedUnit> out = new ArrayList<PairedUnit>();
        for (int i = 0; i < ricm.length; i++) {
            requireFile(ricm[i], "RICM file #" + (i + 1));
            final SegUnit seg = new SegUnit(ricm[i], 0, 0);
            final MeasUnit meas = new MeasUnit(ricm[i], 0, new int[] {0}, allTimepoints);
            out.add(new PairedUnit(seg, meas));
        }
        return out;
    }

    /** Build one segmentation unit for each series in a RICM container. */
    private static List<PairedUnit> resolveRicmContainerSeries(
            File ricmContainerFile,
            boolean allTimepoints,
            MetadataProvider metadataProvider) throws Exception {

        requireFile(ricmContainerFile, "RICM container");
        final int ricmSeries = metadataProvider.getSeriesCount(ricmContainerFile);
        final List<PairedUnit> out = new ArrayList<PairedUnit>();
        for (int s = 0; s < ricmSeries; s++) {
            final SegUnit seg = new SegUnit(ricmContainerFile, s, 0);
            final MeasUnit meas = new MeasUnit(ricmContainerFile, s, new int[] {0}, allTimepoints);
            out.add(new PairedUnit(seg, meas));
        }
        return out;
    }

    /** Pair ordered files from the segmentation and measurement selections. */
    private static List<PairedUnit> resolveMode1(
            File ricmContainerFile,
            File fluorContainerFile,
            boolean allTimepoints,
            MetadataProvider metadataProvider) throws Exception {

        requireFile(ricmContainerFile, "RICM container");
        requireFile(fluorContainerFile, "Fluorescence container");

        final int ricmSeries = metadataProvider.getSeriesCount(ricmContainerFile);
        final int fluorSeries = metadataProvider.getSeriesCount(fluorContainerFile);

        if (ricmSeries != fluorSeries) {
            throw new IllegalArgumentException("Two container files: series count mismatch. RICM=" + ricmSeries
                    + " (" + ricmContainerFile.getName() + ") vs Fluorescence=" + fluorSeries
                    + " (" + fluorContainerFile.getName() + ")");
        }

        final List<PairedUnit> out = new ArrayList<PairedUnit>();
        for (int s = 0; s < ricmSeries; s++) {
            // Two container files pair series by index: series 0 with series 0, etc.
            final SegUnit seg = new SegUnit(ricmContainerFile, s, 0);
            final SeriesMetadata measMeta = metadataProvider.getSeriesMetadata(fluorContainerFile, s);
            final int[] measChannels = channelsFromRangeExcluding(Math.max(1, measMeta.getSizeC()), 0, -1);
            final MeasUnit meas = new MeasUnit(fluorContainerFile, s, measChannels, allTimepoints);
            out.add(new PairedUnit(seg, meas));
        }
        return out;
    }

    /** Pair segmentation and measurement containers by series index. */
    private static List<PairedUnit> resolveMode2(
            File[] ricmFiles,
            File[] fluorFiles,
            boolean allTimepoints) throws Exception {

        final File[] ricm = cleanFiles(ricmFiles);
        final File[] fluor = cleanFiles(fluorFiles);

        if (ricm.length == 0) {
            throw new IllegalArgumentException("Two file lists require at least one RICM file.");
        }
        if (fluor.length == 0) {
            throw new IllegalArgumentException("Two file lists require at least one fluorescence file.");
        }
        if (ricm.length != fluor.length) {
            throw new IllegalArgumentException("Two file lists: file count mismatch. RICM=" + ricm.length
                    + " vs Fluorescence=" + fluor.length);
        }

        final List<PairedUnit> out = new ArrayList<PairedUnit>();
        for (int i = 0; i < ricm.length; i++) {
            // Two file lists are paired by selection order.
            requireFile(ricm[i], "RICM file #" + (i + 1));
            requireFile(fluor[i], "Fluorescence file #" + (i + 1));
            final SegUnit seg = new SegUnit(ricm[i], 0, 0);
            final MeasUnit meas = new MeasUnit(fluor[i], 0, null, allTimepoints);
            out.add(new PairedUnit(seg, meas));
        }
        return out;
    }

    /** Select the segmentation channel and other measurement channels in the shared container. */
    private static List<PairedUnit> resolveMode3(
            File[] combinedFiles,
            int sameFileSegChannelIndex1Based,
            boolean allTimepoints,
            MetadataProvider metadataProvider) throws Exception {

        final File[] files = cleanFiles(combinedFiles);
        if (files.length == 0) {
            throw new IllegalArgumentException("Multi-channel file list requires at least one input file.");
        }

        final int segChannel = sameFileSegChannelIndex1Based - 1;
        if (segChannel < 0) {
            throw new IllegalArgumentException("Segmentation channel must be >= 1.");
        }

        final List<PairedUnit> out = new ArrayList<PairedUnit>();
        for (int i = 0; i < files.length; i++) {
            final File file = files[i];
            requireFile(file, "Combined file #" + (i + 1));

            // Multi-channel file list uses each file as both the segmentation source and measurement
            // source, measuring the other channels with the accepted segmentation ROIs.
            final SeriesMetadata meta = metadataProvider.getSeriesMetadata(file, 0);
            final int sizeC = Math.max(1, meta.getSizeC());
            if (segChannel >= sizeC) {
                throw new IllegalArgumentException("Multi-channel file list: RICM channel out of range for "
                        + file.getName() + ": selected C" + (segChannel + 1)
                        + " but sizeC=" + sizeC);
            }
            // Measure every channel except the selected RICM channel.
            final int[] measChannels = channelsFromRangeExcluding(sizeC, 0, segChannel);
            if (measChannels.length == 0) {
                throw new IllegalArgumentException("No measurement channels remain after excluding the RICM channel for "
                        + file.getName() + ". Select a file with at least two channels.");
            }

            final SegUnit seg = new SegUnit(file, 0, segChannel);
            final MeasUnit meas = new MeasUnit(file, 0, measChannels, allTimepoints);
            out.add(new PairedUnit(seg, meas));
        }

        return out;
    }

    /** Validate an input file before attempting resolution. */
    private static void requireFile(File file, String name) {
        if (file == null) {
            throw new IllegalArgumentException(name + " is required.");
        }
        if (!file.isFile()) {
            throw new IllegalArgumentException(name + " is not a readable file: " + file);
        }
    }

    /** Normalize the selected list before pairing. */
    private static File[] cleanFiles(File[] files) {
        if (files == null || files.length == 0) {
            return new File[0];
        }
        final List<File> out = new ArrayList<File>();
        for (File f : files) {
            if (f != null) out.add(f);
        }
        return out.toArray(new File[0]);
    }

    /**
     * Generate measurement channel indices in the permitted range except the segmentation
     * channel.
     */
    private static int[] channelsFromRangeExcluding(int sizeC, int startInclusive, int excluded) {
        // Build a compact primitive array because the rest of the batch model stores
        // channel indices as `int[]`, not boxed collections.
        final List<Integer> channels = new ArrayList<Integer>();
        final int start = Math.max(0, startInclusive);
        for (int c = start; c < sizeC; c++) {
            if (c == excluded) continue;
            channels.add(Integer.valueOf(c));
        }

        final int[] arr = new int[channels.size()];
        for (int i = 0; i < channels.size(); i++) {
            arr[i] = channels.get(i).intValue();
        }
        return arr;
    }
}
