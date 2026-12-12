package com.will.mechanoquant;

import ij.IJ;
import ij.ImagePlus;
import ij.Prefs;
import ij.plugin.PlugIn;
import ij.process.ImageProcessor;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

/**
 * Standalone entry point for the Classical review prototype.
 * The window owns the field list and schedules import, segmentation, and export.
 * ReviewCanvas owns rendering and hit testing. ReviewFiles adapts the existing
 * ImageJ pipeline and batch measurement types to the review field list.
 * OnnxUnet is optional and processes original image samples when its model
 * resource and runtime are installed.
 */
public final class MechanoQuantReviewPrototype implements PlugIn {
    /** Start the standalone review window on Swing's event-dispatch thread. */
    @Override public void run(String arg) {
        SwingUtilities.invokeLater(() -> new Window().setVisible(true));
    }

    private static final String MODEL_RESOURCE = "/com/will/mechanoquant/model/mechanoquant.onnx";

    /**
     * Discover the model in a resource JAR on Fiji's classpath. Accept an explicit file override
     * for development and let Fiji resolve ONNX Runtime on the same classpath.
     */
    private static URL findOnnxModel() {
        String override = System.getProperty("mechanoquant.onnx.model", "").trim();
        URL model = MechanoQuantReviewPrototype.class.getResource(MODEL_RESOURCE);
        if (!override.isEmpty()) {
            try {
                Path path = Paths.get(override);
                if (!Files.isRegularFile(path) || !Files.isReadable(path)) {
                    IJ.log("MechanoQuant could not read the specified ONNX model: " + path);
                    return null;
                }
                model = path.toUri().toURL();
            } catch (MalformedURLException | java.nio.file.InvalidPathException error) {
                IJ.log("MechanoQuant could not resolve the specified ONNX model: " + override);
                return null;
            }
        }
        if (model == null) return null;
        try {
            Class.forName("ai.onnxruntime.OrtEnvironment", false, MechanoQuantReviewPrototype.class.getClassLoader());
            return model;
        } catch (ClassNotFoundException | LinkageError unavailable) {
            IJ.log("MechanoQuant U-Net requires the ONNX Runtime JAR in Fiji's jars folder. Restart Fiji after adding it.");
            return null;
        }
    }

    /** Own the Swing controls and coordinate edits, fields, and background work. */
    private static final class Window extends JFrame implements ReviewCanvas.Listener {
        private static final Color PANEL = ReviewTheme.PANEL;
        private static final Color TEXT = ReviewTheme.TEXT;
        private static final Color BLUE = ReviewTheme.ACCENT;
        private final JTabbedPane tabs = new JTabbedPane();
        private final JLabel status = new JLabel("No image loaded");
        private final JLabel fieldCount = new JLabel("0");
        private final JLabel roiCount = new JLabel("0");
        private final JLabel coordinates = new JLabel();
        private final ReviewTheme.Hint hint = new ReviewTheme.Hint();
        private final ReviewCanvas canvas = new ReviewCanvas(this);
        private final JComboBox<ReviewFiles.Layout> layout = new JComboBox<>(new ReviewFiles.Layout[]{ReviewFiles.Layout.FILES, ReviewFiles.Layout.SERIES, ReviewFiles.Layout.STACK});
        private final FileColumn ricm = new FileColumn("RICM");
        private final FileColumn measurements = new FileColumn("Measurement");
        private final FileColumn masks = new FileColumn("Masks");
        private final JButton apply = button("Apply and review", this::loadInputs);
        private final DefaultListModel<ReviewField> fieldModel = new DefaultListModel<ReviewField>();
        private final JList<ReviewField> fieldList = new JList<ReviewField>(fieldModel);
        private final DefaultListModel<String> roiModel = new DefaultListModel<String>();
        private final JList<String> roiList = new JList<String>(roiModel);
        private final JSpinner minimumArea = areaField(Integer.MAX_VALUE);
        private final JCheckBox watershed = check("Watershed", false);
        private final JCheckBox border = check("Exclude border regions", false);
        private final JSlider cutoff = new JSlider(0, 1000, 500);
        private final JLabel cutoffValue = new JLabel("—");
        private final JLabel pending = new JLabel(" ");
        private final JButton runCurrent = button("Segment", () -> runSegmentation(false));
        private final JButton runAll = button("Segment all", () -> runSegmentation(true));
        private final URL localOnnxModel = findOnnxModel();
        private final JComboBox<String> segmentationMode = new JComboBox<>(
                localOnnxModel == null ? new String[]{"Classical"} : new String[]{"Classical", "U-Net"});
        private static final int SIDEBAR_WIDTH = 260;
        private final JPanel classicalSettings = column();
        private final JPanel unetSettings = column();
        private final JButton optionsToggle = new JButton("▸ Options");
        private final JPanel classicalOptions = column();
        private final JPanel unetOptions = column();
        private final JSlider probability = new JSlider(0, 100, 50);
        private final JLabel probabilityValue = new JLabel("0.50");
        private final JSpinner unetArea = areaField(16777216);
        private final JCheckBox gapRepair = check("Repair gaps", false);
        private final JCheckBox fillPockets = check("Fill enclosed pockets", false);
        private final JCheckBox frameRepair = check("Repair frame openings", false);
        private final JCheckBox notchRepair = check("Repair cell notches", false);
        private final JCheckBox unetWatershed = check("Watershed", false);
        private final JCheckBox unetExcludeBorder = check("Exclude border regions", false);
        private final JButton auto = button("Auto", this::automaticThreshold);
        private final JButton probabilityAuto = button("Auto", this::resetProbabilityCutoff);
        private final JButton undoButton = button("Undo", () -> undo(false));
        private final JButton redoButton = button("Redo", () -> undo(true));
        private final JButton delete = button("Delete", this::deleteSelection);
        private final JButton merge = button("Merge", this::mergeSelection);
        private final JToggleButton add = toggle("Add", true);
        private final JToggleButton erase = toggle("Erase", false);
        private final JPanel operations = row(add, erase);
        private final JSlider diameter = new JSlider(1, 160, 24);
        private final JLabel diameterValue = new JLabel("24 px");
        private final JPopupMenu brushPopup = new JPopupMenu();
        private final JToggleButton brushSettings = toggle("▾", false);
        private final JPopupMenu polygonPopup = new JPopupMenu();
        private final JToggleButton polygonSettings = toggle("▾", false);
        private final JToggleButton autoFit = toggle("Auto", true);
        private final JComboBox<String> view = new JComboBox<String>(new String[] {"Source", "Gradient + threshold", "Mask"});
        private final JPanel overlay = column();
        private final JCheckBox show = check("Show mask", true);
        private final JCheckBox outlines = check("Show mask outline", true);
        private final JCheckBox labels = check("Show ROI labels", false);
        private final JCheckBox showThreshold = check("Show threshold", true);
        private final JSlider displayLow = new JSlider(0, 1000, 0);
        private final JSlider displayHigh = new JSlider(0, 1000, 1000);
        private final JLabel lowValue = new JLabel();
        private final JLabel highValue = new JLabel();
        private final JSlider zoom = new JSlider(2, 800, 100);
        private final JLabel zoomValue = new JLabel("100%");
        private final JButton labelColor = button("", this::openColorPopup);
        private JPopupMenu colorPopup;
        private final Histogram histogram = new Histogram();
        private final JPanel displayControls = column();
        private final JCheckBox saveMasks = check("Binary masks (.tif)", true);
        private final JCheckBox saveRois = check("ImageJ ROI sets (.zip)", false);
        private final JCheckBox saveOverlays = check("Overlay previews (.png)", false);
        private final JCheckBox saveMeasurements = check("Measurements (.csv)", false);
        private final JCheckBox saveHistory = check("Processing history (.csv)", false);
        private final JCheckBox perImageFolder = check("New folder per image", false);
        private final JCheckBox perTypeFolder = check("New folder per output type", false);
        private final JCheckBox combinedMeasurements = check("Include combined measurements CSV", true);
        // Keep these uncommitted input rows independent from the fields already open in Review.
        private final JPanel pairingRows = column();
        private final JButton folder = button("Save to folder", this::export);
        private final JButton preview = button("Preview measurements", this::previewMeasurements);
        private final JLabel previewStatus = new JLabel(" ");
        private final DefaultTableModel previewModel = new DefaultTableModel(ReviewFiles.MEASUREMENT_HEADINGS, 0) {
            /** Keep the measurement preview read-only. */
            @Override public boolean isCellEditable(int row, int column) { return false; }
        };
        private final JTable previewTable = new JTable(previewModel);
        private final JScrollPane previewScroll = new JScrollPane(previewTable);
        private boolean hasPreview;
        private String workflowMessage = "";
        private final EnumMap<ReviewCanvas.Tool, JToggleButton> toolButtons = new EnumMap<>(ReviewCanvas.Tool.class);
        private List<ReviewField> fields = new ArrayList<ReviewField>();
        private ReviewField active;
        private final Deque<Edit> undo = new ArrayDeque<Edit>();
        private final Deque<Edit> redo = new ArrayDeque<Edit>();
        private boolean syncing;
        private boolean syncingRois;
        private boolean syncingZoom;
        private boolean busy;

