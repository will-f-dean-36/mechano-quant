package com.will.mechanoquant;

import com.will.mechanoquant.batch.BioFormatsPlaneReader;
import com.will.mechanoquant.batch.FrameSpec;
import com.will.mechanoquant.batch.InputMode;
import com.will.mechanoquant.batch.InputResolver;
import com.will.mechanoquant.batch.MeasUnit;
import com.will.mechanoquant.batch.MeasurementPlan;
import com.will.mechanoquant.batch.PairedUnit;
import com.will.mechanoquant.batch.SegUnit;
import com.will.mechanoquant.batch.SeriesMetadata;
import ij.IJ;
import ij.ImagePlus;
import ij.ImageStack;
import ij.gui.Roi;
import ij.io.FileSaver;
import ij.io.RoiEncoder;
import ij.measure.Measurements;
import ij.measure.ResultsTable;
import ij.process.ByteProcessor;
import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;

/**
 * Translate between the existing Fiji input layouts and the prototype's field list.
 * Preserve source positions for stacked exports, and apply reviewed ROIs to the
 * original measurement planes through the same reader used by the batch command.
 */
final class ReviewFiles {
    enum Layout {
        FILES("File lists"), SERIES("Container series"), STACK("RICM stack"), CHANNELS("Combined files by channel");
        final String label;
        /** Store the user-facing name of the selected input layout. */
        Layout(String label) { this.label = label; }
        /** Return the label displayed in the layout selector. */
        @Override public String toString() { return label; }
    }

    /** Prevent instantiation of the static import and export utility. */
    private ReviewFiles() {}

    /**
     * Resolve a file list, paired containers, shared channels, or stack into ordered review
     * fields.
     */
    static List<ReviewField> load(Layout layout, File[] ricm, File[] measurements, File[] masks,
            int channel, Consumer<String> progress) throws Exception {
        if (ricm.length == 0) throw new IllegalArgumentException("Choose RICM inputs.");
        if (layout == Layout.STACK) return loadStack(ricm, measurements, masks, progress);
        if (layout == Layout.SERIES && (ricm.length != 1 || measurements.length > 1)) {
            throw new IllegalArgumentException("Choose one RICM container and at most one measurement container.");
        }
        if (layout == Layout.CHANNELS && measurements.length > 0) {
            throw new IllegalArgumentException("Combined files already supply the measurement channels.");
        }
        BioFormatsPlaneReader reader = new BioFormatsPlaneReader();
        InputMode mode = layout == Layout.CHANNELS ? InputMode.SAME_FILE_CHANNELS
                : layout == Layout.SERIES
                ? (measurements.length == 0 ? InputMode.RICM_CONTAINER_SERIES : InputMode.CONTAINER_SERIES_PAIR)
                : (measurements.length == 0 ? InputMode.RICM_FILE_LIST : InputMode.FILE_LIST_PAIR);
        List<PairedUnit> pairs = InputResolver.resolve(mode, ricm[0],
                measurements.length == 0 ? null : measurements[0], ricm, measurements,
                ricm, channel, true, reader);
        requireMaskCount(masks, pairs.size(), false);
        List<ReviewField> result = new ArrayList<ReviewField>();
        try {
            for (int i = 0; i < pairs.size(); i++) {
                PairedUnit pair = pairs.get(i);
                SegUnit seg = pair.getSegUnit();
                progress.accept("Opening " + seg.getSource().getName() + " (" + (i + 1) + "/" + pairs.size() + ")");
                ImagePlus source = reader.openPlane(seg.getSource(), seg.getSeriesIndex(), seg.getSegChannelIndex(), 0);
                if (source.getBitDepth() == 24) {
                    source.close();
                    throw new IllegalArgumentException("Choose a grayscale RICM plane: " + seg.getSource().getName());
                }
                ReviewField field = new ReviewField(source, seg.getSource(), seg.getSeriesIndex(), 0, 1,
                        measurements.length == 0 && layout != Layout.CHANNELS ? null : pair.getMeasUnit());
                result.add(field);
                if (field.measurement != null) {
                    SeriesMetadata size = reader.getSeriesMetadata(field.measurement.getSource(), field.measurement.getSeriesIndex());
                    if (size.getSizeX() != source.getWidth() || size.getSizeY() != source.getHeight()) {
                        throw new IllegalArgumentException("Measurement dimensions differ for " + field.name());
                    }
                }
                if (masks.length != 0) importSingleMask(field, masks[i]);
            }
            return result;
        } catch (Exception error) {
            close(result);
            throw error;
        }
    }

