package com.will.mechanoquant;

import java.util.Arrays;

/**
 * Propose additions to a binary mask using the normalized U-Net input as the
 * intensity reference. Within each stage, score candidates against that
 * stage's starting mask before applying accepted additions together.
 */
final class UnetPostprocessing {
    private static final int[] BACKGROUND_RADII = {40, 60, 80, 100};
    private final int width, height;
    private final float[] image;

    /** Bind the dimensions and brightness reference for one field. */
    UnetPostprocessing(int width, int height, float[] image) {
        this.width = width;
        this.height = height;
        this.image = image;
    }

    /** Find pockets sealed by a temporary radius-15 closing, then grow accepted repairs into the bridge. */
    byte[] repairGaps(byte[] mask) {
        byte[] outside = exterior(mask);
        byte[] closed = close(mask, 15);
        byte[] after = exterior(closed);
        byte[] candidates = new byte[mask.length];
        for (int i = 0; i < candidates.length; i++)
            if (outside[i] != 0 && closed[i] == 0 && after[i] == 0) candidates[i] = 1;
        byte[] added = new byte[mask.length];
        byte[] fg = core(mask), bg = core(after);
        for (ConnectedComponents.Component component : components(candidates, true)) {
            if (component.area() < 25) continue;
            byte[] pocket = region(component.pixels);
            byte[] interior = core(pocket);
            int count = 0;
            for (int i : component.pixels) if (interior[i] != 0) count++;
            if (count >= 25 && foregroundLike(pocket, interior, count, fg, bg))
                for (int i : component.pixels) added[i] = 1;
        }
        // Advance only through temporary closing pixels in the original exterior.
        for (int step = 0; step < 15; step++) {
            byte[] next = added.clone();
            boolean changed = false;
            for (int i = 0; i < added.length; i++) {
                if (added[i] == 0 && closed[i] != 0 && outside[i] != 0 && touches(added, i)) {
                    next[i] = 1;
                    changed = true;
                }
            }
            added = next;
            if (!changed) break;
        }
        return union(mask, added);
    }

    /** Fill enclosed pockets only when their normalized intensities are closer to foreground. */
    byte[] fillPockets(byte[] mask) {
        byte[] outside = exterior(mask), candidates = new byte[mask.length];
        for (int i = 0; i < mask.length; i++)
            if (mask[i] == 0 && outside[i] == 0) candidates[i] = 1;
        byte[] result = mask.clone(), fg = core(mask), bg = core(outside);
        for (ConnectedComponents.Component part : components(candidates, true)) {
            if (part.area() < 20) continue;
            if (foregroundLike(part.pixels, fg, bg))
                for (int i : part.pixels) result[i] = (byte) 255;
        }
        return result;
    }

    /** Test short same-component openings along each frame edge without changing the baseline mask. */
    byte[] repairFrame(byte[] mask) {
        byte[] baseline = exterior(mask), result = mask.clone(), fg = core(mask);
        int[] labels = labels(mask);
        for (int side = 0; side < 4; side++) {
            int length = side < 2 ? width : height;
            int previous = -1;
            for (int position = 0; position < length; position++) {
                int value = labels[frameIndex(side, position)];
                if (value == 0) continue;
                int span = position - previous - 1;
                if (previous >= 0 && span >= 1 && span <= 30 && value == labels[frameIndex(side, previous)]) {
                    byte[] capped = mask.clone();
                    for (int k = previous + 1; k < position; k++) capped[frameIndex(side, k)] = 1;
                    byte[] outside = exterior(capped);
                    int[] pocket = new int[1200];
                    int count = 0, depth = 0;
                    for (int i = 0; i < mask.length; i++) {
                        if (baseline[i] == 0 || outside[i] != 0 || capped[i] != 0) continue;
                        if (count == pocket.length) { count++; break; }
                        pocket[count++] = i;
                        int x = i % width, y = i / width;
                        depth = Math.max(depth, side == 0 ? y : side == 1 ? height - 1 - y
                                : side == 2 ? x : width - 1 - x);
                    }
                    if (count > 0 && count + span >= 20 && count + span <= 1200 && depth <= 40) {
                        int[] pixels = Arrays.copyOf(pocket, count);
                        if (foregroundLike(pixels, fg, core(outside))) {
                            for (int i : pixels) result[i] = (byte) 255;
                            for (int k = previous + 1; k < position; k++) result[frameIndex(side, k)] = (byte) 255;
                        }
                    }
                }
                previous = position;
            }
        }
        return result;
    }