        /**
         * Build the Inputs, Review, and Export tabs, then wire their controls to the field and
         * canvas state.
         */
        Window() {
            super("MechanoQuant Review — Classical Prototype");
            setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
            addWindowListener(new WindowAdapter() {
                /** Confirm discard if needed and release the open fields before closing. */
                @Override public void windowClosing(WindowEvent event) {
                    if (busy || !confirmDiscard()) return;
                    ReviewFiles.close(fields);
                    dispose();
                }
                /** Clear temporary modifier state when the window loses activation. */
                @Override public void windowDeactivated(WindowEvent event) { canvas.modifier(false); }
            });
            tabs.addTab("Inputs", inputs());
            tabs.addTab("Review", review());
            tabs.addTab("Export", exportPanel());
            JPanel content = new JPanel(new BorderLayout());
            JLabel title = section("MechanoQuant");
            Package pluginPackage = MechanoQuantReviewPrototype.class.getPackage();
            String version = pluginPackage == null ? null : pluginPackage.getImplementationVersion();
            JLabel release = section(version == null ? "" : "v" + version);
            ReviewTheme.muted(release);
            JPanel header = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            header.add(title);
            header.add(release);
            header.setBorder(new javax.swing.border.CompoundBorder(
                    BorderFactory.createMatteBorder(0, 0, 1, 0, ReviewTheme.LINE), new EmptyBorder(13, 18, 13, 18)));
            content.add(header, BorderLayout.NORTH);
            content.add(tabs, BorderLayout.CENTER);
            JPanel footer = new JPanel(new BorderLayout(12, 0));
            footer.setBorder(new javax.swing.border.CompoundBorder(
                    BorderFactory.createMatteBorder(1, 0, 0, 0, ReviewTheme.LINE), new EmptyBorder(12, 18, 12, 18)));
            ReviewTheme.muted(status);
            ReviewTheme.muted(coordinates);
            footer.add(status, BorderLayout.CENTER);
            footer.add(coordinates, BorderLayout.EAST);
            content.add(footer, BorderLayout.SOUTH);
            // Native live resize can expose newly uncovered window pixels before Swing lays out the sidebar.
            setBackground(ReviewTheme.PANEL);
            getRootPane().setBackground(ReviewTheme.PANEL);
            getRootPane().setOpaque(true);
            setContentPane(content);
            wireInputs();
            wireReview();
            wireKeys();
            ReviewTheme.primary(apply);
            ReviewTheme.primary(folder);
            ReviewTheme.apply(content);
            optionsToggle.setBorder(new EmptyBorder(7, 9, 7, 9));
            optionsToggle.setMaximumSize(new Dimension(Integer.MAX_VALUE, optionsToggle.getPreferredSize().height));
            for (JToggleButton settings : new JToggleButton[]{brushSettings, polygonSettings}) {
                settings.setBorder(new EmptyBorder(8, 5, 8, 5));
                // Let the chevron toggle its popup before Swing handles outside clicks.
                settings.putClientProperty("doNotCancelPopup", segmentationMode.getClientProperty("doNotCancelPopup"));
            }
            labelColor.putClientProperty("doNotCancelPopup", segmentationMode.getClientProperty("doNotCancelPopup"));
            title.setFont(ReviewTheme.FONT.deriveFont(Font.BOLD, 19f));
            release.setFont(title.getFont());
            pending.setForeground(ReviewTheme.PENDING);
            pending.setFont(ReviewTheme.FONT.deriveFont(13f));
            status.setFont(ReviewTheme.FONT.deriveFont(13f));
            coordinates.setFont(ReviewTheme.FONT.deriveFont(13f));
            labelColor.setIcon(new Swatch());
            labelColor.setBorder(new EmptyBorder(5, 5, 5, 5));
            labelColor.setPreferredSize(new Dimension(34, 27));
            labelColor.getAccessibleContext().setAccessibleName("Label color");
            labelColor.setToolTipText("Label color");
            // Center the initial window in the usable screen area, excluding the menu bar and Dock.
            Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
            int width = Math.min(1450, screen.width);
            int height = Math.min(1000, screen.height);
            setMinimumSize(new Dimension(Math.min(850, width), Math.min(560, height)));
            setBounds(screen.x + (screen.width - width) / 2, screen.y + (screen.height - height) / 2,
                    width, height);
            syncControls();
        }

        /**
         * Build input selectors for the source layout, measurement data, and optional existing
         * masks.
         */
        private JPanel inputs() {
            JPanel panel = new JPanel(new BorderLayout(0, 16));
            panel.setBorder(new EmptyBorder(20, 20, 20, 20));
            ReviewTheme.workflowSurface(panel);
            JPanel header = column();
            header.setBorder(new EmptyBorder(0, 0, 0, 0));
            ReviewTheme.workflowSurface(header);
            JPanel title = new JPanel(new BorderLayout());
            ReviewTheme.workflowSurface(title);
            JLabel heading = new JLabel("Pair inputs");
            ReviewTheme.workflowTitle(heading);
            ReviewTheme.heading(apply);
            title.add(heading, BorderLayout.WEST);
            title.add(apply, BorderLayout.EAST);
            header.add(title);
            JPanel modeRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            ReviewTheme.workflowSurface(modeRow);
            JLabel modeLabel = new JLabel("Input mode");
            modeLabel.setBorder(new EmptyBorder(0, 0, 0, 8));
            modeLabel.setLabelFor(layout);
            modeRow.add(modeLabel);
            modeRow.add(layout);
            header.add(modeRow);
            header.add(Box.createVerticalStrut(16));
            JLabel instructions = new JLabel("Files pair by row. Use the arrows to reorder each list independently.");
            ReviewTheme.muted(instructions);
            header.add(instructions);
            panel.add(header, BorderLayout.NORTH);
            pairingRows.setBorder(new EmptyBorder(0, 0, 0, 0));
            ReviewTheme.workflowSurface(pairingRows);
            JScrollPane table = scroll(pairingRows);
            ReviewTheme.workflowSurface(table.getViewport());
            panel.add(table, BorderLayout.CENTER);
            return panel;
        }

        /** Lay out review settings, editing tools, the canvas, and display controls. */
        private JPanel review() {
            JPanel panel = new JPanel(new BorderLayout());
            JPanel left = new JPanel(new BorderLayout());
            left.setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, ReviewTheme.LINE));
            left.setPreferredSize(new Dimension(SIDEBAR_WIDTH, 30));
            JPanel controls = column();
            controls.add(sectionRow("Images", fieldCount));
            controls.add(Box.createVerticalStrut(6));
            controls.add(listPane(fieldList, 128));
            controls.add(Box.createVerticalStrut(19));
            controls.add(section("Segmentation"));
            controls.add(labeled("Mode", segmentationMode));
            // The containing sidebar already supplies the outer padding.
            JPanel postprocessing = column();
            for (JPanel group : new JPanel[]{classicalSettings, unetSettings, classicalOptions, unetOptions, postprocessing}) {
                group.setBorder(BorderFactory.createEmptyBorder());
            }
            classicalSettings.add(cutoffRow("Gradient cutoff", cutoffValue, cutoff, auto));
            classicalOptions.add(watershed);
            classicalOptions.add(border);
            classicalOptions.add(labeled("Minimum area (px²)", minimumArea));
            unetSettings.add(cutoffRow("Probability cutoff", probabilityValue, probability, probabilityAuto));
            for (JCheckBox option : new JCheckBox[]{gapRepair, fillPockets, frameRepair, notchRepair,
                    unetWatershed, unetExcludeBorder}) unetOptions.add(option);
            unetOptions.add(labeled("Minimum area (px²)", unetArea));
            controls.add(classicalSettings);
            controls.add(unetSettings);
            postprocessing.add(classicalOptions);
            postprocessing.add(unetOptions);
            unetOptions.setVisible(false);
            postprocessing.setVisible(false);
            optionsToggle.setHorizontalAlignment(SwingConstants.LEFT);
            optionsToggle.getAccessibleContext().setAccessibleName("Options");
            optionsToggle.getAccessibleContext().setAccessibleDescription("Expand post-processing options");
            optionsToggle.addActionListener(event -> {
                boolean expanded = !postprocessing.isVisible();
                optionsToggle.setText(expanded ? "▾ Options" : "▸ Options");
                optionsToggle.getAccessibleContext().setAccessibleDescription(
                        expanded ? "Collapse post-processing options" : "Expand post-processing options");
                postprocessing.setVisible(expanded);
            });
            controls.add(Box.createVerticalStrut(8));
            controls.add(optionsToggle);
            postprocessing.setBorder(new EmptyBorder(6, 0, 0, 0));
            controls.add(postprocessing);
            controls.add(Box.createVerticalStrut(8));
            controls.add(alignedRow(runCurrent, runAll));
            controls.add(Box.createVerticalStrut(5));
            controls.add(pending);
            controls.add(Box.createVerticalStrut(17));
            controls.add(sectionRow("ROIs", roiCount));
            controls.add(Box.createVerticalStrut(6));
            controls.add(listPane(roiList, 128));
            left.add(scroll(controls), BorderLayout.CENTER);
            left.add(hint, BorderLayout.SOUTH);
            panel.add(left, BorderLayout.WEST);