    /** Read the declared stacks and match their source, mask, and measurement planes by index. */
    private static List<ReviewField> loadStack(File[] ricm, File[] measurements, File[] masks,
            Consumer<String> progress) throws Exception {
        if (ricm.length != 1) throw new IllegalArgumentException("Choose one RICM stack.");
        ImagePlus stack = open(ricm[0]);
        ImagePlus saved = null;
        List<ReviewField> result = new ArrayList<ReviewField>();
        try {
            int length = stack.getStackSize();
            requireMaskCount(masks, length, true);
            if (measurements.length != 0 && measurements.length != length) {
                throw new IllegalArgumentException("Pair one measurement file per RICM stack slice.");
            }
            if (masks.length == 1) {
                saved = open(masks[0]);
                if (saved.getStackSize() != length) throw new IllegalArgumentException("The saved mask stack needs " + length + " planes.");
            }
            for (int i = 1; i <= length; i++) {
                progress.accept("Opening " + ricm[0].getName() + " · plane " + i + "/" + length);
                ImagePlus source = new ImagePlus(stack.getTitle(), stack.getStack().getProcessor(i).duplicate());
                source.setCalibration(stack.getCalibration().copy());
                MeasUnit meas = measurements.length == 0 ? null : new MeasUnit(measurements[i - 1], 0, null, true);
                ReviewField field = new ReviewField(source, ricm[0], 0, i, length, meas);
                // Retain C/Z/T geometry so ROI positions map back to the original stack.
                field.stackChannels = stack.getNChannels();
                field.stackSlices = stack.getNSlices();
                field.stackFrames = stack.getNFrames();
                result.add(field);
                if (saved != null) importMask(field, saved, i, masks[0]);
                else if (masks.length > 0) importSingleMask(field, masks[i - 1]);
            }
            return result;
        } catch (Exception error) {
            close(result);
            throw error;
        } finally {
            stack.close();
            if (saved != null) saved.close();
        }
    }

    /** Reject mask selections whose file count is incompatible with the input layout. */
    private static void requireMaskCount(File[] files, int count, boolean stack) {
        if (files.length != 0 && files.length != count && !(stack && files.length == 1)) {
            throw new IllegalArgumentException("Choose one saved mask per field" + (stack ? " or one mask stack." : "."));
        }
    }

    /** Read an ImageJ image from the supplied file or report a decode failure. */
    private static ImagePlus open(File file) {
        ImagePlus image = IJ.openImage(file.getAbsolutePath());
        if (image == null) throw new IllegalArgumentException("Could not open " + file.getName());
        if (image.getBitDepth() == 24) {
            image.close();
            throw new IllegalArgumentException("Choose a grayscale image: " + file.getName());
        }
        return image;
    }

    /** Attach a one-plane saved mask to a review field. */
    private static void importSingleMask(ReviewField field, File file) {
        ImagePlus mask = open(file);
        try {
            if (mask.getStackSize() != 1) throw new IllegalArgumentException("Expected a single mask plane: " + file.getName());
            importMask(field, mask, 1, file);
        } finally {
            mask.close();
        }
    }

    /** Validate spatial dimensions and copy mask membership from the requested plane. */
    private static void importMask(ReviewField field, ImagePlus mask, int slice, File file) {
        if (mask.getWidth() != field.source.getWidth() || mask.getHeight() != field.source.getHeight()) {
            throw new IllegalArgumentException(file.getName() + " does not match " + field.name());
        }
        for (int i = 0; i < field.mask.length; i++) {
            field.mask[i] = mask.getStack().getProcessor(slice).getf(i) == 0 ? 0 : (byte) 255;
        }
        field.hasMask = true;
        field.record("Mask imported", file.getName());
    }

    /** Release source and gradient images belonging to the supplied session fields. */
    static void close(List<ReviewField> fields) {
        for (ReviewField field : fields) {
            field.source.close();
            if (field.gradient != null) field.gradient.close();
        }
    }

    /** Snapshot artifact choices and display tint for the background export task. */
    static final class ExportOptions {
        final boolean masks, rois, overlays, measurements, history;
        final int color;
        final float opacity;

        /** Store the enabled artifacts and overlay appearance for one export. */
        ExportOptions(boolean masks, boolean rois, boolean overlays, boolean measurements, boolean history,
                int color, float opacity) {
            this.masks = masks;
            this.rois = rois;
            this.overlays = overlays;
            this.measurements = measurements;
            this.history = history;
            this.color = color;
            this.opacity = opacity;
        }
    }