    /** Repair shallow exterior notches that touch one cell without sealing another pocket. */
    byte[] repairNotches(byte[] mask) {
        byte[] outside = exterior(mask), closed = close(mask, 5);
        byte[] candidates = new byte[mask.length], result = mask.clone(), fg = core(mask);
        for (int i = 0; i < mask.length; i++)
            if (closed[i] != 0 && outside[i] != 0) candidates[i] = 1;
        int[] labels = labels(mask);
        for (ConnectedComponents.Component part : components(candidates, true)) {
            if (part.area() < 20 || part.area() > 200 || part.stats.borderCount() != 0
                    || !touchesOne(labels, part.pixels)) continue;
            byte[] pocket = region(part.pixels);
            byte[] after = exterior(union(mask, pocket));
            boolean seals = false;
            for (int i = 0; i < mask.length && !seals; i++)
                seals = outside[i] != 0 && after[i] == 0 && pocket[i] == 0;
            if (!seals && foregroundLike(part.pixels, fg, core(after)))
                for (int i : part.pixels) result[i] = (byte) 255;
        }
        return result;
    }

    /** Score a candidate, using its whole region when the five-pixel core is empty. */
    private boolean foregroundLike(int[] pixels, byte[] fg, byte[] bg) {
        byte[] pocket = region(pixels), interior = core(pocket);
        int count = 0;
        for (int i : pixels) if (interior[i] != 0) count++;
        return foregroundLike(pocket, count == 0 ? pocket : interior,
                count == 0 ? pixels.length : count, fg, bg);
    }

    /** Match the experiment's fixed foreground radius and widening background search. */
    private boolean foregroundLike(byte[] pocket, byte[] interior, int count, byte[] fg, byte[] bg) {
        double[] distance = distanceSquared(pocket);
        float[] values = new float[image.length];
        int foreground = 0;
        int[] backgroundSizes = new int[BACKGROUND_RADII.length];
        for (int i = 0; i < image.length; i++) {
            if (fg[i] != 0 && distance[i] <= 40 * 40) values[foreground++] = image[i];
            if (bg[i] != 0) {
                for (int j = 0; j < BACKGROUND_RADII.length; j++) {
                    int radius = BACKGROUND_RADII[j];
                    if (distance[i] <= radius * radius) backgroundSizes[j]++;
                }
            }
        }
        if (foreground == 0) return false;
        double fgMedian = median(values, foreground);
        int n = 0;
        for (int i = 0; i < image.length; i++) if (interior[i] != 0) values[n++] = image[i];
        double pocketMedian = median(values, count);
        for (int j = 0; j < BACKGROUND_RADII.length; j++) {
            if (backgroundSizes[j] < 100) continue;
            int radius = BACKGROUND_RADII[j];
            n = 0;
            for (int i = 0; i < image.length; i++)
                if (bg[i] != 0 && distance[i] <= radius * radius) values[n++] = image[i];
            return Math.abs(pocketMedian - fgMedian) < Math.abs(pocketMedian - median(values, n));
        }
        return false;
    }

    /** Erode a binary region by a full 5 by 5 square to sample away from the boundary. */
    private byte[] core(byte[] mask) {
        byte[] result = new byte[mask.length];
        for (int y = 2; y < height - 2; y++) {
            for (int x = 2; x < width - 2; x++) {
                int i = y * width + x;
                if (mask[i] == 0) continue;
                boolean full = true;
                for (int dy = -2; dy <= 2 && full; dy++)
                    for (int dx = -2; dx <= 2; dx++)
                        if (mask[i + dy * width + dx] == 0) { full = false; break; }
                if (full) result[i] = 1;
            }
        }
        return result;
    }

    /** Find the exterior by keeping only background components that reach the image frame. */
    private byte[] exterior(byte[] mask) {
        byte[] result = new byte[mask.length];
        for (ConnectedComponents.Component part : components(invert(mask), true))
            if (part.stats.borderCount() != 0)
                for (int pixel : part.pixels) result[pixel] = 1;
        return result;
    }

    /** Close with a Euclidean disk and retain any original foreground removed at the frame. */
    private byte[] close(byte[] mask, int radius) {
        return union(mask, invert(dilate(invert(dilate(mask, radius)), radius)));
    }

    /** Use distance from the nearest foreground pixel to perform exact disk dilation. */
    private byte[] dilate(byte[] mask, int radius) {
        double[] distance = distanceSquared(mask);
        byte[] result = new byte[mask.length];
        for (int i = 0; i < mask.length; i++)
            if (distance[i] <= radius * radius) result[i] = 1;
        return result;
    }

