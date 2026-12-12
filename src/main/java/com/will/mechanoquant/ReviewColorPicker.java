package com.will.mechanoquant;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.function.Consumer;

/** An opaque HSV picker with exact RGB entry for the review overlay. */
final class ReviewColorPicker extends JPanel {
    private static final Color[] HUE_STOPS = {
            Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED
    };
    private static final float[] HUE_POSITIONS = {0, 1f / 6, 2f / 6, .5f, 4f / 6, 5f / 6, 1};
    private final float[] hsv;
    private final Consumer<Color> onChange;
    private final JTextField[] rgb = new JTextField[3];
    private final JComponent tone = new ColorSurface(false);
    private final JComponent hue = new ColorSurface(true);
    private final JComponent swatch = new JComponent() {
        /** Paint the current color surface or swatch using the current picker state. */
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(color);
            g.fillOval(1, 1, getWidth() - 2, getHeight() - 2);
            g.dispose();
        }
    };
    private Color color;

    /** Initialize the picker from the overlay color and synchronize the interactive controls. */
    ReviewColorPicker(Color initial, Consumer<Color> onChange) {
        super(new BorderLayout());
        this.color = initial;
        this.onChange = onChange;
        hsv = Color.RGBtoHSB(initial.getRed(), initial.getGreen(), initial.getBlue(), null);
        tone.setPreferredSize(new Dimension(210, 106));
        add(tone, BorderLayout.CENTER);

        JPanel controls = new JPanel(new BorderLayout(0, 5));
        controls.setBorder(new EmptyBorder(6, 8, 7, 8));
        JPanel hueRow = new JPanel(new BorderLayout(9, 0));
        swatch.setPreferredSize(new Dimension(24, 24));
        hueRow.add(swatch, BorderLayout.WEST);
        hueRow.add(hue, BorderLayout.CENTER);
        controls.add(hueRow, BorderLayout.NORTH);

        JPanel channels = new JPanel(new GridLayout(1, 3, 7, 0));
        String[] labels = {"R", "G", "B"};
        String[] names = {"Red", "Green", "Blue"};
        for (int i = 0; i < rgb.length; i++) {
            JTextField field = rgb[i] = new JTextField(3);
            field.setHorizontalAlignment(JTextField.CENTER);
            field.getAccessibleContext().setAccessibleName(names[i]);
            field.addActionListener(event -> commitRgb());
            field.addFocusListener(new FocusAdapter() {
                /** Commit the numeric entry when leaving its field. */
                @Override public void focusLost(FocusEvent event) { commitRgb(); }
            });
            JLabel caption = new JLabel(labels[i], SwingConstants.CENTER);
            caption.setLabelFor(field);
            JPanel channel = new JPanel(new BorderLayout(0, 3));
            channel.add(field, BorderLayout.CENTER);
            channel.add(caption, BorderLayout.SOUTH);
            channels.add(channel);
        }
        controls.add(channels, BorderLayout.CENTER);
        JPanel presets = new JPanel(new GridLayout(1, 0, 3, 0));
        addPreset(presets, "Red", Color.RED);
        addPreset(presets, "Orange", new Color(0xff8800));
        addPreset(presets, "Yellow", Color.YELLOW);
        addPreset(presets, "Green", Color.GREEN);
        addPreset(presets, "Cyan", Color.CYAN);
        addPreset(presets, "Blue", Color.BLUE);
        addPreset(presets, "Magenta", Color.MAGENTA);
        addPreset(presets, "White", Color.WHITE);
        addPreset(presets, "Black", Color.BLACK);
        controls.add(presets, BorderLayout.SOUTH);
        add(controls, BorderLayout.SOUTH);
        updateFields();
    }

    /** Add an accessible preset button that feeds the same RGB update path as numeric entry. */
    private void addPreset(JPanel presets, String name, Color preset) {
        JButton button = new JButton(new Icon() {
            /** Fill the preset chip and give it a visible border against the dark panel. */
            @Override public int getIconWidth() { return 13; }
            @Override public int getIconHeight() { return 12; }
            @Override public void paintIcon(Component component, Graphics g, int x, int y) {
                g.setColor(preset);
                g.fillRect(x, y, getIconWidth(), getIconHeight());
                g.setColor(ReviewTheme.BORDER);
                g.drawRect(x, y, getIconWidth() - 1, getIconHeight() - 1);
            }
        });
        button.setPreferredSize(new Dimension(18, 18));
        button.setToolTipText(name);
        button.getAccessibleContext().setAccessibleName(name);
        button.addActionListener(event -> selectRgb(preset));
        presets.add(button);
    }

    /** Parse the three channel fields and restore valid values when the entry is out of range. */
    private void commitRgb() {
        try {
            Color entered = new Color(Integer.parseInt(rgb[0].getText().trim()),
                    Integer.parseInt(rgb[1].getText().trim()), Integer.parseInt(rgb[2].getText().trim()));
            if (!entered.equals(color)) selectRgb(entered);
        } catch (IllegalArgumentException invalidChannel) {
            Toolkit.getDefaultToolkit().beep();
            updateFields();
        }
    }

    /** Update HSV from an exact RGB value while retaining hue for neutral colors. */
    private void selectRgb(Color selected) {
        float oldHue = hsv[0];
        Color.RGBtoHSB(selected.getRed(), selected.getGreen(), selected.getBlue(), hsv);
        // Neutral RGB values don't specify hue. Keep it for the next drag.
        if (hsv[1] == 0) hsv[0] = oldHue;
        updateColor(selected);
    }

    /** Display the current RGB channels and the swatch's hex tooltip. */
    private void updateFields() {
        rgb[0].setText(Integer.toString(color.getRed()));
        rgb[1].setText(Integer.toString(color.getGreen()));
        rgb[2].setText(Integer.toString(color.getBlue()));
        swatch.setToolTipText(String.format("#%06X", color.getRGB() & 0xffffff));
    }

    /** Synchronize the color surfaces and notify the caller only when the RGB value changes. */
    private void updateColor(Color next) {
        Color previous = color;
        color = next;
        updateFields();
        tone.repaint();
        hue.repaint();
        swatch.repaint();
        if (!next.equals(previous)) onChange.accept(next);
    }

    private final class ColorSurface extends JComponent {
        private final boolean hueStrip;

        /** Create the hue strip or the saturation and brightness surface with drag handling. */
        ColorSurface(boolean hueStrip) {
            this.hueStrip = hueStrip;
            MouseAdapter drag = new MouseAdapter() {
                /** Pick the HSV coordinate under a primary-button press. */
                @Override public void mousePressed(MouseEvent event) {
                    if (SwingUtilities.isLeftMouseButton(event)) pick(event);
                }
                /** Update the chosen coordinate while dragging with the primary button. */
                @Override public void mouseDragged(MouseEvent event) {
                    if ((event.getModifiersEx() & MouseEvent.BUTTON1_DOWN_MASK) != 0) pick(event);
                }
            };
            addMouseListener(drag);
            addMouseMotionListener(drag);
        }

        /** Map mouse coordinates to the relevant HSV components and apply the resulting color. */
        private void pick(MouseEvent event) {
            float x = fraction(event.getX(), getWidth());
            if (hueStrip) hsv[0] = x;
            else {
                hsv[1] = x;
                hsv[2] = 1 - fraction(event.getY(), getHeight());
            }
            updateColor(Color.getHSBColor(hsv[0], hsv[1], hsv[2]));
        }

        /** Paint the current color surface or swatch using the current picker state. */
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            int width = getWidth(), height = getHeight();
            if (hueStrip) {
                g.setPaint(new LinearGradientPaint(0, 0, Math.max(1, width), 0, HUE_POSITIONS, HUE_STOPS));
                g.fillRect(0, (height - 12) / 2, width, 12);
                marker(g, hsv[0], .5f);
            } else {
                g.setPaint(new GradientPaint(0, 0, Color.WHITE, Math.max(1, width), 0,
                        Color.getHSBColor(hsv[0], 1, 1)));
                g.fillRect(0, 0, width, height);
                g.setPaint(new GradientPaint(0, 0, new Color(0, 0, 0, 0), 0, Math.max(1, height), Color.BLACK));
                g.fillRect(0, 0, width, height);
                marker(g, hsv[1], 1 - hsv[2]);
            }
            g.dispose();
        }

        /** Draw a high-contrast ring at the selected point on the color surface. */
        private void marker(Graphics2D g, float x, float y) {
            int left = Math.round(x * (getWidth() - 1)) - 6;
            int top = Math.round(y * (getHeight() - 1)) - 6;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setStroke(new BasicStroke(3));
            g.setColor(new Color(0, 0, 0, 150));
            g.drawOval(left, top, 12, 12);
            g.setStroke(new BasicStroke(2));
            g.setColor(Color.WHITE);
            g.drawOval(left, top, 12, 12);
        }
    }

    /** Normalize a pointer coordinate and clamp it to the drawable color range. */
    private static float fraction(int position, int size) {
        return Math.max(0, Math.min(1, position / (float) Math.max(1, size - 1)));
    }
}