    /**
     * Group reviewed fields by source and write the requested masks, ROI sets, previews, and
     * tables.
     */
    static Path export(Path parent, List<ReviewField> selected, ExportOptions options,
            Consumer<String> progress) throws Exception {
        Path output = Files.createTempDirectory(parent, "MechanoQuant-");
        // Group stack slices by source file and keep independent planes separate.
        Map<Object, List<ReviewField>> groups = new LinkedHashMap<Object, List<ReviewField>>();
        for (ReviewField field : selected) {
            if (!field.hasMask) continue;
            Object key = field.slice > 0 ? field.input : field;
            groups.computeIfAbsent(key, ignored -> new ArrayList<ReviewField>()).add(field);
        }
        int index = 0;
        for (List<ReviewField> group : groups.values()) {
            ReviewField first = group.get(0);
            String base = String.format(Locale.ROOT, "%04d_%s", ++index, MechanoQuantIO.stripExtension(first.input.getName()));
            progress.accept("Saving " + first.name());
            if (options.masks) saveMasks(group, output.resolve(base + "_mask.tif"));
            if (options.rois) saveRois(group, output.resolve(base + "_rois.zip"));
            if (options.overlays) for (ReviewField field : group) {
                String suffix = first.slice > 0 ? String.format(Locale.ROOT, "_p%04d", field.slice) : "";
                saveOverlay(field, options, output.resolve(base + suffix + "_overlay.png"));
            }
        }
        if (options.measurements) measure(selected, output.resolve("measurements.csv"), progress);
        if (options.history) try (BufferedWriter writer = Files.newBufferedWriter(output.resolve("processing_history.csv"), StandardCharsets.UTF_8)) {
            row(writer, "source", "series", "plane", "timestamp_utc", "action", "detail");
            for (ReviewField field : selected) for (String[] event : field.history) {
                row(writer, field.input.getName(), Integer.toString(field.series + 1), Integer.toString(field.slice),
                        event[0], event[1], event[2]);
            }
        }
        return output;
    }

    /** Save binary TIFFs, preserving slice indexing for a stack source. */
    private static void saveMasks(List<ReviewField> group, Path path) throws IOException {
        ReviewField first = group.get(0);
        int width = first.source.getWidth();
        int height = first.source.getHeight();
        ImageStack stack = new ImageStack(width, height);
        for (int i = 0; i < first.stackSize; i++) stack.addSlice(new ByteProcessor(width, height));
        for (ReviewField field : group) stack.setPixels(field.mask, Math.max(1, field.slice));
        ImagePlus mask = new ImagePlus("Mask", stack);
        mask.setDimensions(first.stackChannels, first.stackSlices, first.stackFrames);
        mask.setCalibration(first.source.getCalibration().copy());
        boolean saved = first.stackSize > 1 ? new FileSaver(mask).saveAsTiffStack(path.toString())
                : new FileSaver(mask).saveAsTiff(path.toString());
        if (!saved) throw new IOException("Could not save " + path);
    }

