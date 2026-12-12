package com.will.mechanoquant;

import ij.ImagePlus;
import ij.process.ImageProcessor;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Display a review field and handle editing gestures in source-pixel coordinates.
 * Keep the binary mask on ReviewField, mapped intensity pixels in sourceRaster,
 * and the colored overlay in maskRaster. Scale these caches for display while
 * keeping outline stroke widths and label sizes stable on screen.
 */
final class ReviewCanvas extends JComponent {
    enum Tool { BRUSH, POLYGON, SELECT, SPLIT, PAN }
    enum View { SOURCE, GRADIENT, MASK, PROBABILITY }

    /** Send canvas events to the window without giving the renderer access to UI controls. */
    interface Listener {
        /** Notify the review window that a mask mutation can be recorded for undo. */
        void changed(byte[] before, String action);
        /** Report the selected component IDs after a canvas selection changes. */
        void selectionChanged(Set<Integer> selection);
        /** Report cursor coordinates or the intensity under the current pointer. */
        void status(String message);
        /** Report the outcome of a canvas operation to the review window. */
        void message(String message);
        /** Report the current scale as an integer percentage. */
        void zoomChanged(int percent);
    }

    private static final Color SELECTED_ROI = new Color(0xffd765);
    final Listener listener;
    final Set<Integer> selected = new TreeSet<Integer>();
    ReviewField field;
    ReviewRegions regions;
    private int[] labelAnchors = new int[0];
    Tool tool = Tool.SELECT;
    View view = View.SOURCE;
    Color color = new Color(70, 235, 188);
    float opacity = .42f;
    int diameter = 24;
    boolean erase;
    boolean showMask = true;
    boolean outlines = true;
    boolean roiLabels;
    boolean showThreshold = true;
    boolean busy;
    boolean autoFit = true;
    private double zoom = 1;
    private double panX, panY;
    private boolean fitted;
    private BufferedImage sourceRaster;
    private BufferedImage maskRaster;
    private final List<Point2D.Double> vertices = new ArrayList<Point2D.Double>();
    private Point2D.Double pointer;
    private Point2D.Double last;
    private Point down;
    private Point panOrigin;
    private byte[] strokeBefore;
    private MaskEdges cachedEdges;
    private boolean draggingPath;
    private boolean alt;

    private static final class MaskEdges {
        final Path2D outline;
        final Path2D selected;

        /** Keep the normal and selected outline paths in source-pixel coordinates. */
        MaskEdges(Path2D outline, Path2D selected) {
            this.outline = outline;
            this.selected = selected;
        }
    }

