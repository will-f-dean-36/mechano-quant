package com.will.mechanoquant;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;
import ij.plugin.filter.EDM;
import ij.process.ByteProcessor;
import ij.process.ImageProcessor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.FloatBuffer;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

/**
 * Run CPU inference from a self-contained ONNX model and keep probabilities
 * separate from the editable mask. Reuse one native session across all fields
 * in a segmentation action and close it when that action finishes.
 */
final class OnnxUnet implements AutoCloseable {
    private final OrtEnvironment environment;
    private final OrtSession session;
    final String shading;
    final double threshold;

    /** Open an exported model from a development path. */
    OnnxUnet(Path model) throws IOException, OrtException {
        this(model.toUri().toURL());
    }

    /** Open a self-contained model resource and validate its preprocessing and threshold metadata. */
    OnnxUnet(URL model) throws IOException, OrtException {
        // Read the JAR resource as bytes so ONNX Runtime can load it without extracting an ONNX file.
        byte[] modelBytes;
        try (InputStream input = model.openStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            modelBytes = output.toByteArray();
        }
        environment = OrtEnvironment.getEnvironment();
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            session = environment.createSession(modelBytes, options);
        }
        try {
            Map<String, String> metadata = session.getMetadata().getCustomMetadata();
            if (!"grayscale-percentile-v1".equals(metadata.get("mechanoquant.input")))
                throw new IllegalArgumentException("Invalid MechanoQuant ONNX input policy.");
            shading = metadata.get("mechanoquant.shading");
            if (!"plane-v1".equals(shading) && !"none".equals(shading))
                throw new IllegalArgumentException("Invalid MechanoQuant ONNX illumination policy.");
            threshold = Double.parseDouble(metadata.getOrDefault("mechanoquant.threshold", "NaN"));
            if (!(threshold >= 0 && threshold <= 1))
                throw new IllegalArgumentException("Invalid MechanoQuant ONNX threshold.");
        } catch (RuntimeException | OrtException error) {
            try { session.close(); } catch (OrtException closeError) { error.addSuppressed(closeError); }
            throw error;
        }
    }

    /** Infer an image-sized probability plane from already normalized input pixels. */
    float[] probabilities(float[] pixels, int width, int height) throws OrtException {
        // Preprocessing supplies row-major pixels. Add singleton batch and grayscale channel axes.
        long[] shape = {1, 1, height, width};
        try (OnnxTensor input = OnnxTensor.createTensor(environment, FloatBuffer.wrap(pixels), shape);
             OrtSession.Result result = session.run(Collections.singletonMap("image", input))) {
            OnnxTensor output = (OnnxTensor) result.get("probability").orElseThrow(
                    () -> new IllegalArgumentException("Missing MechanoQuant probability output."));
            if (!Arrays.equals(shape, ((TensorInfo) output.getInfo()).getShape()))
                throw new IllegalArgumentException("Unexpected MechanoQuant probability dimensions.");
            float[] values = new float[pixels.length];
            output.getFloatBuffer().get(values);
            return values;
        }
    }

    /** Apply the probability cutoff and selected repairs in the evaluated order. */
    Prediction segment(ImageProcessor image, ReviewField.Settings settings) throws OrtException {
        int width = image.getWidth(), height = image.getHeight();
        float[] input = UnetPreprocessing.normalize(image, shading);
        float[] probability = probabilities(input, width, height);
        byte[] result = mask(probability, width, height, settings.probability, 0);
        UnetPostprocessing repair = new UnetPostprocessing(width, height, input);
        if (settings.gapRepair) result = repair.repairGaps(result);
        if (settings.fillPockets) result = repair.fillPockets(result);
        if (settings.frameRepair) result = repair.repairFrame(result);
        if (settings.notchRepair) result = repair.repairNotches(result);
        if (settings.unetWatershed) watershed(result, width, height);
        if (settings.unetExcludeBorder) excludeBorder(result, width, height);
        if (settings.areaFilter) excludeSmall(result, width, height, settings.unetArea);
        return new Prediction(result, probability);
    }

    /** Convert probabilities to foreground pixels and exclude components smaller than minimumArea. */
    static byte[] mask(float[] probability, int width, int height, double threshold, int minimumArea) {
        byte[] result = new byte[probability.length];
        for (int i = 0; i < result.length; i++)
            if (probability[i] >= (float) threshold) result[i] = (byte) 255;
        excludeSmall(result, width, height, minimumArea);
        return result;
    }

    /** Remove small regions from the final binary result using four-connectivity. */
    static void excludeSmall(byte[] mask, int width, int height, int minimumArea) {
        if (minimumArea <= 1) return;
        ConnectedComponents.forEachForegroundComponent(mask, width, height, false, part -> {
            if (part.area() < minimumArea) part.clear();
        });
    }

    /** Carry the editable candidate mask separately from the raw inference plane. */
    static final class Prediction {
        final byte[] mask;
        final float[] probability;

        Prediction(byte[] mask, float[] probability) {
            this.mask = mask;
            this.probability = probability;
        }
    }

    /** Separate touching foreground using ImageJ's Euclidean distance watershed. */
    static void watershed(byte[] mask, int width, int height) {
        new EDM().toWatershed(new ByteProcessor(width, height, mask, null));
    }

    /** Exclude whole four-connected foreground components that touch the frame. */
    static void excludeBorder(byte[] mask, int width, int height) {
        ConnectedComponents.forEachForegroundComponent(mask, width, height, false, part -> {
            if (part.stats().borderCount() > 0) part.clear();
        });
    }

    /** Release native model resources after the segmentation task ends. */
    @Override public void close() throws OrtException { session.close(); }
}
