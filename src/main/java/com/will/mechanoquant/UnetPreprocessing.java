package com.will.mechanoquant;

import ij.process.ImageProcessor;
import java.math.BigInteger;
import java.util.Arrays;

/**
 * Convert an ImageJ grayscale plane to the normalized float32 input expected
 * by the U-Net. Match Python's percentile interpolation and, when requested by
 * the model, its deterministic illumination-plane fit.
 */
final class UnetPreprocessing {
    private UnetPreprocessing() {}

    /** Read one source plane in row-major order and return the normalized float32 tensor values. */
    static float[] normalize(ImageProcessor source, String shading) {
        int width = source.getWidth(), height = source.getHeight();
        double[] pixels = new double[Math.multiplyExact(width, height)];
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = source.getf(i);
            if (!Double.isFinite(pixels[i])) throw new IllegalArgumentException("Non-finite source intensity.");
        }
        int tileCount = (width / 64) * (height / 64);
        if ("plane-v1".equals(shading)) {
            if (tileCount >= 16 && Math.min(width, height) >= 128) {
                removePlane(pixels, width, height, tileCount);
            }
        } else if (!"none".equals(shading)) {
            throw new IllegalArgumentException("Unsupported model shading policy: " + shading);
        }

        double[] sorted = pixels.clone();
        Arrays.sort(sorted);
        double low = quantile(sorted, .01), high = quantile(sorted, .99);
        float[] output = new float[pixels.length];
        if (high > low) {
            for (int i = 0; i < pixels.length; i++) {
                output[i] = (float) ((Math.max(low, Math.min(high, pixels[i])) - low) / (high - low));
            }
        }
        return output;
    }

    /** Select one low-spread patch per tile, fit a robust plane, and preserve the median background. */
    private static void removePlane(double[] pixels, int width, int height, int tileCount) {
        double[][] samples = new double[tileCount][3];
        double[] patch = new double[16 * 16];
        int index = 0;
        for (int y = 0; y + 64 <= height; y += 64) {
            for (int x = 0; x + 64 <= width; x += 64) {
                double spread = Double.POSITIVE_INFINITY, median = 0;
                int px = 0, py = 0;
                for (int yy = y; yy < y + 64; yy += 16) {
                    for (int xx = x; xx < x + 64; xx += 16) {
                        for (int row = 0; row < 16; row++)
                            System.arraycopy(pixels, (yy + row) * width + xx, patch, 16 * row, 16);
                        Arrays.sort(patch);
                        double range = quantile(patch, .90) - quantile(patch, .10);
                        double mid = quantile(patch, .50);
                        // Break ties by median, then x and y, as Python's tuple comparison does.
                        if (range < spread || (range == spread && (mid < median ||
                                (mid == median && (xx < px || (xx == px && yy < py)))))) {
                            spread = range;
                            median = mid;
                            px = xx;
                            py = yy;
                        }
                    }
                }
                samples[index++] = new double[]{(px + 7.5) / (width - 1), (py + 7.5) / (height - 1), median};
            }
        }
        int[] order = new TileShuffle().permutation(tileCount);
        double[][] heldOut = new double[(tileCount + 3) / 4][];
        double[][] fit = new double[tileCount - heldOut.length][];
        for (int i = 0, train = 0, check = 0; i < tileCount; i++) {
            if (i % 4 == 0) heldOut[check++] = samples[order[i]];
            else fit[train++] = samples[order[i]];
        }
        double[] checkWeights = new double[heldOut.length];
        Arrays.fill(checkWeights, 1);
        solve(heldOut, checkWeights); // Reject a degenerate diagnostic subset as Python does.
        double[] coefficients = robustFit(fit);
        // A linear plane on a rectangular grid is symmetric around its center value.
        double median = coefficients[0] + .5 * coefficients[1] + .5 * coefficients[2];
        for (int y = 0; y < height; y++) {
            double yy = (double) y / (height - 1);
            for (int x = 0; x < width; x++) {
                int i = y * width + x;
                double plane = coefficients[0] + coefficients[1] * x / (width - 1) + coefficients[2] * yy;
                pixels[i] = (float) (pixels[i] - plane + median);
            }
        }
    }

    /** Solve ten weighted fits, downweighting sample residuals beyond the MAD cutoff. */
    private static double[] robustFit(double[][] samples) {
        double[] weights = new double[samples.length];
        double[] residuals = weights.clone();
        double[] sorted = weights.clone();
        Arrays.fill(weights, 1);
        double[] coefficients = null;
        for (int iteration = 0; iteration < 10; iteration++) {
            coefficients = solve(samples, weights);
            for (int i = 0; i < samples.length; i++) {
                double[] s = samples[i];
                residuals[i] = s[2] - (coefficients[0] + coefficients[1] * s[0] + coefficients[2] * s[1]);
            }
            System.arraycopy(residuals, 0, sorted, 0, sorted.length);
            Arrays.sort(sorted);
            double center = quantile(sorted, .5);
            for (int i = 0; i < sorted.length; i++) sorted[i] = Math.abs(residuals[i] - center);
            Arrays.sort(sorted);
            double cutoff = Math.max(1e-6, 1.345 * (1.4826 * quantile(sorted, .5)));
            for (int i = 0; i < weights.length; i++) weights[i] = cutoff / Math.max(cutoff, Math.abs(residuals[i]));
        }
        return coefficients;
    }

    /** Solve the three-column weighted normal equations using partial pivoting. */
    private static double[] solve(double[][] samples, double[] weights) {
        double[][] matrix = new double[3][4];
        for (int i = 0; i < samples.length; i++) {
            double[] s = samples[i];
            double[] row = {1, s[0], s[1], s[2]};
            for (int r = 0; r < 3; r++)
                for (int c = 0; c < 4; c++)
                    matrix[r][c] += weights[i] * row[r] * row[c];
        }
        for (int i = 0; i < 3; i++) {
            int pivot = i;
            for (int j = i + 1; j < 3; j++)
                if (Math.abs(matrix[j][i]) > Math.abs(matrix[pivot][i])) pivot = j;
            if (Math.abs(matrix[pivot][i]) < 1e-12)
                throw new IllegalArgumentException("Background samples must span both image axes.");
            double[] row = matrix[pivot];
            matrix[pivot] = matrix[i];
            matrix[i] = row;
            double divisor = row[i];
            for (int c = i; c < 4; c++) row[c] /= divisor;
            for (int r = 0; r < 3; r++) {
                if (r == i) continue;
                double factor = matrix[r][i];
                for (int c = i; c < 4; c++) matrix[r][c] -= factor * row[c];
            }
        }
        return new double[]{matrix[0][3], matrix[1][3], matrix[2][3]};
    }

    /** Interpolate between adjacent order statistics using NumPy's linear percentile rule. */
    private static double quantile(double[] sorted, double fraction) {
        double index = fraction * (sorted.length - 1);
        int lo = (int) index;
        return sorted[lo] + (index - lo) * (sorted[(int) Math.ceil(index)] - sorted[lo]);
    }

    /** Reproduce the fixed PCG64 seed and index shuffle used by Python's plane-v1 implementation. */
    private static final class TileShuffle {
        private static final BigInteger MASK = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE);
        private static final BigInteger MULTIPLIER = new BigInteger("47026247687942121848144207491837523525");
        private static final BigInteger INCREMENT = new BigInteger("332724090758049132448979897138935081983");
        private BigInteger state = new BigInteger("274674114334540486603088602300644985544");
        private long upperHalf = -1;

        /** Consume low and high halves in the order used by NumPy's 32-bit draws. */
        private long nextUnsignedInt() {
            if (upperHalf >= 0) {
                long result = upperHalf;
                upperHalf = -1;
                return result;
            }
            state = state.multiply(MULTIPLIER).add(INCREMENT).and(MASK);
            long high = state.shiftRight(64).longValue();
            long value = Long.rotateRight(high ^ state.longValue(), (int) (high >>> 58));
            upperHalf = value >>> 32;
            return value & 0xffffffffL;
        }

        /** Shuffle tile indices with the same masked rejection rule as NumPy's permutation. */
        private int[] permutation(int size) {
            int[] result = new int[size];
            for (int i = 0; i < size; i++) result[i] = i;
            for (int i = size - 1; i > 0; i--) {
                long mask = (Integer.highestOneBit(i) * 2L) - 1;
                int j;
                do { j = (int) (nextUnsignedInt() & mask); } while (j > i);
                int current = result[i];
                result[i] = result[j];
                result[j] = current;
            }
            return result;
        }
    }
}