    /** Write the mask's components as ImageJ ROI entries, with stack positions where applicable. */
    private static void saveRois(List<ReviewField> group, Path path) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(path))) {
            for (ReviewField field : group) {
                ReviewRegions regions = new ReviewRegions(field.mask, field.source.getWidth(), field.source.getHeight());
                for (int i = 0; i < regions.regions.size(); i++) {
                    Roi roi = regions.roi(i);
                    if (field.slice > 0) {
                        int plane = field.slice - 1;
                        if (field.stackChannels > 1 || field.stackFrames > 1) {
                            roi.setPosition(plane % field.stackChannels + 1,
                                    plane / field.stackChannels % field.stackSlices + 1,
                                    plane / field.stackChannels / field.stackSlices + 1);
                        } else roi.setPosition(field.slice);
                        roi.setName(String.format(Locale.ROOT, "%04d-ROI-%04d", field.slice, i + 1));
                    }
                    zip.putNextEntry(new ZipEntry(roi.getName() + ".roi"));
                    zip.write(RoiEncoder.saveAsByteArray(roi));
                    zip.closeEntry();
                }
            }
        }
    }

    /** Render a source plane and its mask into an exported display image. */
    private static void saveOverlay(ReviewField field, ExportOptions options, Path path) throws IOException {
        int width = field.source.getWidth();
        int height = field.source.getHeight();
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        double scale = field.sourceHigh > field.sourceLow ? 255 / (field.sourceHigh - field.sourceLow) : 0;
        for (int i = 0; i < field.mask.length; i++) {
            int gray = (int) Math.max(0, Math.min(255, (field.source.getProcessor().getf(i) - field.sourceLow) * scale));
            double mix = field.mask[i] == 0 ? 0 : options.opacity;
            int rgb = 0;
            for (int shift = 0; shift <= 16; shift += 8) {
                int channel = (options.color >> shift) & 255;
                rgb |= Math.round((float) (gray * (1 - mix) + channel * mix)) << shift;
            }
            image.setRGB(i % width, i / width, rgb);
        }
        if (!ImageIO.write(image, "PNG", path.toFile())) throw new IOException("Could not save " + path);
    }

    static final String[] MEASUREMENT_HEADINGS = {"RICM", "RICM series", "RICM plane", "Measurement",
            "Measurement series", "Channel", "Timepoint", "ROI", "Area", "Mean", "StdDev", "Min", "Max", "IntDen", "RawIntDen"};

    /** Hold preview rows and the total number of measurements seen. */
    static final class MeasurementPreview {
        final List<String[]> rows = new ArrayList<String[]>();
        int count;
    }

    /** Collect preview rows using the same measurement path as CSV export. */
    static MeasurementPreview previewMeasurements(List<ReviewField> fields, Consumer<String> progress) throws Exception {
        MeasurementPreview preview = new MeasurementPreview();
        measurements(fields, progress, values -> {
            preview.count++;
            if (preview.rows.size() < 200) preview.rows.add(values);
        });
        return preview;
    }

    /** Stream paired ROI measurements to a CSV file. */
    private static void measure(List<ReviewField> fields, Path csv, Consumer<String> progress) throws Exception {
        try (BufferedWriter writer = Files.newBufferedWriter(csv, StandardCharsets.UTF_8)) {
            row(writer, MEASUREMENT_HEADINGS);
            measurements(fields, progress, values -> row(writer, values));
        }
    }

    private interface MeasurementRow { void accept(String[] values) throws IOException; }

    /** Preview and CSV export measure the same accepted ROIs against the same planes. */
    private static void measurements(List<ReviewField> fields, Consumer<String> progress,
            MeasurementRow emit) throws Exception {
        BioFormatsPlaneReader reader = new BioFormatsPlaneReader();
        int flags = Measurements.AREA | Measurements.MEAN | Measurements.STD_DEV | Measurements.MIN_MAX | Measurements.INTEGRATED_DENSITY;
        for (ReviewField field : fields) {
            if (!field.hasMask || field.measurement == null) continue;
            MeasUnit meas = field.measurement;
            SeriesMetadata metadata = reader.getSeriesMetadata(meas.getSource(), meas.getSeriesIndex());
            ReviewRegions regions = new ReviewRegions(field.mask, field.source.getWidth(), field.source.getHeight());
            Roi[] rois = new Roi[regions.regions.size()];
            for (int i = 0; i < rois.length; i++) rois[i] = regions.roi(i);
            if (meas.getMeasChannelIndices() == null) {
                int[] channels = new int[metadata.getSizeC()];
                for (int i = 0; i < channels.length; i++) channels[i] = i;
                meas = new MeasUnit(meas.getSource(), meas.getSeriesIndex(), channels, true);
            }
            for (FrameSpec frame : MeasurementPlan.planFrames(meas, metadata)) {
                progress.accept("Measuring " + field.name() + " · channel " + (frame.getChannelIndex() + 1)
                        + " · timepoint " + (frame.getTimeIndex() + 1));
                ImagePlus image = reader.openPlane(meas.getSource(), meas.getSeriesIndex(), frame.getChannelIndex(), frame.getTimeIndex());
                try {
                    if (image.getWidth() != field.source.getWidth() || image.getHeight() != field.source.getHeight())
                        throw new IllegalArgumentException("Measurement size differs for " + field.name());
                    ResultsTable table = MechanoQuantBatchCommand.measureRoisOnImage(rois, image, flags);
                    for (int i = 0; i < table.size(); i++) {
                        List<String> values = new ArrayList<String>();
                        java.util.Collections.addAll(values, field.input.getName(), Integer.toString(field.series + 1),
                                Integer.toString(field.slice), meas.getSource().getName(), Integer.toString(meas.getSeriesIndex() + 1),
                                Integer.toString(frame.getChannelIndex() + 1), Integer.toString(frame.getTimeIndex() + 1), rois[i].getName());
                        for (String heading : new String[] {"Area", "Mean", "StdDev", "Min", "Max", "IntDen", "RawIntDen"})
                            values.add(table.columnExists(heading) ? Double.toString(table.getValue(heading, i)) : "");
                        emit.accept(values.toArray(new String[0]));
                    }
                } finally { image.close(); }
            }
        }
    }

    /** Write a CSV record with quote escaping for text fields. */
    private static void row(BufferedWriter writer, String... values) throws IOException {
        for (int i = 0; i < values.length; i++) {
            if (i > 0) writer.write(',');
            String value = values[i];
            if (value.matches("^\\s*[=+@-].*") && !value.matches("[-+]?[0-9]+([.][0-9]+)?([Ee][-+]?[0-9]+)?"))
                value = "'" + value;
            String quote = String.valueOf((char) 34);
            writer.write(quote + value.replace(quote, quote + quote) + quote);
        }
        writer.newLine();
    }
}