    /** Wire pointer and resize events and store the callbacks used to notify the review window. */
    ReviewCanvas(Listener listener) {
        this.listener = listener;
        setOpaque(true);
        setBackground(ReviewTheme.WORKSPACE);
        setFont(ReviewTheme.FONT);
        setFocusable(true);
        MouseAdapter mouse = new MouseAdapter() {
            /** Clear pointer-dependent guides and coordinates when the pointer leaves the canvas. */
            @Override public void mousePressed(MouseEvent e) { pressed(e); }
            @Override public void mouseReleased(MouseEvent e) { released(e); }
            @Override public void mouseDragged(MouseEvent e) { moved(e, true); }
            @Override public void mouseMoved(MouseEvent e) { moved(e, false); }
            @Override public void mouseExited(MouseEvent e) {
                pointer = null; listener.status(""); repaint();
            }
            /** Forward scroll input for pan or anchored zoom. */
            @Override public void mouseWheelMoved(MouseWheelEvent e) { wheel(e); }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addMouseWheelListener(mouse);
        addComponentListener(new java.awt.event.ComponentAdapter() {
            /** Refit with Auto enabled or constrain pan to the resized viewport. */
            @Override public void componentResized(java.awt.event.ComponentEvent event) {
                if (field != null && autoFit) fit();
                else if (field != null && fitted) clampPan();
                repaint();
            }
        });
    }

    /**
     * Save the outgoing zoom and pan, restore or fit the incoming field, and rebuild its display
     * layers.
     */
    void setField(ReviewField next) {
        if (field != null) {
            field.zoom = zoom;
            field.panX = panX;
            field.panY = panY;
        }
        field = next;
        zoom = next == null || next.zoom == 0 ? 1 : next.zoom;
        panX = next == null ? 0 : next.panX;
        panY = next == null ? 0 : next.panY;
        fitted = next != null && !autoFit && next.zoom != 0;
        if (next != null && autoFit && getWidth() > 0 && getHeight() > 0) fit();
        else if (fitted) {
            clampPan();
            listener.zoomChanged((int) Math.round(100 * zoom));
        }
        pointer = null;
        cancelPath();
        refreshRegions();
        renderSource();
        renderMask();
    }

    /** Label foreground components and cache a representative in-region anchor for each label. */
    void refreshRegions() {
        regions = field == null ? null : new ReviewRegions(field.mask, width(), height());
        // Cache a foreground label anchor when a mask changes, so hover and
        // resize repaints do not traverse every foreground pixel.
        labelAnchors = new int[regions == null ? 0 : regions.regions.size()];
        for (int i = 0; i < labelAnchors.length; i++) {
            ConnectedComponents.Component region = regions.regions.get(i);
            double centerX = region.stats.centroidX(), centerY = region.stats.centroidY();
            double best = Double.POSITIVE_INFINITY;
            for (int pixel : region.pixels) {
                double distance = Point2D.distanceSq(pixel % width(), pixel / width(), centerX, centerY);
                if (distance < best) { best = distance; labelAnchors[i] = pixel; }
            }
        }
        selected.clear();
        listener.selectionChanged(selected);
    }

    /** Convert zero-based list indices to component IDs and refresh the overlay tint. */
    void changeSelection(int[] indices) {
        selected.clear();
        for (int index : indices) selected.add(index + 1);
        renderMask();
    }

    /** Activate an editing gesture and discard any unfinished path from the previous tool. */
    void setTool(Tool next) {
        tool = next;
        cancelPath();
        repaint();
    }

    /** Change the display mode and rebuild its source and overlay rasters. */
    void setView(View next) {
        view = next;
        cancelPath();
        renderSource();
        renderMask();
    }

    /** Fit the field to the workspace and center it without changing the source pixels. */
    void fit() {
        if (field == null) return;
        zoom = Math.max(.02, Math.min(8, Math.min((getWidth() - 28.0) / width(),
                (getHeight() - 28.0) / height())));
        panX = panY = 0;
        fitted = true;
        listener.zoomChanged((int) Math.round(100 * zoom));
        repaint();
    }

    /** Show one source pixel per logical screen pixel. */
    void actualSize() {
        panX = panY = 0;
        zoomPercent(100);
    }

    /** Apply a zoom percentage around the workspace center. */
    void zoomPercent(int percent) {
        if (field == null) return;
        zoomAt(percent / 100.0, new Point(getWidth() / 2, getHeight() / 2));
    }

    /** Preserve the source point under the chosen screen position while changing scale. */
    private void zoomAt(double changed, Point screen) {
        Point2D.Double anchor = at(screen);
        zoom = Math.max(.02, Math.min(8, changed));
        panX += screen.x - (left() + anchor.x * zoom);
        panY += screen.y - (top() + anchor.y * zoom);
        fitted = true;
        clampPan();
        listener.zoomChanged((int) Math.round(100 * zoom));
        repaint();
    }

    /** Keep the translated raster within the allowed range on each axis. */
    private void clampPan() {
        // Small images stay centered. Large images can pan until their
        // outer edge reaches the panel edge on each axis.
        double horizontal = Math.max(0, (zoom * width() - getWidth()) / 2);
        double vertical = Math.max(0, (zoom * height() - getHeight()) / 2);
        panX = Math.max(-horizontal, Math.min(horizontal, panX));
        panY = Math.max(-vertical, Math.min(vertical, panY));
    }

    /** Check whether Gradient view needs to show instructions instead of a raster. */
    boolean missingGradient() { return field != null && view == View.GRADIENT && field.gradient == null; }

    /** Check whether the selected derived view needs a segmentation result. */
    boolean missingPreview() {
        return missingGradient() || field != null && view == View.PROBABILITY && field.probabilityPlane == null;
    }

    /** Return samples for the current raster and cursor readout. */
    private ImageProcessor currentSamples() {
        if (view == View.PROBABILITY) return field.probabilityPlane;
        return (view == View.GRADIENT ? field.gradient : field.source).getProcessor();
    }

    /** Return the field width in source pixels. */
    private int width() { return field.source.getWidth(); }
    /** Return the field height in source pixels. */
    private int height() { return field.source.getHeight(); }
    /** Compute the translated left edge of the displayed image in component coordinates. */
    private double left() { return (getWidth() - zoom * width()) * .5 + panX; }
    /** Compute the translated top edge of the displayed image in component coordinates. */
    private double top() { return (getHeight() - zoom * height()) * .5 + panY; }

    /** Convert a component point to fractional source-pixel coordinates. */
    private Point2D.Double at(Point screen) {
        return new Point2D.Double((screen.x - left()) / zoom, (screen.y - top()) / zoom);
    }

    /** Check whether a source point is inside the field. */
    private boolean inside(Point2D.Double p) {
        return p.x >= 0 && p.x < width() && p.y >= 0 && p.y < height();
    }

    /** Map original source or gradient samples through the current display window. */
    void renderSource() {
        if (field == null) {
            sourceRaster = null;
            repaint();
            return;
        }
        if (missingPreview()) {
            sourceRaster = null;
            repaint();
            return;
        }
        boolean gradient = view == View.GRADIENT;
        boolean probability = view == View.PROBABILITY;
        ImageProcessor samples = currentSamples();
        double low = probability ? field.probabilityLow : gradient ? field.gradientLow : field.sourceLow;
        double high = probability ? field.probabilityHigh : gradient ? field.gradientHigh : field.sourceHigh;
        double thresholdLow = samples.getMinThreshold();
        double thresholdHigh = samples.getMaxThreshold();
        // Reuse the raster during cutoff drags; refill its pixels at the current threshold.
        if (sourceRaster == null || sourceRaster.getWidth() != width() || sourceRaster.getHeight() != height())
            sourceRaster = new BufferedImage(width(), height(), BufferedImage.TYPE_INT_RGB);
        int[] rgb = ((DataBufferInt) sourceRaster.getRaster().getDataBuffer()).getData();
        double scale = high > low ? 255 / (high - low) : 0;
        for (int i = 0; i < rgb.length; i++) {
            float sample = samples.getf(i);
            int gray = (int) Math.max(0, Math.min(255, (sample - low) * scale));
            boolean passed = showThreshold && (probability ? sample >= (float) field.settings.probability
                    : gradient && thresholdLow != ImageProcessor.NO_THRESHOLD
                    && sample >= thresholdLow && sample <= thresholdHigh);
            rgb[i] = passed ? (255 << 16) | (gray / 2 << 8) | gray / 2 : gray * 0x010101;
        }
        repaint();
    }

    /** Rebuild the mask tint and invalidate outlines after mask or display state changes. */
    void renderMask() {
        cachedEdges = null;
        maskRaster = null;
        if (field != null) {
            maskRaster = new BufferedImage(width(), height(), BufferedImage.TYPE_INT_ARGB);
            updateMaskRaster(0, 0, width(), height());
        }
        repaint();
    }

    /** Repaint a source-coordinate rectangle of RGBA mask pixels from the binary mask. */
    private void updateMaskRaster(int left, int top, int right, int bottom) {
        int[] pixels = ((DataBufferInt) maskRaster.getRaster().getDataBuffer()).getData();
        int alpha = Math.round(255 * (view == View.MASK ? 1 : opacity)) << 24;
        int tint = (color.getRGB() & 0xffffff) | alpha;
        int highlighted = (SELECTED_ROI.getRGB() & 0xffffff) | alpha;
        for (int y = top; y < bottom; y++) {
            for (int x = left; x < right; x++) {
                int i = y * width() + x;
                boolean picked = view == View.SOURCE && regions != null && selected.contains(regions.labels[i]);
                // Keep the mask image opaque so its boundary is visible against the workspace.
                if (view == View.MASK) {
                    pixels[i] = field.mask[i] == 0 ? Color.BLACK.getRGB() : tint;
                } else {
                    pixels[i] = field.mask[i] == 0 ? 0 : picked ? highlighted : showMask ? tint : 0;
                }
            }
        }
    }

    /** Draw the workspace, scaled raster layers, outlines, labels, and gesture guides. */
    @Override protected void paintComponent(Graphics graphics) {
        // This canvas has no Swing UI delegate to clear its background.
        // Fill every repaint, including resize events with no mouse movement.
        graphics.setColor(ReviewTheme.WORKSPACE);
        graphics.fillRect(0, 0, getWidth(), getHeight());
        if (field == null || missingPreview()) {
            graphics.setColor(new Color(180, 192, 209));
            graphics.drawString(field == null ? "Choose RICM images in Inputs to start."
                    : view == View.PROBABILITY ? "Run U-Net for this image to view its probabilities."
                    : "Run Classical segmentation for this image to view the gradient.", 24, 32);
            return;
        }
        if (!fitted) fit();
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.translate(left(), top());
            g.scale(zoom, zoom);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            if (view != View.MASK) g.drawImage(sourceRaster, 0, 0, null);
            if (view == View.MASK || view == View.SOURCE) g.drawImage(maskRaster, 0, 0, null);
            if (view == View.SOURCE) {
                if (showMask && outlines || !selected.isEmpty()) paintEdges(g);
                if (roiLabels && strokeBefore == null) paintLabels(g);
            }
            if (view == View.SOURCE) paintGuides(g);
        } finally {
            g.dispose();
        }
    }

