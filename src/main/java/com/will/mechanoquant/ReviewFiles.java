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
        FILES("File list"), SERIES("Series container"), STACK("Stack"), CHANNELS("Combined files by channel");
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
        if (layout == Layout.FILES) {
            return loadFileRows(ricm, measurements, masks, progress);
        }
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
        if (layout == Layout.SERIES && masks.length == 1) {
            if (reader.getSeriesCount(masks[0]) != pairs.size())
                throw new IllegalArgumentException("The mask container must have one series per RICM series.");
        } else requireMaskCount(masks, pairs.size(), false);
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
                if (layout == Layout.SERIES && masks.length == 1) {
                    ImagePlus mask = reader.openPlane(masks[0], i, 0, 0);
                    try { importMask(field, mask, 1, masks[0]); }
                    finally { mask.close(); }
                } else if (masks.length != 0) importSingleMask(field, masks[i]);
            }
            return result;
        } catch (Exception error) {
            close(result);
            throw error;
        }
    }

    /** Resolve visible file-list rows, including optional gaps in either paired column. */
    private static List<ReviewField> loadFileRows(File[] sources, File[] measurements, File[] masks,
            Consumer<String> progress) throws Exception {
        BioFormatsPlaneReader reader = new BioFormatsPlaneReader();
        List<ReviewField> result = new ArrayList<>();
        try {
            for (int i = 0; i < Math.max(sources.length, Math.max(measurements.length, masks.length)); i++) {
                File source = i < sources.length ? sources[i] : null;
                File measurement = i < measurements.length ? measurements[i] : null;
                File mask = i < masks.length ? masks[i] : null;
                if (source == null) {
                    if (measurement != null || mask != null)
                        throw new IllegalArgumentException("Pair or remove files in row " + (i + 1) + " without a RICM image.");
                    continue;
                }
                progress.accept("Opening " + source.getName());
                ImagePlus image = reader.openPlane(source, 0, 0, 0);
                ReviewField field = new ReviewField(image, source, 0, 0, 1,
                        measurement == null ? null : new MeasUnit(measurement, 0, null, true));
                result.add(field);
                if (image.getBitDepth() == 24) throw new IllegalArgumentException("Choose a grayscale RICM plane: " + source.getName());
                if (measurement != null) {
                    SeriesMetadata size = reader.getSeriesMetadata(measurement, 0);
                    if (size.getSizeX() != image.getWidth() || size.getSizeY() != image.getHeight())
                        throw new IllegalArgumentException("Measurement dimensions differ for " + field.name());
                }
                if (mask != null) importSingleMask(field, mask);
            }
            if (result.isEmpty()) throw new IllegalArgumentException("Choose RICM inputs.");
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
        ImagePlus measurementStack = null;
        List<ReviewField> result = new ArrayList<ReviewField>();
        try {
            int length = stack.getStackSize();
            requireMaskCount(masks, length, true);
            if (measurements.length == 1) {
                measurementStack = open(measurements[0]);
                if (measurementStack.getStackSize() != length || measurementStack.getWidth() != stack.getWidth()
                        || measurementStack.getHeight() != stack.getHeight()) {
                    throw new IllegalArgumentException("The measurement stack must match the RICM stack dimensions and plane count.");
                }
            } else if (measurements.length != 0 && measurements.length != length) {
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
                MeasUnit meas = measurements.length == 0 ? null : new MeasUnit(measurements[measurementStack == null ? i - 1 : 0], 0, null, true);
                ReviewField field = new ReviewField(source, ricm[0], 0, i, length, meas);
                // Retain C/Z/T geometry so ROI positions map back to the original stack.
                if (measurementStack != null) field.measurementStackPlane = i;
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
            if (measurementStack != null) measurementStack.close();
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
        final boolean perImage, perType, combined;
        final int color;
        final float opacity;

        /** Store the enabled artifacts and overlay appearance for one export. */
        ExportOptions(boolean masks, boolean rois, boolean overlays, boolean measurements, boolean history,
                int color, float opacity, boolean perImage, boolean perType, boolean combined) {
            this.masks = masks;
            this.rois = rois;
            this.overlays = overlays;
            this.measurements = measurements;
            this.history = history;
            this.color = color;
            this.opacity = opacity;
            this.perImage = perImage;
            this.perType = perType;
            this.combined = combined;
        }
    }

    /**
     * Keep stack-level TIFF and ROI output together while writing overlay and CSV files per field.
     * Route each artifact by the selected folder layout and stream measurement rows to both CSVs
     * when the combined table is requested.
     */
    static Path export(Path parent, List<ReviewField> selected, ExportOptions options,
            Consumer<String> progress) throws Exception {
        // Keep TIFF stacks and ROI sets indexed against their original source stack.
        Map<Object, List<ReviewField>> groups = new LinkedHashMap<>();
        for (ReviewField field : selected) {
            Object key = field.slice > 0 ? field.input : field;
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(field);
        }
        boolean combine = options.measurements && options.combined
                && selected.stream().anyMatch(field -> field.hasMask && field.measurement != null);
        try (MeasurementReader reader = new MeasurementReader();
                BufferedWriter combined = combine ? csv(outputPath(parent, parent, options,
                        "measurements", "measurements_combined.csv"), MEASUREMENT_HEADINGS) : null) {
            int index = 0;
            for (List<ReviewField> group : groups.values()) {
                ReviewField first = group.get(0);
                String base = String.format(Locale.ROOT, "%04d_%s", ++index, MechanoQuantIO.stripExtension(first.input.getName()));
                Path image = options.perImage ? parent.resolve(base) : parent;
                progress.accept("Saving " + first.name());
                List<ReviewField> masked = new ArrayList<>();
                for (ReviewField field : group) if (field.hasMask) masked.add(field);
                if (options.masks && !masked.isEmpty())
                    saveMasks(masked, outputPath(parent, image, options, "masks", base + "_mask.tif"));
                if (options.rois && !masked.isEmpty())
                    saveRois(masked, outputPath(parent, image, options, "rois", base + "_rois.zip"));
                for (ReviewField field : group) {
                    String prefix = base + (field.slice > 0 ? String.format(Locale.ROOT, "_p%04d", field.slice) : "");
                    if (options.overlays && field.hasMask)
                        saveOverlay(field, options, outputPath(parent, image, options, "overlays", prefix + "_overlay.png"));
                    if (options.measurements && field.hasMask && field.measurement != null) {
                        Path path = outputPath(parent, image, options, "measurements", prefix + "_measurements.csv");
                        try (BufferedWriter writer = csv(path, MEASUREMENT_HEADINGS)) {
                            measurements(java.util.Collections.singletonList(field), reader, progress, values -> {
                                row(writer, values);
                                if (combined != null) row(combined, values);
                            });
                        }
                    }
                    if (options.history) {
                        Path path = outputPath(parent, image, options, "history", prefix + "_history.csv");
                        try (BufferedWriter writer = csv(path, "source", "series", "plane", "timestamp_utc", "action", "detail")) {
                            for (String[] event : field.history) {
                                row(writer, field.input.getName(), Integer.toString(field.series + 1), Integer.toString(field.slice),
                                        event[0], event[1], event[2]);
                            }
                        }
                    }
                }
            }
        }
        return parent;
    }

    /** Create the requested folder and reserve a new filename without overwriting earlier exports. */
    private static Path outputPath(Path root, Path image, ExportOptions options, String type, String name) throws IOException {
        Path directory = !options.perImage && options.perType ? root.resolve(type) : image;
        Files.createDirectories(directory);
        Path candidate = directory.resolve(name);
        int dot = name.lastIndexOf('.');
        for (int suffix = 2; ; suffix++) {
            try { return Files.createFile(candidate); }
            catch (java.nio.file.FileAlreadyExistsException exists) {
                candidate = directory.resolve(name.substring(0, dot) + "_" + suffix + name.substring(dot));
            }
        }
    }

    /** Open a reserved CSV path and write its header before streaming rows. */
    private static BufferedWriter csv(Path path, String... headings) throws IOException {
        BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8);
        try {
            row(writer, headings);
            return writer;
        } catch (IOException error) {
            writer.close();
            throw error;
        }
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
        try (MeasurementReader reader = new MeasurementReader()) {
            measurements(fields, reader, progress, values -> {
                preview.count++;
                if (preview.rows.size() < 200) preview.rows.add(values);
            });
        }
        return preview;
    }

    private interface MeasurementRow { void accept(String[] values) throws IOException; }

    /** Reuse input metadata and keep at most one paired stack open across output files. */
    private static final class MeasurementReader implements AutoCloseable {
        final BioFormatsPlaneReader planes = new BioFormatsPlaneReader();
        private File current;
        private ImagePlus stack;

        /** Reuse the currently open measurement stack or replace it when the source changes. */
        ImagePlus stack(File source) {
            if (!source.equals(current)) {
                close();
                stack = open(source);
                current = source;
            }
            return stack;
        }

        /** Release the measurement stack when preview or export completes. */
        @Override public void close() {
            if (stack != null) stack.close();
            stack = null;
            current = null;
        }
    }

    /** Preview and CSV export measure the same accepted ROIs against the same planes. */
    private static void measurements(List<ReviewField> fields, MeasurementReader reader,
            Consumer<String> progress, MeasurementRow emit) throws Exception {
        int flags = Measurements.AREA | Measurements.MEAN | Measurements.STD_DEV | Measurements.MIN_MAX | Measurements.INTEGRATED_DENSITY;
        for (ReviewField field : fields) {
            if (!field.hasMask || field.measurement == null) continue;
            MeasUnit meas = field.measurement;
            ReviewRegions regions = new ReviewRegions(field.mask, field.source.getWidth(), field.source.getHeight());
            Roi[] rois = new Roi[regions.regions.size()];
            for (int i = 0; i < rois.length; i++) rois[i] = regions.roi(i);
            if (field.measurementStackPlane > 0) {
                ImagePlus stack = reader.stack(meas.getSource());
                progress.accept("Measuring " + field.name() + " · plane " + field.measurementStackPlane);
                ImagePlus image = new ImagePlus(stack.getTitle(), stack.getStack().getProcessor(field.measurementStackPlane));
                image.setCalibration(stack.getCalibration().copy());
                int[] position = stack.convertIndexToPosition(field.measurementStackPlane);
                emitMeasurements(field, meas, rois, flags, image, position[0], position[2], emit);
                continue;
            }
            SeriesMetadata metadata = reader.planes.getSeriesMetadata(meas.getSource(), meas.getSeriesIndex());
            if (meas.getMeasChannelIndices() == null) {
                int[] channels = new int[metadata.getSizeC()];
                for (int i = 0; i < channels.length; i++) channels[i] = i;
                meas = new MeasUnit(meas.getSource(), meas.getSeriesIndex(), channels, true);
            }
            for (FrameSpec frame : MeasurementPlan.planFrames(meas, metadata)) {
                progress.accept("Measuring " + field.name() + " · channel " + (frame.getChannelIndex() + 1)
                        + " · timepoint " + (frame.getTimeIndex() + 1));
                ImagePlus image = reader.planes.openPlane(meas.getSource(), meas.getSeriesIndex(), frame.getChannelIndex(), frame.getTimeIndex());
                try {
                    if (image.getWidth() != field.source.getWidth() || image.getHeight() != field.source.getHeight())
                        throw new IllegalArgumentException("Measurement size differs for " + field.name());
                    emitMeasurements(field, meas, rois, flags, image, frame.getChannelIndex() + 1,
                            frame.getTimeIndex() + 1, emit);
                } finally { image.close(); }
            }
        }
    }

    /** Measure one paired plane and serialize its ROI results. */
    private static void emitMeasurements(ReviewField field, MeasUnit meas, Roi[] rois, int flags,
            ImagePlus image, int channel, int timepoint, MeasurementRow emit) throws IOException {
        ResultsTable table = MechanoQuantBatchCommand.measureRoisOnImage(rois, image, flags);
        for (int i = 0; i < table.size(); i++) {
            List<String> values = new ArrayList<String>();
            java.util.Collections.addAll(values, field.input.getName(), Integer.toString(field.series + 1),
                    Integer.toString(field.slice), meas.getSource().getName(), Integer.toString(meas.getSeriesIndex() + 1),
                    Integer.toString(channel), Integer.toString(timepoint), rois[i].getName());
            for (String heading : new String[] {"Area", "Mean", "StdDev", "Min", "Max", "IntDen", "RawIntDen"})
                values.add(table.columnExists(heading) ? Double.toString(table.getValue(heading, i)) : "");
            emit.accept(values.toArray(new String[0]));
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
