package com.will.mechanoquant;

import ij.gui.Roi;
import ij.plugin.filter.ThresholdToSelection;
import ij.process.ByteProcessor;
import java.awt.BasicStroke;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.util.Arrays;
import java.util.List;

/** Binary-mask algorithms for the review window. Mask pixels are 0 or 255. */
final class ReviewRegions {
    final List<ConnectedComponents.Component> regions;
    final int[] labels;
    final int width;
    final int height;

    /**
     * Label foreground with four-neighbor connectivity and retain source pixels for each
     * component.
     */
    ReviewRegions(byte[] pixels, int width, int height) {
        this.width = width;
        this.height = height;
        regions = ConnectedComponents.findForegroundComponents(pixels, width, height, false);
        labels = new int[pixels.length];
        for (int index = 0; index < regions.size(); index++) {
            for (int pixel : regions.get(index).pixels) labels[pixel] = index + 1;
        }
    }

    /** Convert one labeled component into an ImageJ ROI for export or measurement. */
    Roi roi(int index) {
        ConnectedComponents.Component component = regions.get(index);
        ConnectedComponents.Stats bounds = component.stats;
        ByteProcessor patch = new ByteProcessor(bounds.width(), bounds.height());
        for (int pixel : component.pixels) {
            patch.set(pixel % width - bounds.minX, pixel / width - bounds.minY, 255);
        }
        patch.setThreshold(255, 255, ByteProcessor.NO_LUT_UPDATE);
        Roi roi = new ThresholdToSelection().convert(patch);
        roi.setLocation(roi.getBounds().x + bounds.minX, roi.getBounds().y + bounds.minY);
        roi.setName(String.format(java.util.Locale.ROOT, "%04d", index + 1));
        return roi;
    }

    /** Fill a short corridor between two regions while avoiding other regions. */
    byte[] merge(byte[] mask, int first, int second, int maximumGap) {
        int[] queue = new int[labels.length];
        byte[] a = distances(first, second, maximumGap, queue);
        byte[] b = distances(second, first, maximumGap, queue);
        byte[] result = mask.clone();
        boolean changed = false;
        for (int i = 0; i < result.length; i++) {
            if (a[i] > 0 && b[i] > 0 && a[i] + b[i] - 1 <= maximumGap) {
                result[i] = (byte) 255;
                changed = true;
            }
        }
        return changed ? result : mask;
    }

    /** Traverse eligible neighboring pixels outward from a component up to the gap limit. */
    private byte[] distances(int source, int target, int limit, int[] queue) {
        byte[] distances = new byte[labels.length];
        int[] points = regions.get(source - 1).pixels;
        System.arraycopy(points, 0, queue, 0, points.length);
        int head = 0;
        int tail = points.length;
        int[] neighbors = new int[4];
        int[] adjacent = new int[4];
        while (head < tail) {
            int pixel = queue[head++];
            if (distances[pixel] >= limit) continue;
            int count = neighbors(pixel, neighbors);
            for (int j = 0; j < count; j++) {
                int next = neighbors[j];
                if (labels[next] != 0 || distances[next] != 0) continue;
                int touching = neighbors(next, adjacent);
                boolean blocked = false;
                for (int k = 0; k < touching; k++) {
                    int other = labels[adjacent[k]];
                    if (other != 0 && other != source && other != target) blocked = true;
                }
                if (!blocked) {
                    distances[next] = (byte) (distances[pixel] + 1);
                    queue[tail++] = next;
                }
            }
        }
        return distances;
    }

    /** Write the in-bounds orthogonal neighbors of one row-major pixel index. */
    private int neighbors(int pixel, int[] out) {
        int count = 0;
        if (pixel % width > 0) out[count++] = pixel - 1;
        if (pixel % width + 1 < width) out[count++] = pixel + 1;
        if (pixel >= width) out[count++] = pixel - width;
        if (pixel + width < labels.length) out[count++] = pixel + width;
        return count;
    }

    /** Apply a cut only to components that it actually separates. */
    byte[] split(byte[] mask, Path2D path) {
        BufferedImage cut = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D graphics = cut.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            graphics.setColor(java.awt.Color.WHITE);
            graphics.setStroke(new BasicStroke(2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            graphics.draw(path);
        } finally {
            graphics.dispose();
        }
        byte[] channel = ((DataBufferByte) cut.getRaster().getDataBuffer()).getData();
        byte[] result = mask.clone();
        for (int i = 0; i < result.length; i++) if (channel[i] != 0) result[i] = 0;
        ReviewRegions pieces = new ReviewRegions(result, width, height);
        int[] first = new int[regions.size() + 1];
        boolean[] separated = new boolean[first.length];
        for (int i = 0; i < labels.length; i++) {
            int part = pieces.labels[i];
            if (part == 0) continue;
            int parent = labels[i];
            if (first[parent] == 0) first[parent] = part;
            else if (first[parent] != part) separated[parent] = true;
        }
        for (int i = 0; i < result.length; i++) if (!separated[labels[i]]) result[i] = mask[i];
        return Arrays.equals(mask, result) ? mask : result;
    }
}