    /** Compute squared Euclidean distances with independent one-dimensional transforms. */
    private double[] distanceSquared(byte[] sites) {
        double far = Math.pow((double) width + height, 2) + 1;
        double[] distances = new double[sites.length];
        int length = Math.max(width, height);
        double[] line = new double[length], transformed = new double[length];
        int[] envelope = new int[length];
        double[] breaks = new double[length + 1];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) line[x] = sites[y * width + x] == 0 ? far : 0;
            transform(line, transformed, envelope, breaks, width);
            System.arraycopy(transformed, 0, distances, y * width, width);
        }
        for (int x = 0; x < width; x++) {
            for (int y = 0; y < height; y++) line[y] = distances[y * width + x];
            transform(line, transformed, envelope, breaks, height);
            for (int y = 0; y < height; y++) distances[y * width + x] = transformed[y];
        }
        return distances;
    }

    /** Build the lower envelope of squared-distance parabolas for one row or column. */
    private static void transform(double[] line, double[] output, int[] sites, double[] breaks, int length) {
        int end = 0;
        sites[0] = 0;
        breaks[0] = Double.NEGATIVE_INFINITY;
        breaks[1] = Double.POSITIVE_INFINITY;
        for (int i = 1; i < length; i++) {
            double crossing;
            while (true) {
                int previous = sites[end];
                crossing = ((line[i] + (double) i * i) - (line[previous] + (double) previous * previous))
                        / (2.0 * (i - previous));
                if (crossing > breaks[end]) break;
                end--;
            }
            sites[++end] = i;
            breaks[end] = crossing;
            breaks[end + 1] = Double.POSITIVE_INFINITY;
        }
        end = 0;
        for (int i = 0; i < length; i++) {
            while (breaks[end + 1] < i) end++;
            double delta = i - sites[end];
            output[i] = delta * delta + line[sites[end]];
        }
    }

    /** Map a position on one of the four frame edges to a row-major pixel. */
    private int frameIndex(int side, int i) {
        return side == 0 ? i : side == 1 ? (height - 1) * width + i : i * width + (side == 2 ? 0 : width - 1);
    }

    /** Number original four-connected foreground components for contact tests. */
    private int[] labels(byte[] mask) {
        int[] labels = new int[mask.length];
        int id = 0;
        for (ConnectedComponents.Component part : components(mask, false)) {
            id++;
            for (int i : part.pixels) labels[i] = id;
        }
        return labels;
    }

    /** Check eight-neighbor contacts and reject candidates touching multiple foreground labels. */
    private boolean touchesOne(int[] labels, int[] pixels) {
        int contact = 0;
        for (int pixel : pixels) {
            int x = pixel % width, y = pixel / width;
            for (int yy = Math.max(0, y - 1); yy <= Math.min(height - 1, y + 1); yy++)
                for (int xx = Math.max(0, x - 1); xx <= Math.min(width - 1, x + 1); xx++) {
                    int label = labels[yy * width + xx];
                    if (label == 0) continue;
                    if (contact != 0 && contact != label) return false;
                    contact = label;
                }
        }
        return contact != 0;
    }

    /** Check whether a pixel has a neighbor already included in a proposed repair. */
    private boolean touches(byte[] region, int pixel) {
        int x = pixel % width, y = pixel / width;
        for (int yy = Math.max(0, y - 1); yy <= Math.min(height - 1, y + 1); yy++)
            for (int xx = Math.max(0, x - 1); xx <= Math.min(width - 1, x + 1); xx++)
                if (region[yy * width + xx] != 0) return true;
        return false;
    }

    /** Label a mask at the specified connectivity. */
    private java.util.List<ConnectedComponents.Component> components(byte[] mask, boolean eight) {
        return ConnectedComponents.findForegroundComponents(mask, width, height, eight);
    }

    /** Materialize a candidate from its list of row-major pixels. */
    private byte[] region(int[] pixels) {
        byte[] region = new byte[image.length];
        for (int pixel : pixels) region[pixel] = 1;
        return region;
    }

    /** Invert foreground membership. */
    private static byte[] invert(byte[] mask) {
        byte[] result = new byte[mask.length];
        for (int i = 0; i < mask.length; i++) if (mask[i] == 0) result[i] = 1;
        return result;
    }

    /** Combine foreground regions while retaining the expected 0/255 mask encoding. */
    private static byte[] union(byte[] a, byte[] b) {
        byte[] result = a.clone();
        for (int i = 0; i < result.length; i++) if (b[i] != 0) result[i] = (byte) 255;
        return result;
    }

    /** Match NumPy's float32 median for the populated portion of the buffer. */
    private static float median(float[] values, int count) {
        Arrays.sort(values, 0, count);
        return (values[(count - 1) / 2] + values[count / 2]) * .5f;
    }
}