            JPanel middle = new JPanel(new BorderLayout());
            JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 3));
            for (ReviewCanvas.Tool tool : ReviewCanvas.Tool.values()) {
                if (tool == ReviewCanvas.Tool.SELECT) continue;
                String label = tool.name().substring(0, 1) + tool.name().substring(1).toLowerCase(Locale.ROOT);
                JToggleButton toggle = toggle(label, false);
                toolButtons.put(tool, toggle);
                if (tool == ReviewCanvas.Tool.BRUSH || tool == ReviewCanvas.Tool.POLYGON) {
                    boolean brush = tool == ReviewCanvas.Tool.BRUSH;
                    JToggleButton settings = brush ? brushSettings : polygonSettings;
                    JPopupMenu popup = brush ? brushPopup : polygonPopup;
                    JPanel splitButton = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
                    splitButton.add(toggle);
                    splitButton.add(settings);
                    toolbar.add(splitButton);
                    settings.setToolTipText(label + " settings");
                    settings.getAccessibleContext().setAccessibleName(label + " settings");
                    settings.addActionListener(event -> {
                        if (canvas.tool != tool) canvas.setTool(tool);
                        syncControls();
                        if (popup.isVisible()) {
                            popup.setVisible(false);
                        } else {
                            // Both tools share the current Add/Erase mode and button group.
                            JPanel options = (JPanel) popup.getComponent(0);
                            options.add(operations, BorderLayout.NORTH);
                            showReviewPopup(popup, splitButton, false);
                        }
                    });
                } else {
                    toolbar.add(toggle);
                }
                toggle.addActionListener(event -> {
                    canvas.setTool(canvas.tool == tool ? ReviewCanvas.Tool.SELECT : tool);
                    syncControls();
                });
            }
            ButtonGroup mode = new ButtonGroup();
            mode.add(add);
            mode.add(erase);
            JPanel diameterControl = new JPanel(new BorderLayout(0, 4));
            diameterControl.add(sectionRow("Diameter", diameterValue), BorderLayout.NORTH);
            diameter.setPreferredSize(new Dimension(156, 20));
            diameterControl.add(diameter, BorderLayout.SOUTH);
            for (JPopupMenu popup : new JPopupMenu[]{brushPopup, polygonPopup}) {
                JPanel options = new JPanel(new BorderLayout(0, 6));
                options.setBorder(new EmptyBorder(8, 8, 8, 8));
                if (popup == brushPopup) {
                    options.add(operations, BorderLayout.NORTH);
                    options.add(diameterControl, BorderLayout.CENTER);
                }
                popup.add(options);
                styleReviewPopup(popup);
            }
            JPanel actions = row(delete, merge, new JSeparator(SwingConstants.VERTICAL), undoButton, redoButton);
            ((FlowLayout) actions.getLayout()).setAlignment(FlowLayout.RIGHT);
            middle.add(new ReviewTheme.ToolStrip(toolbar, actions), BorderLayout.NORTH);
            middle.add(canvas, BorderLayout.CENTER);
            panel.add(middle, BorderLayout.CENTER);

            JPanel right = column();
            right.add(labeled("View", view));
            right.add(Box.createVerticalStrut(10));
            right.add(sectionRow("Zoom", zoomValue));
            right.add(zoom);
            autoFit.addActionListener(event -> {
                canvas.autoFit = autoFit.isSelected();
                if (canvas.autoFit) canvas.fit();
            });
            right.add(alignedRow(autoFit, button("Fit", canvas::fit), button("100%", canvas::actualSize)));
            right.add(Box.createVerticalStrut(18));
            displayControls.setBorder(new EmptyBorder(0, 0, 0, 0));
            displayControls.add(section("Display limits"));
            displayControls.add(Box.createVerticalStrut(6));
            displayControls.add(histogram);
            displayControls.add(Box.createVerticalStrut(4));
            JPanel limits = new JPanel(new BorderLayout());
            ReviewTheme.muted(lowValue);
            ReviewTheme.muted(highValue);
            limits.add(lowValue, BorderLayout.WEST);
            limits.add(highValue, BorderLayout.EAST);
            limits.setMaximumSize(new Dimension(Integer.MAX_VALUE, 23));
            displayControls.add(limits);
            displayControls.add(new ReviewTheme.RangeControl(displayLow.getModel(), displayHigh.getModel()));
            displayControls.add(Box.createVerticalStrut(4));
            displayControls.add(alignedRow(button("Auto", () -> adjustDisplay(true)), button("Reset", () -> adjustDisplay(false))));
            displayControls.add(showThreshold);
            right.add(displayControls);
            show.addActionListener(event -> {
                canvas.showMask = show.isSelected();
                canvas.renderMask();
                syncControls();
            });
            outlines.addActionListener(event -> { canvas.outlines = outlines.isSelected(); canvas.repaint(); });
            labels.addActionListener(event -> { canvas.roiLabels = labels.isSelected(); canvas.repaint(); });
            JSlider opacity = new JSlider(0, 100, 42);
            JLabel opacityValue = new JLabel("42%");
            opacity.addChangeListener(event -> {
                canvas.opacity = opacity.getValue() / 100f;
                opacityValue.setText(opacity.getValue() + "%");
                canvas.renderMask();
            });
            overlay.setBorder(new EmptyBorder(18, 0, 0, 0));
            overlay.add(section("Overlay"));
            overlay.add(Box.createVerticalStrut(5));
            JPanel colorRow = new JPanel(new BorderLayout(4, 0));
            colorRow.add(new JLabel("Label color"), BorderLayout.WEST);
            colorRow.add(labelColor, BorderLayout.EAST);
            colorRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 37));
            overlay.add(colorRow);
            overlay.add(Box.createVerticalStrut(5));
            overlay.add(sectionRow("Mask opacity", opacityValue));
            overlay.add(opacity);
            overlay.add(show);
            overlay.add(outlines);
            overlay.add(labels);
            right.add(overlay);
            JScrollPane viewScroll = scroll(right);
            viewScroll.setBorder(BorderFactory.createMatteBorder(0, 1, 0, 0, ReviewTheme.LINE));
            viewScroll.setPreferredSize(new Dimension(SIDEBAR_WIDTH, 30));
            panel.add(viewScroll, BorderLayout.EAST);
            return panel;
        }

        /** Build all-field export controls, destination grouping, and the measurement preview. */
        private JPanel exportPanel() {
            JPanel outer = new JPanel(new BorderLayout());
            outer.setBorder(new EmptyBorder(20, 20, 20, 20));
            ReviewTheme.workflowSurface(outer);
            JPanel panel = column();
            panel.setBorder(new EmptyBorder(0, 0, 0, 0));
            ReviewTheme.workflowSurface(panel);
            panel.add(section("Save files"));
            panel.add(Box.createVerticalStrut(5));
            panel.add(saveMasks);
            panel.add(saveRois);
            panel.add(saveOverlays);
            panel.add(saveMeasurements);
            panel.add(saveHistory);
            panel.add(Box.createVerticalStrut(12));
            panel.add(perImageFolder);
            panel.add(perTypeFolder);
            panel.add(combinedMeasurements);
            combinedMeasurements.setEnabled(false);
            perImageFolder.addActionListener(event -> perTypeFolder.setVisible(!perImageFolder.isSelected()));
            saveMeasurements.addActionListener(event -> combinedMeasurements.setEnabled(saveMeasurements.isSelected()));
            panel.add(Box.createVerticalStrut(12));
            ReviewTheme.heading(folder);
            JPanel exportActions = alignedRow(preview, folder);
            ReviewTheme.workflowSurface(exportActions);
            panel.add(exportActions);
            ReviewTheme.muted(previewStatus);
            panel.add(previewStatus);
            outer.add(panel, BorderLayout.NORTH);
            previewTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
            previewScroll.setBorder(BorderFactory.createLineBorder(ReviewTheme.LINE));
            ReviewTheme.workflowSurface(previewScroll.getViewport());
            previewScroll.setVisible(false);
            outer.add(previewScroll, BorderLayout.CENTER);
            return outer;
        }

        /** Keep review popups in the dark Swing window during their first paint. */
        private void showReviewPopup(JPopupMenu popup, JComponent anchor, boolean alignRight) {
            JLayeredPane layers = getLayeredPane();
            Point origin = SwingUtilities.convertPoint(anchor, 0, 0, layers);
            Dimension size = popup.getPreferredSize();
            int idealX = alignRight ? origin.x + anchor.getWidth() - size.width : origin.x;
            int x = Math.max(0, Math.min(idealX, layers.getWidth() - size.width));
            int below = origin.y + anchor.getHeight() + 3;
            int y = below + size.height <= layers.getHeight() ? below
                    : Math.max(0, origin.y - size.height - 3);
            popup.show(anchor, x - origin.x, y - origin.y);
        }

        /**
         * Style the popup locally and use an in-window Swing surface to avoid the translucent
         * native popup window.
         */
        private void styleReviewPopup(JPopupMenu popup) {
            // Aqua's shared factory forces separate translucent windows. Use the
            // regular Swing factory for these in-window popups only.
            popup.setUI(new javax.swing.plaf.basic.BasicPopupMenuUI() {
                private final PopupFactory factory = new PopupFactory();
                /** Open this in-window popup through the local Swing popup factory. */
                @Override public Popup getPopup(JPopupMenu menu, int x, int y) {
                    return factory.getPopup(menu.getInvoker(), menu, x, y);
                }
            });
            ReviewTheme.apply(popup);
            popup.setOpaque(true);
            popup.setLightWeightPopupEnabled(true);
            popup.setBorder(BorderFactory.createLineBorder(ReviewTheme.BORDER));
        }

        /**
         * Toggle the overlay color picker below its button and initialize it from the current
         * swatch.
         */
        private void openColorPopup() {
            if (colorPopup != null && colorPopup.isVisible()) {
                colorPopup.setVisible(false);
                return;
            }
            colorPopup = new JPopupMenu();
            colorPopup.add(new ReviewColorPicker(canvas.color, this::chooseColor));
            styleReviewPopup(colorPopup);
            showReviewPopup(colorPopup, labelColor, true);
        }

        /** Apply the new tint to the display layers without changing binary mask membership. */
        private void chooseColor(Color chosen) {
            canvas.color = chosen;
            canvas.renderMask();
            labelColor.repaint();
        }

        /** Display the current label tint in the overlay controls. */
        private final class Swatch implements Icon {
            /** Draw the overlay swatch using the label color and popup palette. */
            @Override public int getIconWidth() { return 22; }
            @Override public int getIconHeight() { return 13; }
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                new ColorIcon(canvas.color).paintIcon(c, g, x, y);
            }
        }

        private static final class ColorIcon implements Icon {
            final Color color;
            /** Store the color used when painting the swatch. */
            ColorIcon(Color color) { this.color = color; }
            /** Draw the overlay swatch using the label color and popup palette. */
            @Override public int getIconWidth() { return 22; }
            @Override public int getIconHeight() { return 13; }
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                g.setColor(color); g.fillRect(x, y, 22, 13);
                g.setColor(ReviewTheme.BORDER); g.drawRect(x, y, 21, 12);
            }
        }

        /** Rebuild the visible pairing table when the selected mode or any draft column changes. */
        private void wireInputs() {
            layout.addActionListener(event -> {
                for (FileColumn column : new FileColumn[]{ricm, measurements, masks}) {
                    column.files.clear();
                }
                renderPairing();
            });
            renderPairing();
        }

        /** Display paired files on a shared row with independent reorder and remove controls. */
        private void renderPairing() {
            pairingRows.removeAll();
            ReviewFiles.Layout mode = (ReviewFiles.Layout) layout.getSelectedItem();
            layout.setPrototypeDisplayValue(mode);
            String choose = mode == ReviewFiles.Layout.STACK ? "Choose stack"
                    : mode == ReviewFiles.Layout.SERIES ? "Choose series container" : "Choose files";
            FileColumn[] columns = {ricm, measurements, masks};
            JPanel heading = new JPanel(new BorderLayout(8, 0));
            heading.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 0, 1, 0, ReviewTheme.LINE), new EmptyBorder(8, 8, 8, 8)));
            JLabel fieldHeader = section("Field");
            fieldHeader.setVerticalAlignment(SwingConstants.TOP);
            fieldHeader.setPreferredSize(new Dimension(132, 24));
            heading.add(fieldHeader, BorderLayout.WEST);
            JPanel headings = new JPanel(new GridLayout(1, 3, 12, 0));
            int count = 0;
            for (FileColumn column : columns) {
                JPanel cell = new JPanel(new BorderLayout(0, 4));
                cell.add(section(column.label), BorderLayout.NORTH);
                JButton picker = pairingButton(choose, () -> {
                    column.pick(this, mode == ReviewFiles.Layout.FILES);
                    renderPairing();
                });
                ReviewTheme.heading(picker);
                cell.add(alignedRow(picker), BorderLayout.CENTER);
                headings.add(cell);
                count = Math.max(count, column.files.size());
            }
            heading.add(headings, BorderLayout.CENTER);
            pairingRows.add(heading);
            for (int index = 0; index < count; index++) {
                final int rowIndex = index;
                JPanel line = new JPanel(new BorderLayout(8, 0));
                ReviewTheme.workflowSurface(line);
                line.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createMatteBorder(0, 0, 1, 0, ReviewTheme.LINE), new EmptyBorder(9, 8, 9, 8)));
                JLabel number = new JLabel(Integer.toString(index + 1));
                number.setVerticalAlignment(SwingConstants.TOP);
                number.setPreferredSize(new Dimension(132, 24));
                line.add(number, BorderLayout.WEST);
                JPanel cells = new JPanel(new GridLayout(1, 3, 12, 0));
                for (FileColumn column : columns) {
                    JPanel cell = new JPanel(new BorderLayout(0, 5));
                    ReviewTheme.workflowSurface(cell);
                    File file = index < column.files.size() ? column.files.get(index) : null;
                    JLabel name = new JLabel(file == null ? "—" : file.getName());
                    if (file != null) name.setToolTipText(file.getPath());
                    cell.add(name, BorderLayout.NORTH);
                    if (file != null) {
                        JButton up = pairingButton("↑", () -> moveInput(column, rowIndex, -1));
                        JButton down = pairingButton("↓", () -> moveInput(column, rowIndex, 1));
                        up.setEnabled(!busy && index > 0);
                        down.setEnabled(!busy && index + 1 < count);
                        JPanel actions = alignedRow(up, down, pairingButton("Remove", () -> {
                            column.files.set(rowIndex, null);
                            while (!column.files.isEmpty() && column.files.get(column.files.size() - 1) == null)
                                column.files.remove(column.files.size() - 1);
                            renderPairing();
                        }));
                        ReviewTheme.workflowSurface(actions);
                        cell.add(actions, BorderLayout.CENTER);
                    }
                    cells.add(cell);
                }
                ReviewTheme.workflowSurface(cells);
                line.add(cells, BorderLayout.CENTER);
                pairingRows.add(line);
            }
            ReviewTheme.apply(pairingRows);
            for (Component row : pairingRows.getComponents()) {
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
            }
            pairingRows.revalidate();
            pairingRows.repaint();
            apply.setEnabled(!busy && !ricm.files.isEmpty());
        }

        /** Move a file without shifting the other input columns. */
        private void moveInput(FileColumn column, int index, int offset) {
            if (busy) return;
            int target = index + offset;
            while (column.files.size() <= target) column.files.addElement(null);
            File file = column.files.get(index);
            column.files.set(index, column.files.get(target));
            column.files.set(target, file);
            renderPairing();
        }

        /** Guard pairing actions while background work owns the input session. */
        private JButton pairingButton(String label, Runnable action) {
            JButton control = button(label, () -> { if (!busy) action.run(); });
            control.setEnabled(!busy);
            return control;
        }

        /** Connect sliders, view changes, and list selections to the canvas and active field. */
        private void wireReview() {
            fieldList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            fieldList.setCellRenderer((list, field, index, selected, focus) -> {
                boolean showSeries = field.series > 0 || fields.stream()
                        .anyMatch(other -> other != field && other.input.equals(field.input));
                String name = field.slice > 0 || showSeries ? field.name() : field.input.getName();
                JLabel label = new JLabel(name + (field.dirty ? " *" : ""));
                label.setFont(ReviewTheme.FONT);
                label.setBorder(new EmptyBorder(3, 4, 3, 4));
                label.setOpaque(true);
                label.setBackground(selected ? ReviewTheme.SELECTED : ReviewTheme.INPUT);
                label.setForeground(selected ? ReviewTheme.SELECTED_TEXT : TEXT);
                return label;
            });
            fieldList.addListSelectionListener(event -> {
                if (event.getValueIsAdjusting() || syncing || busy) return;
                ReviewField picked = fieldList.getSelectedValue();
                if (active != picked) activate(picked);
            });
            roiList.setCellRenderer(new DefaultListCellRenderer() {
                /** Render the review list item using its display label and selection state. */
                @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                        boolean selected, boolean focus) {
                    Component text = super.getListCellRendererComponent(list, value, index, selected, focus);
                    text.setEnabled(true);
                    return text;
                }
            });
            roiList.addListSelectionListener(event -> {
                if (!event.getValueIsAdjusting() && !syncingRois && !busy) {
                    canvas.changeSelection(roiList.getSelectedIndices());
                    syncControls();
                }
            });
            segmentationMode.addActionListener(event -> changeUnetSettings());
            probability.addChangeListener(event -> {
                if (syncing || active == null || busy) return;
                changeUnetSettings();
                if (active.probabilityPlane == null) return;
                if (canvas.view != ReviewCanvas.View.PROBABILITY) view.setSelectedItem("Probability");
                else canvas.renderSource();
            });
            unetArea.addChangeListener(event -> changeUnetSettings());
            for (JCheckBox option : new JCheckBox[]{gapRepair, fillPockets, frameRepair, notchRepair,
                    unetWatershed, unetExcludeBorder})
                option.addActionListener(event -> changeUnetSettings());
            watershed.addActionListener(event -> changeSettings());
            border.addActionListener(event -> changeSettings());
            minimumArea.addChangeListener(event -> changeSettings());
            cutoff.addChangeListener(event -> {
                if (syncing || active == null || busy || active.gradient == null) return;
                active.settings.cutoff = cutoff.getValue() / 1000.0;
                if (canvas.view != ReviewCanvas.View.GRADIENT) view.setSelectedIndex(1);
                refreshThreshold(false);
            });
            view.addActionListener(event -> {
                if (syncing || active == null || busy) return;
                Object selected = view.getSelectedItem();
                canvas.setView("Mask".equals(selected) ? ReviewCanvas.View.MASK
                        : "Probability".equals(selected) ? ReviewCanvas.View.PROBABILITY
                        : "Gradient + threshold".equals(selected) ? ReviewCanvas.View.GRADIENT : ReviewCanvas.View.SOURCE);
                status("");
                refreshDisplayControls();
                refreshFooter();
                syncControls();
            });
            add.addActionListener(event -> { canvas.erase = false; canvas.repaint(); });
            erase.addActionListener(event -> { canvas.erase = true; canvas.repaint(); });
            zoom.addChangeListener(event -> { if (!syncingZoom) canvas.zoomPercent(zoom.getValue()); });
            diameter.addChangeListener(event -> {
                canvas.diameter = diameter.getValue();
                diameterValue.setText(diameter.getValue() + " px");
                canvas.repaint();
            });
            displayLow.addChangeListener(event -> adjustWindowFromSliders(true));
            displayHigh.addChangeListener(event -> adjustWindowFromSliders(false));
            showThreshold.addActionListener(event -> {
                canvas.showThreshold = showThreshold.isSelected();
                canvas.renderSource();
            });
        }

        /** Register window-scoped undo, path, selection, and modifier shortcuts. */
        private void wireKeys() {
            int shortcut = Toolkit.getDefaultToolkit().getMenuShortcutKeyMask();
            bind("undo", KeyStroke.getKeyStroke(KeyEvent.VK_Z, shortcut), () -> undo(false));
            bind("redo", KeyStroke.getKeyStroke(KeyEvent.VK_Z, shortcut | InputEvent.SHIFT_DOWN_MASK), () -> undo(true));
            bind("delete", KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), this::deleteSelection);
            bind("backspace", KeyStroke.getKeyStroke(KeyEvent.VK_BACK_SPACE, 0), this::deleteSelection);
            bind("finish", KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), () -> {
                if (tabs.getSelectedIndex() == 1) canvas.finishPath();
            });
            bind("cancel", KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), () -> {
                if (!canvas.cancelPath()) clearSelection();
            });
            bind("alt-down", KeyStroke.getKeyStroke("alt pressed ALT"), () -> canvas.modifier(true));
            bind("alt-up", KeyStroke.getKeyStroke("released ALT"), () -> canvas.modifier(false));
        }

        /** Register one keystroke and Swing action on the review root pane. */
        private void bind(String name, KeyStroke key, Runnable task) {
            getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(key, name);
            getRootPane().getActionMap().put(name, new AbstractAction() {
                /** Invoke the callback registered for the shortcut. */
                @Override public void actionPerformed(ActionEvent event) { task.run(); }
            });
        }

        /**
         * Resolve source, measurement, and mask files off the UI thread, then replace the current
         * field set.
         */
        private void loadInputs() {
            if (busy || !confirmDiscard()) return;
            ReviewFiles.Layout mode = (ReviewFiles.Layout) layout.getSelectedItem();
            File[] sources = ricm.files(), paired = measurements.files();
            File[] saved = masks.files();
            work("Opening inputs…", progress -> ReviewFiles.load(mode, sources, paired, saved, 1, progress), loaded -> {
                ReviewFiles.close(fields);
                fields = loaded;
                invalidatePreview();
                syncing = true;
                fieldModel.clear();
                for (ReviewField field : fields) fieldModel.addElement(field);
                fieldList.setSelectedIndex(0);
                syncing = false;
                activate(fields.get(0));
                tabs.setSelectedIndex(1);
                setStatus("Opened " + fields.size() + " fields.");
            });
        }

        /** Load one field into the canvas and restore its settings, view state, and ROI list. */
        private void activate(ReviewField field) {
            active = field;
            if (field != null) field.settings = field.lastRun == null ? new ReviewField.Settings() : field.lastRun.copy();
            status("");
            workflowMessage = "";
            undo.clear();
            redo.clear();
            canvas.setField(field);
            restoreSettings();
            refreshROIList();
            refreshDisplayControls();
            syncControls();
        }

        /**
         * Copy an active field's draft parameters into the controls while suppressing change
         * callbacks.
         */
        private void restoreSettings() {
            if (active == null) return;
            syncing = true;
            ReviewField.Settings settings = active.settings;
            minimumArea.setValue(settings.area);
            watershed.setSelected(settings.watershed);
            border.setSelected(settings.excludeBorder);
            segmentationMode.setSelectedIndex(settings.unet ? 1 : 0);
            probability.setValue((int) Math.round(settings.probability * 100));
            gapRepair.setSelected(settings.gapRepair);
            fillPockets.setSelected(settings.fillPockets);
            frameRepair.setSelected(settings.frameRepair);
            notchRepair.setSelected(settings.notchRepair);
            unetArea.setValue(settings.unetArea);
            unetWatershed.setSelected(settings.unetWatershed);
            unetExcludeBorder.setSelected(settings.unetExcludeBorder);
            syncSegmentationMode(settings.unet);
            syncing = false;
            refreshThreshold(true);
        }

        /** Save U-Net draft controls and switch view choices without modifying the editable mask. */
        private void changeUnetSettings() {
            if (syncing || active == null || busy) return;
            ReviewField.Settings settings = active.settings;
            boolean wasUnet = settings.unet;
            settings.unet = segmentationMode.getSelectedIndex() == 1;
            settings.probability = probability.getValue() / 100.0;
            settings.gapRepair = gapRepair.isSelected();
            settings.fillPockets = fillPockets.isSelected();
            settings.frameRepair = frameRepair.isSelected();
            settings.notchRepair = notchRepair.isSelected();
            settings.unetArea = (Integer) unetArea.getValue();
            settings.areaFilter = settings.unetArea > 0;
            settings.unetWatershed = unetWatershed.isSelected();
            settings.unetExcludeBorder = unetExcludeBorder.isSelected();
            if (wasUnet != settings.unet) {
                syncing = true;
                syncSegmentationMode(settings.unet);
                syncing = false;
                refreshDisplayControls();
                refreshFooter();
            }
            syncControls();
        }

        /** Show only settings and image views that apply to the selected segmentation mode. */
        private void syncSegmentationMode(boolean unet) {
            classicalSettings.setVisible(!unet);
            unetSettings.setVisible(unet);
            classicalOptions.setVisible(!unet);
            unetOptions.setVisible(unet);
            if ((unet && canvas.view == ReviewCanvas.View.GRADIENT)
                    || (!unet && canvas.view == ReviewCanvas.View.PROBABILITY)) canvas.setView(ReviewCanvas.View.SOURCE);
            String detailView = unet ? "Probability" : "Gradient + threshold";
            if (!detailView.equals(view.getItemAt(1))) {
                view.setModel(new DefaultComboBoxModel<>(new String[]{"Source", detailView, "Mask"}));
            }
            view.setSelectedItem(canvas.view == ReviewCanvas.View.MASK ? "Mask"
                    : canvas.view == ReviewCanvas.View.GRADIENT || canvas.view == ReviewCanvas.View.PROBABILITY
                    ? detailView : "Source");
        }

        /** Create a minimum-area control whose blank text commits as zero. */
        private static JSpinner areaField(int maximum) {
            JSpinner field = new JSpinner(new SpinnerNumberModel(500, 0, maximum, 1));
            JSpinner.NumberEditor editor = (JSpinner.NumberEditor) field.getEditor();
            javax.swing.text.NumberFormatter formatter = new javax.swing.text.NumberFormatter(editor.getFormat()) {
                @Override public Object stringToValue(String text) throws java.text.ParseException {
                    return text.trim().isEmpty() ? Integer.valueOf(0) : super.stringToValue(text);
                }
            };
            formatter.setValueClass(Integer.class);
            formatter.setMinimum(0);
            formatter.setMaximum(maximum);
            editor.getTextField().setFormatterFactory(new javax.swing.text.DefaultFormatterFactory(formatter));
            return field;
        }

        /** Save a pending parameter change without replacing the field's current edited mask. */
        private void changeSettings() {
            if (syncing || active == null || busy) return;
            ReviewField.Settings settings = active.settings;
            settings.area = (Integer) minimumArea.getValue();
            settings.classicalAreaFilter = settings.area > 0;
            settings.watershed = watershed.isSelected();
            settings.excludeBorder = border.isSelected();
            syncControls();
        }

        /** Clear a draft manual cutoff and refresh the automatic cutoff preview. */
        private void automaticThreshold() {
            if (active == null || busy) return;
            active.settings.cutoff = null;
            refreshThreshold(true);
        }

        /** Restore the model's default cutoff and preview it on the active probability plane. */
        private void resetProbabilityCutoff() {
            if (active == null || busy || active.probabilityPlane == null) return;
            probability.setValue(50);
            if (canvas.view != ReviewCanvas.View.PROBABILITY) view.setSelectedItem("Probability");
        }

        /** Resolve the active cutoff and optionally synchronize the slider with it. */
        private void refreshThreshold(boolean moveSlider) {
            if (active.gradient != null) {
                active.settings.threshold().applyTo(active.gradient);
                ImageProcessor gradient = active.gradient.getProcessor();
                double value = active.settings.bright ? gradient.getMinThreshold() : gradient.getMaxThreshold();
                cutoffValue.setText(value == ImageProcessor.NO_THRESHOLD ? "—" : String.format(Locale.ROOT, "%.3f", value));
                if (moveSlider && value != ImageProcessor.NO_THRESHOLD) {
                    syncing = true;
                    cutoff.setValue((int) Math.round(1000 * value));
                    syncing = false;
                }
                if (canvas.view == ReviewCanvas.View.GRADIENT) canvas.renderSource();
            } else cutoffValue.setText("—");
            syncControls();
        }

        /** Attach a prepared gradient to its field and release the previous gradient image. */
        private void installGradient(ReviewField field, ImagePlus gradient) {
            if (field.gradient != null) field.gradient.close();
            field.gradient = gradient;
            field.settings.threshold().applyTo(gradient);
        }

        /**
         * Run the selected segmentation mode for the current field or batch and install each returned
         * mask on the UI thread.
         */
        private void runSegmentation(boolean all) {
            if (active == null || busy) return;
            try {
                (active.settings.unet ? unetArea : minimumArea).commitEdit();
            } catch (java.text.ParseException invalidArea) {
                status.setText("Enter a valid minimum area.");
                return;
            }
            List<ReviewField> targets = all ? new ArrayList<ReviewField>(fields) : Arrays.asList(active);
            if (all && targets.stream().anyMatch(field -> field.hasMask) &&
                    JOptionPane.showConfirmDialog(this, "Replace the working masks for all loaded fields?", "Segment all",
                            JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
            ReviewField.Settings settings = active.settings.copy();
            String method = settings.unet ? "U-Net" : "Classical";
            work("Running " + method + "…", progress -> {
                if (settings.unet) return segmentWithUnet(targets, settings, progress);
                List<Segmentation> results = new ArrayList<Segmentation>();
                try {
                    for (ReviewField field : targets) {
                        progress.accept("Segmenting " + field.name());
                        ImagePlus gradient = MechanoQuantPipeline.prepareThresholdPreview(field.source, settings.edge, false);
                        try {
                            byte[] mask = (byte[]) MechanoQuantPipeline.segmentForReview(gradient, settings.threshold(),
                                    settings.classicalAreaFilter ? settings.area : 0, settings.watershed, settings.excludeBorder).getPixels();
                            results.add(new Segmentation(field, gradient, mask));
                        } catch (Exception error) {
                            gradient.close();
                            throw error;
                        }
                    }
                    return results;
                } catch (Exception error) {
                    for (Segmentation result : results) result.gradient.close();
                    throw error;
                }
            }, results -> {
                for (Segmentation result : results) {
                    ReviewField field = result.field;
                    if (field == active) pushEdit(new Edit(field.mask, field.hasMask, field.applied));
                    field.mask = result.mask;
                    field.hasMask = true;
                    field.dirty = true;
                    field.settings = settings.copy();
                    field.applied = settings.copy();
                    field.lastRun = settings.copy();
                    field.record(method + " segmentation", settings.toString()
                            + (settings.unet ? " / " + localOnnxModel.getPath().substring(localOnnxModel.getPath().lastIndexOf('/') + 1) : ""));
                    if (result.gradient != null) installGradient(field, result.gradient);
                    if (result.probability != null) field.probabilityPlane = new ij.process.FloatProcessor(
                            field.source.getWidth(), field.source.getHeight(), result.probability);
                }
                invalidatePreview();
                show.setSelected(true);
                canvas.showMask = true;
                canvas.setView(ReviewCanvas.View.SOURCE);
                restoreSettings();
                refreshDisplayControls();
                canvas.refreshRegions();
                canvas.renderMask();
                refreshROIList();
                fieldList.repaint();
                setStatus(method + " complete · " + results.size() + " fields.");
            });
        }

        /** Run one CPU ONNX session for the batch and keep gradient data separate from U-Net masks. */
        private List<Segmentation> segmentWithUnet(List<ReviewField> targets, ReviewField.Settings settings,
                Consumer<String> progress) throws Exception {
            List<Segmentation> results = new ArrayList<>();
            try (OnnxUnet model = new OnnxUnet(localOnnxModel)) {
                for (ReviewField field : targets) {
                    progress.accept("Segmenting " + field.name());
                    OnnxUnet.Prediction prediction = model.segment(field.source.getProcessor(), settings);
                    results.add(new Segmentation(field, null, prediction.mask, prediction.probability));
                }
            } catch (LinkageError error) {
                throw new IllegalStateException("Could not load the Java ONNX Runtime for this Fiji installation.", error);
            }
            return results;
        }

        /**
         * Translate normalized range-slider positions into intensity values for the displayed
         * plane.
         */
        private void adjustWindowFromSliders(boolean minimum) {
            if (syncing || active == null || busy || canvas.view == ReviewCanvas.View.MASK) return;
            DisplayRange data = new DisplayRange(active, canvas.view);
            double a = displayLow.getValue() / 1000.0, b = displayHigh.getValue() / 1000.0;
            if (a >= b) {
                if (minimum) a = Math.max(0, b - .001);
                else b = Math.min(1, a + .001);
            }
            setDisplayRange(data, data.min + a * (data.max - data.min), data.min + b * (data.max - data.min));
        }

        /**
         * Auto-window the displayed plane or reset to the observed range without changing its
         * samples.
         */
        private void adjustDisplay(boolean automatic) {
            if (active == null || busy || canvas.view == ReviewCanvas.View.MASK) return;
            DisplayRange range = new DisplayRange(active, canvas.view);
            double low = range.min, high = range.max;
            if (automatic && histogram.bins != null) {
                int first = -1, last = -1;
                int count = active.mask.length;
                for (int i = 0; i < histogram.bins.length; i++) {
                    if (histogram.bins[i] <= count / 5000 || histogram.bins[i] > count / 10) continue;
                    if (first < 0) first = i;
                    last = i;
                }
                if (first >= 0 && last > first) {
                    low = range.min + first * (range.max - range.min) / 256;
                    high = range.min + last * (range.max - range.min) / 256;
                }
            }
            setDisplayRange(range, low, high);
        }

        /** Format intensity values for the visible display limits. */
        private String displayNumber(double value) {
            return value == Math.rint(value) ? String.format(Locale.ROOT, "%.0f", value)
                    : String.format(Locale.ROOT, "%.5g", value);
        }

        /** Save source or gradient window limits on the active field and refresh its raster. */
        private void setDisplayRange(DisplayRange range, double low, double high) {
            if (range.probability) { active.probabilityLow = low; active.probabilityHigh = high; }
            else if (range.gradient) { active.gradientLow = low; active.gradientHigh = high; }
            else { active.sourceLow = low; active.sourceHigh = high; }
            syncRange(range, low, high);
            canvas.renderSource();
        }

        /** Recompute the histogram and slider limits using the current view's underlying samples. */
        private void refreshDisplayControls() {
            if (active == null) return;
            DisplayRange range = new DisplayRange(active, canvas.view);
            histogram.compute(range);
            syncRange(range, range.probability ? active.probabilityLow : range.gradient ? active.gradientLow : active.sourceLow,
                    range.probability ? active.probabilityHigh : range.gradient ? active.gradientHigh : active.sourceHigh);
        }

        /** Restore the dual-thumb range controls without treating the UI refresh as user input. */
        private void syncRange(DisplayRange limits, double low, double high) {
            syncing = true;
            double width = limits.max - limits.min;
            displayLow.setValue(width > 0 ? (int) Math.round(1000 * (low - limits.min) / width) : 0);
            displayHigh.setValue(width > 0 ? (int) Math.round(1000 * (high - limits.min) / width) : 1000);
            syncing = false;
            lowValue.setText(displayNumber(low));
            highValue.setText(displayNumber(high));
        }

        /**
         * Commit a canvas edit, update history and the ROI list, and keep its prior mask for
         * undo.
         */
        @Override public void changed(byte[] before, String action) {
            if (Arrays.equals(before, active.mask)) return;
            pushEdit(new Edit(before, active.hasMask, active.applied));
            active.hasMask = true;
            active.dirty = true;
            active.record(action, "");
            workflowMessage = "";
            invalidatePreview();
            canvas.refreshRegions();
            canvas.renderMask();
            refreshROIList();
            fieldList.repaint();
            syncControls();
        }

        /** Store a prior edit state and discard redo states made obsolete by the new edit. */
        private void pushEdit(Edit edit) {
            undo.push(edit);
            int limit = Math.max(1, Math.min(20, (48 * 1024 * 1024) / edit.mask.length));
            while (undo.size() > limit) undo.removeLast();
            redo.clear();
        }

        /** Restore either direction of the undo history, including the saved mask settings. */
        private void undo(boolean forwards) {
            if (!editing()) return;
            Deque<Edit> from = forwards ? redo : undo;
            if (from.isEmpty()) return;
            (forwards ? undo : redo).push(new Edit(active.mask, active.hasMask, active.applied));
            Edit restored = from.pop();
            active.mask = restored.mask;
            active.hasMask = restored.present;
            active.applied = restored.settings;
            active.dirty = true;
            active.record(forwards ? "Redo" : "Undo", "");
            invalidatePreview();
            canvas.refreshRegions();
            canvas.renderMask();
            refreshROIList();
            syncControls();
            fieldList.repaint();
        }

        /** Rebuild the ROI list from the canvas's connected components. */
        private void refreshROIList() {
            syncingRois = true;
            roiModel.clear();
            if (canvas.regions != null) for (int i = 0; i < canvas.regions.regions.size(); i++) {
                roiModel.addElement(String.format(Locale.ROOT, "%04d", i + 1));
            }
            roiList.clearSelection();
            roiCount.setText(Integer.toString(roiModel.size()));
            syncingRois = false;
        }

        /** Reflect canvas selection in the list and update the associated action controls. */
        @Override public void selectionChanged(Set<Integer> selected) {
            syncingRois = true;
            roiList.setSelectedIndices(selected.stream().mapToInt(id -> id - 1).toArray());
            int lead = roiList.getLeadSelectionIndex();
            if (lead >= 0 && !selected.isEmpty()) roiList.ensureIndexIsVisible(lead);
            syncingRois = false;
            syncControls();
        }

        /** Check whether the active source mask can accept an edit. */
        private boolean editing() {
            return !busy && active != null && tabs.getSelectedIndex() == 1 && canvas.view == ReviewCanvas.View.SOURCE;
        }

        /** Clear the review list selection when the current view permits editing. */
        private void clearSelection() {
            if (editing()) roiList.clearSelection();
        }

        /** Erase the selected components and record the operation as one edit. */
        private void deleteSelection() {
            if (!editing() || canvas.selected.isEmpty()) return;
            byte[] before = active.mask.clone();
            for (int id : canvas.selected) for (int pixel : canvas.regions.regions.get(id - 1).pixels) active.mask[pixel] = 0;
            changed(before, "Delete ROIs");
        }

        /** Bridge the two selected components if the gap is within the allowed distance. */
        private void mergeSelection() {
            if (!editing() || canvas.selected.size() != 2) return;
            Integer[] selected = canvas.selected.toArray(new Integer[0]);
            byte[] before = active.mask;
            active.mask = canvas.regions.merge(before, selected[0], selected[1], 12);
            if (before == active.mask) setStatus("No merge path within 12 background pixels.");
            else changed(before, "Merge ROIs");
        }

        /** Remove stale measurements after the reviewed inputs or masks change. */
        private void invalidatePreview() {
            if (!hasPreview) return;
            previewModel.setRowCount(0);
            previewScroll.setVisible(false);
            previewStatus.setText("Preview is out of date. Recalculate to see current values.");
        }

        /** Compute paired ROI measurements asynchronously and show the result in the export table. */
        private void previewMeasurements() {
            List<ReviewField> selected = new ArrayList<ReviewField>(fields);
            work("Preparing measurements…", progress -> ReviewFiles.previewMeasurements(selected, progress), result -> {
                previewModel.setRowCount(0);
                for (String[] row : result.rows) previewModel.addRow(row);
                for (int i = 0; i < previewModel.getColumnCount(); i++) {
                    int width = i == 0 || i == 3 ? 160 : Math.max(75,
                            previewTable.getFontMetrics(previewTable.getFont()).stringWidth(previewModel.getColumnName(i)) + 20);
                    previewTable.getColumnModel().getColumn(i).setPreferredWidth(width);
                }
                hasPreview = true;
                previewStatus.setText(result.count + " ROI measurements"
                        + (result.count > result.rows.size() ? " · showing first " + result.rows.size() : ""));
                previewScroll.setVisible(!result.rows.isEmpty());
                setStatus("");
            });
        }

        /**
         * Resolve the output selection, then write the selected artifacts using the saved field
         * state.
         */
        private void export() {
            if (busy || fields.isEmpty()) return;
            List<ReviewField> selected = new ArrayList<ReviewField>(fields);
            ReviewFiles.ExportOptions options = new ReviewFiles.ExportOptions(saveMasks.isSelected(), saveRois.isSelected(),
                    saveOverlays.isSelected(), saveMeasurements.isSelected(), saveHistory.isSelected(),
                    canvas.color.getRGB(), canvas.opacity, perImageFolder.isSelected(),
                    perTypeFolder.isSelected(), combinedMeasurements.isSelected());
            if (!(options.masks || options.rois || options.overlays || options.measurements || options.history)) {
                setStatus("Choose at least one output.");
                return;
            }
            File location = chooseExportDirectory();
            if (location == null) return;
            if (!location.isDirectory()) { setStatus("Choose an existing output directory."); return; }
            MechanoQuantIO.rememberOutputDirectory(location);
            work("Saving exports…", progress -> ReviewFiles.export(location.toPath(), selected, options, progress), output -> {
                if (options.masks) for (ReviewField field : selected) if (field.hasMask) field.dirty = false;
                fieldList.repaint();
                setStatus("Saved " + output);
            });
        }

        /**
         * Choose the export parent directory using the native macOS picker or the Swing directory
         * picker.
         */
        private File chooseExportDirectory() {
            File initial = MechanoQuantIO.getDefaultOutputDirectory();
            if (!System.getProperty("os.name", "").startsWith("Mac")) {
                JFileChooser chooser = new JFileChooser(initial);
                chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                return chooser.showSaveDialog(this) == JFileChooser.APPROVE_OPTION ? chooser.getSelectedFile() : null;
            }
            // AWT's macOS picker supports directories through this scoped property.
            String property = "apple.awt.fileDialogForDirectories";
            String previous = System.getProperty(property);
            FileDialog dialog = new FileDialog(this, "Choose export folder", FileDialog.LOAD);
            try {
                System.setProperty(property, "true");
                dialog.setDirectory(initial.getAbsolutePath());
                dialog.setVisible(true);
                File[] selected = dialog.getFiles();
                return selected.length == 0 ? null : selected[0];
            } finally {
                dialog.dispose();
                if (previous == null) System.clearProperty(property);
                else System.setProperty(property, previous);
            }
        }

        /** Ask before closing or replacing the session when a field has unsaved mask changes. */
        private boolean confirmDiscard() {
            return fields.stream().noneMatch(field -> field.dirty)
                    || JOptionPane.showConfirmDialog(this, "Discard unsaved mask edits?", getTitle(),
                        JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION;
        }

        /** Display the canvas cursor coordinates or value separately from operation status. */
        @Override public void status(String message) { coordinates.setText(message); }
        /** Display an operation message reported by the canvas. */
        @Override public void message(String message) { setStatus(message); }
        /** Update the zoom slider and percentage when the canvas zoom changes. */
        @Override public void zoomChanged(int percent) {
            syncingZoom = true;
            zoom.setValue(percent);
            zoomValue.setText(percent + "%");
            syncingZoom = false;
        }

        /** Store the latest operation status and refresh the footer. */
        private void setStatus(String message) {
            workflowMessage = message == null ? "" : message;
            refreshFooter();
        }

        /**
         * Display the active source or preview dimensions, bit depth, and current operation
         * message.
         */
        private void refreshFooter() {
            if (active == null) {
                status.setText(workflowMessage.isEmpty() ? "No image loaded" : workflowMessage);
                return;
            }
            String depth = (canvas.view == ReviewCanvas.View.GRADIENT && active.gradient != null
                    || canvas.view == ReviewCanvas.View.PROBABILITY && active.probabilityPlane != null) ? "32-bit"
                    : canvas.view == ReviewCanvas.View.MASK ? "8-bit" : active.source.getBitDepth() + "-bit";
            String info = active.input.getName() + " · " + active.source.getWidth() + " × " + active.source.getHeight() + " · " + depth;
            if (!workflowMessage.isEmpty()) info += " · " + workflowMessage;
            else if (active.dirty) info += " · Unsaved mask";
            status.setText(info);
            status.setToolTipText(info);
        }

        /** Recompute control availability, pending parameter highlights, and the active tool hint. */
        private void syncControls() {
            boolean loaded = active != null && !busy;
            boolean source = loaded && canvas.view == ReviewCanvas.View.SOURCE;
            apply.setEnabled(!busy && !ricm.files.isEmpty());
            folder.setEnabled(loaded);
            preview.setEnabled(!busy && fields.stream().anyMatch(field -> field.hasMask && field.measurement != null));
            fieldCount.setText(Integer.toString(fields.size()));
            zoom.setEnabled(loaded && !canvas.missingPreview());
            autoFit.setEnabled(loaded);
            outlines.setEnabled(source && show.isSelected());
            labels.setEnabled(source && show.isSelected());
            layout.setEnabled(!busy);
            fieldList.setEnabled(!busy);
            roiList.setEnabled(source);
            runCurrent.setEnabled(loaded);
            segmentationMode.setEnabled(loaded);
            unetSettings.setVisible(active != null && active.settings.unet);
            boolean hasProbability = active != null && active.probabilityPlane != null;
            probability.setEnabled(loaded && hasProbability);
            probabilityAuto.setEnabled(probability.isEnabled());
            probabilityValue.setText(hasProbability ? String.format(Locale.ROOT, "%.2f", probability.getValue() / 100.0) : "—");
            unetArea.setEnabled(loaded);
            minimumArea.setEnabled(loaded);
            for (JComponent control : new JComponent[]{gapRepair, fillPockets, frameRepair,
                    notchRepair, unetWatershed, unetExcludeBorder})
                control.setEnabled(loaded);
            runAll.setEnabled(loaded);
            view.setEnabled(loaded);
            cutoff.setEnabled(loaded && active.gradient != null);
            auto.setEnabled(loaded && active.gradient != null);
            for (JComponent control : new JComponent[] {watershed, border})
                control.setEnabled(loaded);
            toolButtons.forEach((tool, button) -> {
                boolean available = source || tool == ReviewCanvas.Tool.PAN;
                button.setEnabled(loaded && available);
                button.setSelected(available && canvas.tool == tool);
            });
            for (JToggleButton settings : new JToggleButton[]{brushSettings, polygonSettings}) {
                boolean brush = settings == brushSettings;
                settings.setEnabled(source && loaded);
                settings.setSelected(source && canvas.tool == (brush ? ReviewCanvas.Tool.BRUSH : ReviewCanvas.Tool.POLYGON));
                if (!settings.isEnabled() || !settings.isSelected()) {
                    (brush ? brushPopup : polygonPopup).setVisible(false);
                }
            }
            undoButton.setEnabled(source && !undo.isEmpty());
            redoButton.setEnabled(source && !redo.isEmpty());
            delete.setEnabled(source && !canvas.selected.isEmpty());
            merge.setEnabled(source && canvas.selected.size() == 2);
            overlay.setVisible(canvas.view == ReviewCanvas.View.SOURCE);
            showThreshold.setVisible(canvas.view == ReviewCanvas.View.GRADIENT || canvas.view == ReviewCanvas.View.PROBABILITY);
            displayControls.setVisible(!canvas.missingPreview() && canvas.view != ReviewCanvas.View.MASK);
            ReviewField.Settings applied = active == null ? null
                    : active.lastRun == null ? new ReviewField.Settings() : active.lastRun;
            ReviewField.Settings draft = active == null ? null : active.settings;
            boolean changed = applied != null && !applied.toString().equals(draft.toString());
            pending.setText(changed ? "Changes pending" : " ");
            ReviewTheme.pending(runCurrent, changed);
            ReviewTheme.pending(minimumArea, applied != null && !draft.unet && applied.area != draft.area);
            ReviewTheme.pending(watershed, applied != null && !draft.unet && applied.watershed != draft.watershed);
            ReviewTheme.pending(border, applied != null && !draft.unet && applied.excludeBorder != draft.excludeBorder);
            ReviewTheme.pending(cutoff, applied != null && !draft.unet && !java.util.Objects.equals(applied.cutoff, draft.cutoff));
            ReviewTheme.pending(segmentationMode, applied != null && applied.unet != draft.unet);
            ReviewTheme.pending(probability, applied != null && draft.unet && applied.probability != draft.probability);
            ReviewTheme.pending(gapRepair, applied != null && draft.unet && applied.gapRepair != draft.gapRepair);
            ReviewTheme.pending(fillPockets, applied != null && draft.unet && applied.fillPockets != draft.fillPockets);
            ReviewTheme.pending(frameRepair, applied != null && draft.unet && applied.frameRepair != draft.frameRepair);
            ReviewTheme.pending(notchRepair, applied != null && draft.unet && applied.notchRepair != draft.notchRepair);
            ReviewTheme.pending(unetArea, applied != null && draft.unet && applied.unetArea != draft.unetArea);
            ReviewTheme.pending(unetWatershed, applied != null && draft.unet && applied.unetWatershed != draft.unetWatershed);
            ReviewTheme.pending(unetExcludeBorder, applied != null && draft.unet
                    && applied.unetExcludeBorder != draft.unetExcludeBorder);
            String body;
            if (active == null) body = "Click an ROI to select it.";
            else if (!source) body = "Drag to pan. Switch to Source to edit.";
            else switch (canvas.tool) {
                case BRUSH: body = "Drag to paint. Hold Option/Alt to reverse Add or Erase."; break;
                case POLYGON: body = "Choose Add or Erase. Click vertices or drag freehand. Click the start or press Enter to close. Esc cancels."; break;
                case SPLIT: body = "Click vertices or drag a cut across a region. Press Enter or double-click to apply. Esc cancels."; break;
                case SELECT: body = "Click a region to select it. Shift-click to toggle more. Click the background or press Esc to clear selection. Delete removes the selection."; break;
                default: body = "Drag to move around the image. Use the zoom slider to inspect edges.";
            }
            if (!body.equals(hint.getText())) hint.setText(body);
            refreshFooter();
            canvas.busy = busy;
        }

        private interface Task<T> { T run(Consumer<String> progress) throws Exception; }

        /**
         * Run a task in a SwingWorker and apply progress, success, and error handling on the UI
         * thread.
         */
        private <T> void work(String message, Task<T> task, Consumer<T> onSuccess) {
            if (busy) return;
            busy = true;
            setStatus(message);
            syncControls();
            tabs.setEnabled(false);
            new SwingWorker<T, String>() {
                /** Execute the import, segmentation, measurement, or export task away from Swing. */
                @Override protected T doInBackground() throws Exception {
                    return task.run(text -> publish(text));
                }
                /** Show the latest published status from the background task. */
                @Override protected void process(List<String> messages) {
                    if (!messages.isEmpty()) setStatus(messages.get(messages.size() - 1));
                }
                /**
                 * Apply the completed result or display the worker error before re-enabling the
                 * editor.
                 */
                @Override protected void done() {
                    busy = false;
                    tabs.setEnabled(true);
                    try { onSuccess.accept(get()); }
                    catch (InterruptedException error) { Thread.currentThread().interrupt(); setStatus("Interrupted."); }
                    catch (ExecutionException error) { setStatus(error.getCause().getMessage()); IJ.log(error.getCause().toString()); }
                    catch (RuntimeException error) { setStatus(error.getMessage()); IJ.log(error.toString()); }
                    finally { syncControls(); }
                }
            }.execute();
        }

        /** Carry a background segmentation result until the UI can apply it. */
        private static final class Segmentation {
            final ReviewField field; final ImagePlus gradient; final byte[] mask; final float[] probability;
            /**
             * Hold the segmentation outputs associated with one field until the UI can install
             * them.
             */
            Segmentation(ReviewField field, ImagePlus gradient, byte[] mask) {
                this(field, gradient, mask, null);
            }

            /** Carry both the binary mask and its continuous preview from a U-Net run. */
            Segmentation(ReviewField field, ImagePlus gradient, byte[] mask, float[] probability) {
                this.field = field; this.gradient = gradient; this.mask = mask; this.probability = probability;
            }
        }

        /** Store mask pixels together with their applied settings for undo and redo. */
        private static final class Edit {
            final byte[] mask; final boolean present; final ReviewField.Settings settings;
            /** Keep a mask and its provenance together for undo and redo. */
            Edit(byte[] mask, boolean present, ReviewField.Settings settings) {
                this.mask = mask; this.present = present; this.settings = settings;
            }
        }

        private static final class DisplayRange {
            final boolean gradient, probability; final ImageProcessor samples; final double min; final double max;
            /** Select the underlying intensity processor and bounds for display controls. */
            DisplayRange(ReviewField field, ReviewCanvas.View view) {
                gradient = view == ReviewCanvas.View.GRADIENT && field.gradient != null;
                probability = view == ReviewCanvas.View.PROBABILITY && field.probabilityPlane != null;
                samples = probability ? field.probabilityPlane : (gradient ? field.gradient : field.source).getProcessor();
                min = gradient || probability ? 0 : field.sourceMin;
                max = gradient || probability ? 1 : field.sourceMax;
            }
        }

        private static final class Histogram extends JComponent implements ReviewTheme.HistogramSurface {
            int[] bins;
            /** Create a compact image-intensity histogram for the Display limits panel. */
            Histogram() {
                setPreferredSize(new Dimension(110, 66));
                setMaximumSize(new Dimension(Integer.MAX_VALUE, 66));
            }
            /** Count samples into bins over the supplied intensity range. */
            void compute(DisplayRange range) {
                bins = new int[256];
                double scale = range.max > range.min ? 256 / (range.max - range.min) : 0;
                for (int i = 0; i < range.samples.getPixelCount(); i++)
                    bins[Math.max(0, Math.min(255, (int) ((range.samples.getf(i) - range.min) * scale)))]++;
                repaint();
            }
            /** Draw histogram bars scaled by the largest bin count. */
            @Override protected void paintComponent(Graphics g) {
                g.setColor(new Color(17, 20, 25)); g.fillRect(0, 0, getWidth(), getHeight());
                if (bins == null) return;
                int max = 1;
                for (int bin : bins) max = Math.max(max, bin);
                g.setColor(BLUE);
                for (int i = 0; i < bins.length; i++) {
                    int height = (int) (getHeight() * Math.sqrt(bins[i] / (double) max));
                    int x = i * getWidth() / bins.length;
                    g.fillRect(x, getHeight() - height, Math.max(1, (i + 1) * getWidth() / bins.length - x), height);
                }
            }
        }

        /** Keep one ordered input column editable until the user applies the pairing. */
        private static final class FileColumn {
            private static final String LAST_INPUT_FOLDER = "mechanoquant.review.input.folder";
            private final String label;
            final DefaultListModel<File> files = new DefaultListModel<File>();

            /** Store the role associated with this ordered column. */
            FileColumn(String label) { this.label = label; }

            /** Copy the current list in display order for input pairing. */
            File[] files() {
                File[] result = new File[files.size()];
                files.copyInto(result);
                return result;
            }

            /**
             * Read a multiselection from the native file dialog and remember the last chosen
             * input directory.
             */
            void pick(Frame owner, boolean multiple) {
                FileDialog dialog = new FileDialog(owner, "Choose " + label, FileDialog.LOAD);
                File[] chosen;
                try {
                    dialog.setMultipleMode(multiple);
                    String last = Prefs.get(LAST_INPUT_FOLDER, "");
                    if (!last.isEmpty() && new File(last).isDirectory()) dialog.setDirectory(last);
                    dialog.setVisible(true);
                    chosen = dialog.getFiles();
                    if (chosen.length == 0) return;
                    String directory = dialog.getDirectory();
                    if (directory != null) Prefs.set(LAST_INPUT_FOLDER, directory);
                } finally {
                    dialog.dispose();
                }
                files.clear();
                for (File file : chosen) files.addElement(file);
            }

        }

        /** Create a button with an action callback. */
        private static JButton button(String label, Runnable action) {
            JButton button = new JButton(label);
            button.setMargin(new Insets(3, 7, 3, 7));
            button.addActionListener(event -> action.run());
            return button;
        }

        /** Create a toggle with an initial selected state. */
        private static JToggleButton toggle(String label, boolean selected) {
            JToggleButton button = new JToggleButton(label, selected);
            button.setMargin(new Insets(3, 7, 3, 7));
            return button;
        }

        /** Create a checkbox with an initial selected state. */
        private static JCheckBox check(String text, boolean selected) { return new JCheckBox(text, selected); }

        /** Construct a vertical container for sidebar controls. */
        private static JPanel column() {
            return new ReviewTheme.Column();
        }

        /** Build a styled section title. */
        private static JLabel section(String title) {
            JLabel heading = new JLabel(title);
            ReviewTheme.heading(heading);
            return heading;
        }

        /** Place a section title and its status value on the same row. */
        private static JPanel sectionRow(String title, JLabel value) {
            JPanel panel = new JPanel(new BorderLayout(6, 0));
            panel.add(new JLabel(title), BorderLayout.WEST);
            ReviewTheme.muted(value);
            panel.add(value, BorderLayout.EAST);
            panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
            return panel;
        }

        /** Keep Auto centered beside the cutoff label, readout, and slider. */
        private static JPanel cutoffRow(String title, JLabel value, JSlider slider, JButton auto) {
            JPanel controls = new JPanel(new BorderLayout());
            controls.add(sectionRow(title, value), BorderLayout.NORTH);
            controls.add(slider, BorderLayout.CENTER);
            JPanel action = new JPanel(new GridBagLayout());
            action.add(auto);
            JPanel row = new JPanel(new BorderLayout(7, 0));
            row.add(controls, BorderLayout.CENTER);
            row.add(action, BorderLayout.EAST);
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
            return row;
        }

        /** Stack a control under a descriptive label. */
        private static JPanel labeled(String text, JComponent input) {
            JPanel panel = new JPanel(new BorderLayout(0, 2));
            panel.setBorder(new EmptyBorder(2, 0, 3, 0));
            panel.add(new JLabel(text), BorderLayout.NORTH);
            panel.add(input, BorderLayout.CENTER);
            panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 55));
            return panel;
        }

        /** Align the first sidebar button with the input fields and use the web button gap. */
        private static JPanel alignedRow(JComponent... items) {
            JPanel panel = new JPanel();
            panel.setLayout(new BoxLayout(panel, BoxLayout.X_AXIS));
            for (int i = 0; i < items.length; i++) {
                if (i > 0) panel.add(Box.createHorizontalStrut(7));
                panel.add(items[i]);
            }
            panel.add(Box.createHorizontalGlue());
            panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
            return panel;
        }

        /** Lay out related controls in a compact horizontal row. */
        private static JPanel row(Component... items) {
            JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
            for (Component item : items) {
                if (item instanceof JSeparator) item.setPreferredSize(new Dimension(1, 19));
                panel.add(item);
            }
            panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 48));
            return panel;
        }

        /** Wrap a list in a scrollable viewport with the requested initial height. */
        private static JScrollPane listPane(JList<?> list, int height) {
            JScrollPane pane = new JScrollPane(list);
            pane.setBorder(BorderFactory.createLineBorder(ReviewTheme.BORDER));
            pane.setPreferredSize(new Dimension(195, height));
            pane.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
            return pane;
        }

        /**
         * Wrap a sidebar in a scroll pane while keeping the content width aligned with its
         * viewport.
         */
        private static JScrollPane scroll(JComponent content) {
            JScrollPane pane = new JScrollPane(content, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
            pane.setBorder(null);
            pane.getVerticalScrollBar().setUnitIncrement(16);
            return pane;
        }

    }
}