    /** Draw source-coordinate contours with a fixed on-screen width. */
    private void paintEdges(Graphics2D g) {
        // Cache geometry in image coordinates so resize, zoom, and hover can reuse it.
        // During a live stroke, keep the contour scan limited to the visible image.
        MaskEdges edges;
        if (strokeBefore != null) {
            edges = traceEdges(g.getClipBounds());
        } else {
            if (cachedEdges == null) cachedEdges = traceEdges(null);
            edges = cachedEdges;
        }
        if (showMask && outlines) {
            g.setStroke(new BasicStroke((float) (1.2 / zoom)));
            g.setColor(color);
            g.draw(edges.outline);
        }
        if (!selected.isEmpty()) {
            g.setColor(SELECTED_ROI);
            g.setStroke(new BasicStroke((float) (2 / zoom)));
            g.draw(edges.selected);
        }
    }

    /** Trace foreground interfaces and separate selected edges from normal edges. */
    private MaskEdges traceEdges(java.awt.Rectangle clip) {
        int x0 = clip == null ? 0 : Math.max(0, clip.x - 1);
        int y0 = clip == null ? 0 : Math.max(0, clip.y - 1);
        int x1 = clip == null ? width() : Math.min(width(), clip.x + clip.width + 1);
        int y1 = clip == null ? height() : Math.min(height(), clip.y + clip.height + 1);
        Path2D path = new Path2D.Double();
        Path2D highlight = new Path2D.Double();
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                int i = y * width() + x;
                if (field.mask[i] == 0) continue;
                boolean picked = !selected.isEmpty() && selected.contains(regions.labels[i]);
                Path2D target = picked ? highlight : path;
                if (x == 0 || field.mask[i - 1] == 0) line(target, x, y, x, y + 1);
                if (x + 1 == width() || field.mask[i + 1] == 0) line(target, x + 1, y, x + 1, y + 1);
                if (y == 0 || field.mask[i - width()] == 0) line(target, x, y, x + 1, y);
                if (y + 1 == height() || field.mask[i + width()] == 0) line(target, x, y + 1, x + 1, y + 1);
            }
        }
        return new MaskEdges(path, highlight);
    }

    /** Append an independent segment to an outline path. */
    private static void line(Path2D path, int x, int y, int x2, int y2) {
        path.moveTo(x, y);
        path.lineTo(x2, y2);
    }

    /** Draw fixed-screen-size ROI IDs at the cached anchors. */
    private void paintLabels(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setFont(ReviewTheme.FONT.deriveFont(java.awt.Font.BOLD, (float) (13 / zoom)));
        g.setStroke(new BasicStroke((float) (3 / zoom), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (int i = 0; i < labelAnchors.length; i++) {
            if (!showMask && !selected.contains(i + 1)) continue;
            int nearest = labelAnchors[i];
            String label = String.format(java.util.Locale.ROOT, "%04d", i + 1);
            java.awt.font.GlyphVector glyph = g.getFont().createGlyphVector(g.getFontRenderContext(), label);
            java.awt.geom.Rectangle2D bounds = glyph.getVisualBounds();
            Shape text = glyph.getOutline((float) (nearest % width() + .5 - bounds.getCenterX()),
                    (float) (nearest / width() + .5 - bounds.getCenterY()));
            g.setColor(new Color(0x071016));
            g.draw(text);
            g.setColor(selected.contains(i + 1) ? SELECTED_ROI : new Color(0xf3f7ff));
            g.fill(text);
        }
    }

    /** Draw the brush ring or in-progress path without modifying image pixels. */
    private void paintGuides(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        boolean removing = tool == Tool.BRUSH ? erase != alt : tool == Tool.POLYGON && erase;
        float weight = (float) (1.4 / zoom);
        g.setColor(removing ? new Color(255, 183, 164) : Color.WHITE);
        g.setStroke(removing ? new BasicStroke(weight, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                10, new float[] {(float) (4 / zoom), (float) (4 / zoom)}, 0) : new BasicStroke(weight));
        if (tool == Tool.BRUSH && pointer != null && inside(pointer)) {
            g.draw(new Ellipse2D.Double(pointer.x - diameter / 2.0, pointer.y - diameter / 2.0, diameter, diameter));
        } else if (!vertices.isEmpty()) {
            Path2D guide = path();
            if (pointer != null && down == null) guide.lineTo(pointer.x, pointer.y);
            g.draw(guide);
        }
    }

    /** Convert current vertices to an open path in source coordinates. */
    private Path2D.Double path() {
        Path2D.Double result = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        result.moveTo(vertices.get(0).x, vertices.get(0).y);
        for (int i = 1; i < vertices.size(); i++) result.lineTo(vertices.get(i).x, vertices.get(i).y);
        return result;
    }

    /** Start the current tool gesture or select the ROI under the pointer. */
    private void pressed(MouseEvent e) {
        if (busy || field == null || missingPreview()) return;
        requestFocusInWindow();
        if (!SwingUtilities.isLeftMouseButton(e) && !SwingUtilities.isMiddleMouseButton(e)) return;
        pointer = at(e.getPoint());
        alt = e.isAltDown();
        down = e.getPoint();
        last = pointer;
        if (view != View.SOURCE || tool == Tool.PAN || SwingUtilities.isMiddleMouseButton(e)) {
            panOrigin = e.getPoint();
            setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
        } else if (!inside(pointer)) {
            down = null;
        } else if (tool == Tool.BRUSH) {
            strokeBefore = field.mask.clone();
            brush(pointer, pointer);
        } else if (tool == Tool.SELECT) {
            if (!showMask) return;
            int id = regions.labels[(int) pointer.y * width() + (int) pointer.x];
            if (!(e.isShiftDown() || e.isControlDown() || e.isMetaDown())) selected.clear();
            if (id > 0 && !selected.add(id)) selected.remove(id);
            listener.selectionChanged(selected);
            renderMask();
        } else {
            draggingPath = false;
            if (!vertices.isEmpty() && tool == Tool.POLYGON && vertices.size() >= 3
                    && vertices.get(0).distance(pointer) * zoom <= 10) {
                finishPath();
                down = null;
            } else if (tool == Tool.SPLIT && e.getClickCount() == 2 && vertices.size() >= 2) {
                finishPath();
                down = null;
            }
        }
        repaint();
    }

    /** Update the cursor, pan, brush stroke, or freehand path from pointer movement. */
    private void moved(MouseEvent e, boolean dragging) {
        if (field == null || missingPreview()) return;
        alt = e.isAltDown();
        if (dragging && panOrigin != null) {
            panX += e.getX() - panOrigin.x;
            panY += e.getY() - panOrigin.y;
            panOrigin = e.getPoint();
            clampPan();
        }
        pointer = at(e.getPoint());
        if (dragging && strokeBefore != null) {
            brush(last, pointer);
            last = pointer;
        } else if (dragging && down != null && view == View.SOURCE && (tool == Tool.POLYGON || tool == Tool.SPLIT)) {
            if (!draggingPath && down.distance(e.getPoint()) >= 3) {
                vertices.add(at(down));
                draggingPath = true;
            }
            if (draggingPath && vertices.get(vertices.size() - 1).distance(pointer) >= .5) vertices.add(pointer);
        }
        if (inside(pointer)) {
            int x = (int) pointer.x;
            int y = (int) pointer.y;
            String sampleName = view == View.GRADIENT ? "gradient" : view == View.PROBABILITY ? "probability" : "intensity";
            String pixel = "x " + x + ", y " + y;
            if (view != View.MASK) pixel += String.format(java.util.Locale.ROOT, " · %s %.6g",
                    sampleName, currentSamples().getf(x, y));
            listener.status(pixel);
        } else listener.status("");
        repaint();
    }

    /** Commit a completed brush stroke or append a path endpoint. */
    private void released(MouseEvent e) {
        if (field == null) return;
        if (strokeBefore != null) {
            byte[] previous = strokeBefore;
            strokeBefore = null;
            listener.changed(previous, "Brush");
        } else if (panOrigin == null && down != null && view == View.SOURCE
                && (tool == Tool.POLYGON || tool == Tool.SPLIT)) {
            Point2D.Double end = at(e.getPoint());
            if (vertices.isEmpty() || vertices.get(vertices.size() - 1).distance(end) >= .1) vertices.add(end);
        }
        panOrigin = null;
        down = null;
        setCursor(Cursor.getDefaultCursor());
        repaint();
    }

    /** Refresh the temporary Alt or Option reversal for Brush. */
    void modifier(boolean pressed) {
        alt = pressed;
        repaint();
    }

    /** Zoom at the cursor with Alt or Option, or pan at the current scale. */
    private void wheel(MouseWheelEvent e) {
        if (field == null || missingPreview() || busy || down != null) return;
        if (e.isAltDown()) {
            zoomAt(zoom * Math.pow(1.12, -e.getPreciseWheelRotation()), e.getPoint());
            alt = true;
        } else if (e.isShiftDown()) {
            panX -= e.getPreciseWheelRotation() * 24;
        } else {
            panY -= e.getPreciseWheelRotation() * 24;
        }
        clampPan();
        pointer = at(e.getPoint());
        e.consume();
        repaint();
    }

    /** Rasterize the swept circular brush into the byte mask and refresh its changed rectangle. */
    private void brush(Point2D.Double a, Point2D.Double b) {
        double radius = diameter / 2.0;
        int x0 = Math.max(0, (int) Math.floor(Math.min(a.x, b.x) - radius));
        int y0 = Math.max(0, (int) Math.floor(Math.min(a.y, b.y) - radius));
        int x1 = Math.min(width(), (int) Math.ceil(Math.max(a.x, b.x) + radius));
        int y1 = Math.min(height(), (int) Math.ceil(Math.max(a.y, b.y) + radius));
        byte value = (byte) (erase != alt ? 0 : 255);
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                if (Line2D.ptSegDistSq(a.x, a.y, b.x, b.y, x + .5, y + .5) <= radius * radius) {
                    field.mask[y * width() + x] = value;
                }
            }
        }
        cachedEdges = null;
        updateMaskRaster(x0, y0, x1, y1);
    }

    /** Clear an incomplete path and report whether any vertices were discarded. */
    boolean cancelPath() {
        boolean hadPath = !vertices.isEmpty();
        vertices.clear();
        down = null;
        repaint();
        return hadPath;
    }

    /** Apply the current closed polygon or open split and notify the window of the edit. */
    void finishPath() {
        if (field == null || view != View.SOURCE || busy) return;
        if (tool == Tool.SPLIT && vertices.size() >= 2) {
            byte[] before = field.mask;
            field.mask = regions.split(before, path());
            if (before == field.mask) listener.message("Draw the line all the way across a region.");
            else listener.changed(before, "Split");
            cancelPath();
        } else if (tool == Tool.POLYGON && vertices.size() >= 3) {
            byte[] before = field.mask.clone();
            Path2D shape = path();
            shape.closePath();
            java.awt.Rectangle bounds = shape.getBounds().intersection(new java.awt.Rectangle(width(), height()));
            byte value = (byte) (erase ? 0 : 255);
            for (int y = bounds.y; y < bounds.y + bounds.height; y++) {
                for (int x = bounds.x; x < bounds.x + bounds.width; x++) {
                    if (shape.contains(x + .5, y + .5)) field.mask[y * width() + x] = value;
                }
            }
            listener.changed(before, erase ? "Erase polygon" : "Add polygon");
            cancelPath();
        }
    }
}
