package com.will.mechanoquant;

import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.basic.*;
import javax.swing.table.JTableHeader;
import javax.swing.text.JTextComponent;
import java.awt.*;

/** Local Swing styling for the review window. Fiji's look and feel is left alone. */
final class ReviewTheme {
    static final Color PANEL = new Color(0x191e26);
    static final Color INPUT = new Color(0x12151a);
    static final Color WORKSPACE = new Color(0x0d1015);
    static final Color LINE = new Color(0x343d4a);
    static final Color BORDER = new Color(0x465264);
    static final Color TEXT = new Color(0xedf2fa);
    static final Color MUTED = new Color(0xb9c5d5);
    static final Color DISABLED = new Color(0x86919f);
    static final Color ACCENT = new Color(0x7edecb);
    static final Color SELECTED = new Color(0x28453f);
    static final Color SELECTED_TEXT = new Color(0xd6fff5);
    static final Color PENDING = new Color(0xff9b9b);
    static final Font FONT = new Font(System.getProperty("os.name", "").startsWith("Mac")
            ? "Helvetica Neue" : Font.SANS_SERIF, Font.PLAIN, 14);
    private static final int TRACK_HEIGHT = 8;
    private static final int THUMB_SIZE = 15;
    private static final int THUMB_RADIUS = THUMB_SIZE / 2;
    private static final Color TRACK = new Color(0x3b3b3b);
    private static final Color TRACK_BORDER = new Color(0x838383);
    private static final Color BUTTON = new Color(0x252d39);
    private static final Color HOVER = new Color(0x313e4e);
    private static final String PENDING_KEY = "review.pending";
    private static final String PRIMARY_KEY = "review.primary";

    /** Prevent instantiation of the styling utility. */
    private ReviewTheme() {}

    /** Mark a control whose draft value differs from the applied segmentation settings. */
    static void pending(JComponent component, boolean pending) {
        Boolean previous = (Boolean) component.getClientProperty(PENDING_KEY);
        if (Boolean.valueOf(pending).equals(previous)) return;
        component.putClientProperty(PENDING_KEY, pending);
        component.repaint();
    }

    /** Mark a button to use the emphasized action colors. */
    static void primary(AbstractButton component) {
        component.putClientProperty(PRIMARY_KEY, true);
    }

    /** Mark text for section-heading typography. */
    static void heading(JComponent component) {
        component.putClientProperty("review.heading", true);
    }

    /** Use the web workflow's darker background on a panel or viewport. */
    static void workflowSurface(JComponent component) {
        component.putClientProperty("review.workflowSurface", true);
    }

    /** Mark the main heading on a workflow page. */
    static void workflowTitle(JLabel label) {
        label.putClientProperty("review.workflowTitle", true);
    }

    /** Mark a label for lower-emphasis text. */
    static void muted(JLabel label) {
        label.putClientProperty("review.muted", true);
    }

    /**
     * Apply the review palette and UI delegates recursively without changing Fiji's global look
     * and feel.
     */
    static void apply(Component component) {
        if (component instanceof ReviewCanvas || component instanceof HistogramSurface) return;
        component.setFont(FONT);
        if (component instanceof JPanel || component instanceof JViewport || component instanceof JPopupMenu) {
            JComponent surface = (JComponent) component;
            component.setBackground(Boolean.TRUE.equals(surface.getClientProperty("review.workflowSurface")) ? INPUT : PANEL);
            component.setForeground(TEXT);
        } else if (component instanceof JCheckBox) {
            JCheckBox box = (JCheckBox) component;
            box.setUI(new BasicCheckBoxUI() {
                /**
                 * Draw control text once using the palette selected for its enabled and selected
                 * state.
                 */
                @Override protected void paintText(Graphics g, AbstractButton button, Rectangle bounds, String text) {
                    // Paint disabled text once. The default delegate paints a raised shadow.
                    g.setColor(button.getForeground());
                    BasicGraphicsUtils.drawStringUnderlineCharAt(g, text, button.getDisplayedMnemonicIndex(),
                            bounds.x, bounds.y + g.getFontMetrics().getAscent());
                }
            });
            Icon icon = new CheckIcon();
            box.setIcon(icon);
            box.setDisabledIcon(icon);
            box.setDisabledSelectedIcon(icon);
            box.setOpaque(false);
            box.setForeground(TEXT);
            box.setIconTextGap(6);
            box.setBorder(new EmptyBorder(3, 2, 3, 1));
        } else if (component instanceof AbstractButton) {
            AbstractButton button = (AbstractButton) component;
            if (Boolean.TRUE.equals(button.getClientProperty("review.heading"))) button.setFont(FONT.deriveFont(Font.BOLD));
            button.setUI(new ButtonSkin());
            button.setRolloverEnabled(true);
            button.setContentAreaFilled(false);
            button.setOpaque(false);
            button.setBorder(new EmptyBorder(8, 9, 8, 9));
        } else if (component instanceof JTabbedPane) {
            JTabbedPane tabs = (JTabbedPane) component;
            tabs.setUI(new TabSkin());
            tabs.setBackground(PANEL);
            tabs.setForeground(TEXT);
        } else if (component instanceof JComboBox) {
            JComboBox<?> combo = (JComboBox<?>) component;
            // A native heavyweight popup can extend beyond the sidebar and
            // window. BasicComboPopup fits/flips it against the screen edges.
            combo.setLightWeightPopupEnabled(false);
            combo.setMaximumRowCount(Math.max(8, combo.getItemCount()));
            // Render the popup from the list's selection state instead of Aqua's menu colors.
            combo.setRenderer(new DefaultListCellRenderer() {
                @Override public Component getListCellRendererComponent(JList<?> list, Object value,
                        int index, boolean selected, boolean focused) {
                    super.getListCellRendererComponent(list, value, index, selected, focused);
                    setOpaque(index >= 0);
                    setBackground(selected ? SELECTED : INPUT);
                    setForeground(selected ? SELECTED_TEXT : TEXT);
                    setBorder(new EmptyBorder(0, 7, 0, 7));
                    return this;
                }
            });
            combo.setUI(new ComboSkin());
            combo.setBackground(INPUT);
            combo.setForeground(TEXT);
            combo.setBorder(new EmptyBorder(3, 7, 3, 3));
            combo.setPreferredSize(new Dimension(combo.getPreferredSize().width, 29));
        } else if (component instanceof JSpinner) {
            JSpinner spinner = (JSpinner) component;
            spinner.setUI(new BasicSpinnerUI() {
                /** Paint the rounded number field behind its transparent text editor. */
                @Override public void paint(Graphics g, JComponent c) {
                    boolean pending = Boolean.TRUE.equals(c.getClientProperty(PENDING_KEY));
                    rounded(g, c, pending ? new Color(0x3a242c) : INPUT, pending ? PENDING : BORDER);
                }

                /** Suppress the spinner's decrease arrow in the compact field. */
                @Override protected Component createNextButton() { return null; }
                @Override protected Component createPreviousButton() { return null; }
            });
            spinner.setBackground(INPUT);
            spinner.setOpaque(false);
            spinner.setBorder(new EmptyBorder(1, 1, 1, 1));
            spinner.setPreferredSize(new Dimension(spinner.getPreferredSize().width, 29));
        } else if (component instanceof Hint) {
            component.setFont(FONT.deriveFont(13f));
        } else if (component instanceof JTextComponent) {
            JTextComponent input = (JTextComponent) component;
            input.setBackground(INPUT);
            input.setForeground(TEXT);
            input.setCaretColor(TEXT);
            input.setSelectionColor(SELECTED);
            input.setSelectedTextColor(SELECTED_TEXT);
            input.setDisabledTextColor(DISABLED);
            if (input.getParent() instanceof JSpinner.DefaultEditor) {
                ((JFormattedTextField) input).setHorizontalAlignment(SwingConstants.LEFT);
                input.setOpaque(false);
                input.setBorder(new EmptyBorder(4, 4, 4, 4));
            } else input.setBorder(new CompoundBorder(BorderFactory.createLineBorder(BORDER),
                    new EmptyBorder(4, 7, 4, 7)));
        } else if (component instanceof JSlider) {
            JSlider slider = (JSlider) component;
            slider.setOpaque(false);
            slider.setUI(new SliderSkin(slider));
            Dimension preferred = slider.getPreferredSize();
            slider.setPreferredSize(new Dimension(preferred.width, 22));
            slider.setMaximumSize(new Dimension(Integer.MAX_VALUE, 22));
        } else if (component instanceof JList) {
            JList<?> list = (JList<?>) component;
            list.setBackground(INPUT);
            list.setForeground(TEXT);
            list.setSelectionBackground(SELECTED);
            list.setSelectionForeground(SELECTED_TEXT);
            list.setFixedCellHeight(24);
        } else if (component instanceof JTable) {
            JTable table = (JTable) component;
            table.setBackground(INPUT);
            table.setForeground(TEXT);
            table.setGridColor(LINE);
            table.setSelectionBackground(SELECTED);
            table.setSelectionForeground(SELECTED_TEXT);
            table.setRowHeight(24);
            table.setFillsViewportHeight(true);
        } else if (component instanceof JTableHeader) {
            JTableHeader header = (JTableHeader) component;
            header.setUI(new BasicTableHeaderUI());
            header.setBackground(BUTTON);
            header.setForeground(TEXT);
            header.setDefaultRenderer((table, value, selected, focus, row, column) -> {
                JLabel cell = new JLabel(String.valueOf(value));
                cell.setFont(FONT.deriveFont(Font.BOLD));
                cell.setForeground(TEXT);
                cell.setBackground(BUTTON);
                cell.setOpaque(true);
                cell.setBorder(new CompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 1, LINE),
                        new EmptyBorder(5, 7, 5, 7)));
                return cell;
            });
        } else if (component instanceof JScrollPane) {
            JScrollPane scroll = (JScrollPane) component;
            scroll.setBackground(PANEL);
            scroll.getVerticalScrollBar().setUI(new ScrollbarSkin());
            scroll.getHorizontalScrollBar().setUI(new ScrollbarSkin());
        } else if (component instanceof JLabel) {
            JLabel label = (JLabel) component;
            label.setForeground(Boolean.TRUE.equals(label.getClientProperty("review.muted")) ? MUTED : TEXT);
            if (Boolean.TRUE.equals(label.getClientProperty("review.workflowTitle")))
                label.setFont(FONT.deriveFont(Font.BOLD, 20f));
            else if (Boolean.TRUE.equals(label.getClientProperty("review.heading")))
                label.setFont(FONT.deriveFont(Font.BOLD));
        } else if (component instanceof JSeparator) {
            component.setForeground(BORDER);
            component.setBackground(LINE);
        }
        if (component instanceof Container)
            for (Component child : ((Container) component).getComponents()) apply(child);
    }

    // The histogram and image canvases paint their own backgrounds.
    interface HistogramSurface {}

    private static class ButtonSkin extends BasicButtonUI {
        /** Paint the button surface from its model state before rendering text or icons. */
        @Override public void paint(Graphics graphics, JComponent component) {
            AbstractButton button = (AbstractButton) component;
            ButtonModel model = button.getModel();
            boolean pending = Boolean.TRUE.equals(button.getClientProperty(PENDING_KEY));
            boolean primary = Boolean.TRUE.equals(button.getClientProperty(PRIMARY_KEY));
            Color fill = !model.isEnabled() ? PANEL : pending ? new Color(0x3a242c)
                    : model.isSelected() ? SELECTED : primary ? ACCENT : model.isRollover() ? HOVER : BUTTON;
            Color edge = !model.isEnabled() ? LINE : pending ? PENDING
                    : model.isSelected() || primary || button.hasFocus() ? ACCENT : BORDER;
            rounded(graphics, component, fill, edge);
            super.paint(graphics, component);
        }

        /** Draw control text once using the palette selected for its enabled and selected state. */
        @Override protected void paintText(Graphics g, AbstractButton button, Rectangle bounds, String text) {
            boolean pending = Boolean.TRUE.equals(button.getClientProperty(PENDING_KEY));
            boolean primary = Boolean.TRUE.equals(button.getClientProperty(PRIMARY_KEY));
            g.setColor(!button.isEnabled() ? DISABLED : pending ? PENDING : primary ? INPUT
                    : button.isSelected() ? SELECTED_TEXT : TEXT);
            BasicGraphicsUtils.drawStringUnderlineCharAt(g, text, button.getDisplayedMnemonicIndex(),
                    bounds.x, bounds.y + g.getFontMetrics().getAscent());
        }
        /** Defer focus styling to the surface or thumb painting code. */
        @Override protected void paintFocus(Graphics g, AbstractButton b, Rectangle view, Rectangle text, Rectangle icon) {
            // Focus is indicated by the same teal ring as the active states.
        }
    }

    /** Draw a rounded control surface with the supplied fill and border. */
    private static void rounded(Graphics graphics, JComponent component, Color fill, Color edge) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(fill);
        g.fillRoundRect(0, 0, component.getWidth(), component.getHeight(), 9, 9);
        g.setColor(edge);
        g.drawRoundRect(0, 0, component.getWidth() - 1, component.getHeight() - 1, 9, 9);
        g.dispose();
    }

    private static final class CheckIcon implements Icon {
        /** Draw the checkbox outline and its selection mark in the enabled or disabled palette. */
        @Override public int getIconWidth() { return 14; }
        @Override public int getIconHeight() { return 14; }
        @Override public void paintIcon(Component c, Graphics graphics, int x, int y) {
            AbstractButton button = (AbstractButton) c;
            Graphics2D g = (Graphics2D) graphics.create();
            g.translate(x, y);
            g.setColor(button.isSelected() ? (button.isEnabled() ? ACCENT : DISABLED) : INPUT);
            g.fillRoundRect(1, 1, 12, 12, 3, 3);
            g.setColor(Boolean.TRUE.equals(button.getClientProperty(PENDING_KEY)) ? PENDING : button.hasFocus() ? ACCENT : BORDER);
            g.drawRoundRect(1, 1, 12, 12, 3, 3);
            if (button.isSelected()) {
                g.setColor(INPUT);
                g.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.drawLine(4, 7, 6, 10);
                g.drawLine(6, 10, 11, 4);
            }
            g.dispose();
        }
    }

    private static final class ComboSkin extends BasicComboBoxUI {
        /** Build the compact chevron control for a combo box. */
        @Override protected JButton createArrowButton() {
            JButton arrow = new JButton() {
                /** Draw a small dropdown chevron. */
                @Override protected void paintComponent(Graphics g) {
                    int x = getWidth() / 2, y = getHeight() / 2;
                    g.setColor(isEnabled() ? TEXT : DISABLED);
                    g.drawLine(x - 3, y - 1, x, y + 2);
                    g.drawLine(x, y + 2, x + 3, y - 1);
                }
            };
            arrow.setBorder(null);
            arrow.setOpaque(false);
            arrow.setFocusable(false);
            arrow.setPreferredSize(new Dimension(19, 23));
            return arrow;
        }

        /** Paint the combo field and pending or focus border. */
        @Override public void paintCurrentValueBackground(Graphics g, Rectangle bounds, boolean focus) {
            boolean pending = Boolean.TRUE.equals(comboBox.getClientProperty(PENDING_KEY));
            rounded(g, comboBox, pending ? new Color(0x3a242c) : INPUT,
                    pending ? PENDING : focus ? ACCENT : BORDER);
        }

        /** Render the combo box selection with the review text colors. */
        @Override public void paintCurrentValue(Graphics g, Rectangle bounds, boolean focus) {
            Component label = comboBox.getRenderer().getListCellRendererComponent(listBox,
                    comboBox.getSelectedItem(), -1, false, false);
            if (label instanceof JLabel) {
                ((JLabel) label).setOpaque(false);
                ((JLabel) label).setBorder(null);
            }
            label.setFont(FONT);
            label.setForeground(!comboBox.isEnabled() ? DISABLED
                    : Boolean.TRUE.equals(comboBox.getClientProperty(PENDING_KEY)) ? PENDING : TEXT);
            currentValuePane.paintComponent(g, label, comboBox, bounds.x, bounds.y, bounds.width, bounds.height, true);
        }

        /** Build a styled dropdown whose height accounts for every visible row. */
        @Override protected ComboPopup createPopup() {
            BasicComboPopup popup = new BasicComboPopup(comboBox) {
                /** Calculate popup height from the styled fixed row height and insets. */
                @Override protected int getPopupHeightForRowCount(int maximumRows) {
                    // Swing otherwise sizes the popup from renderer heights.
                    // The styled list uses taller, fixed-height rows.
                    int rows = Math.min(maximumRows, list.getModel().getSize());
                    Insets insets = getInsets();
                    return rows * list.getFixedCellHeight() + insets.top + insets.bottom;
                }

                /** Apply the review palette and fixed row height to the dropdown list. */
                @Override protected void configureList() {
                    super.configureList();
                    list.setBackground(INPUT);
                    list.setForeground(TEXT);
                    list.setSelectionBackground(SELECTED);
                    list.setSelectionForeground(SELECTED_TEXT);
                    list.setFixedCellHeight(24);
                    list.setFont(FONT);
                }
            };
            popup.setLightWeightPopupEnabled(false);
            popup.setBorder(BorderFactory.createLineBorder(BORDER));
            return popup;
        }
    }

    /** Use a private anti-aliased graphics context for rounded slider controls. */
    private static Graphics2D sliderGraphics(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        return g;
    }

    /** Draw a bordered track with an accent fill clipped to its rounded interior. */
    private static void paintRail(Graphics2D g, int x, int center, int width, int height,
            int from, int to, Color active) {
        if (width <= 2) return;
        int top = center - height / 2;
        g.setColor(TRACK_BORDER);
        g.fillRoundRect(x, top, width, height, height, height);
        java.awt.geom.RoundRectangle2D inner = new java.awt.geom.RoundRectangle2D.Double(
                x + 1, top + 1, width - 2, height - 2, height - 2, height - 2);
        g.setColor(TRACK);
        g.fill(inner);
        Graphics2D accent = (Graphics2D) g.create();
        accent.clip(inner);
        accent.setColor(active);
        accent.fillRect(from, top, Math.max(0, to - from), height);
        accent.dispose();
    }

    private static final class SliderSkin extends BasicSliderUI {
        /** Attach the review slider delegate to this slider. */
        SliderSkin(JSlider slider) { super(slider); }
        /** Draw the slider rail from the native delegate's track geometry. */
        @Override protected Dimension getThumbSize() { return new Dimension(THUMB_SIZE, THUMB_SIZE); }
        @Override public void paintTrack(Graphics graphics) {
            Graphics2D g = sliderGraphics(graphics);
            int center = trackRect.y + trackRect.height / 2;
            int left = Math.max(0, trackRect.x - thumbRect.width / 2 + 1);
            paintRail(g, left, center, slider.getWidth() - left * 2, TRACK_HEIGHT, left,
                    thumbRect.x + thumbRect.width / 2, sliderColor());
            g.dispose();
        }
        /** Draw the round control at Chrome's slider-thumb size. */
        @Override public void paintThumb(Graphics graphics) {
            Graphics2D g = sliderGraphics(graphics);
            g.setColor(sliderColor());
            g.fillOval(thumbRect.x, thumbRect.y, thumbRect.width, thumbRect.height);
            g.dispose();
        }

        /** Choose the rail fill and thumb color from the slider's current state. */
        private Color sliderColor() {
            return !slider.isEnabled() ? DISABLED
                    : Boolean.TRUE.equals(slider.getClientProperty(PENDING_KEY)) ? PENDING : ACCENT;
        }
        /** Defer focus styling to the surface or thumb painting code. */
        @Override public void paintFocus(Graphics g) {
            g.setColor(ACCENT);
            g.drawRoundRect(1, 1, slider.getWidth() - 3, slider.getHeight() - 3, 5, 5);
        }
    }

    private static final class TabSkin extends BasicTabbedPaneUI {
        /** Set compact tab padding and insets when installing the tab delegate. */
        @Override protected void installDefaults() {
            super.installDefaults();
            tabAreaInsets = new Insets(1, 14, 0, 0);
            tabInsets = new Insets(7, 11, 8, 11);
            selectedTabPadInsets = new Insets(0, 0, 0, 0);
            contentBorderInsets = new Insets(1, 0, 0, 0);
        }

        /** Draw the divider between the tabs and the content area. */
        @Override protected void paintContentBorder(Graphics g, int placement, int selectedIndex) {
            int y = calculateTabAreaHeight(placement, runCount, maxTabHeight);
            g.setColor(LINE);
            g.drawLine(0, y, tabPane.getWidth(), y);
        }

        /** Fill the tab with the shared review panel color. */
        @Override protected void paintTabBackground(Graphics g, int placement, int index,
                int x, int y, int w, int h, boolean selected) {
            g.setColor(PANEL);
            g.fillRect(x, y, w, h);
        }

        /** Draw the accent underline under the selected tab. */
        @Override protected void paintTabBorder(Graphics g, int placement, int index,
                int x, int y, int w, int h, boolean selected) {
            if (selected) {
                g.setColor(ACCENT);
                g.fillRect(x, y + h - 2, w, 2);
            }
        }

        /** Draw control text once using the palette selected for its enabled and selected state. */
        @Override protected void paintText(Graphics g, int placement, Font font, FontMetrics metrics,
                int index, String title, Rectangle r, boolean selected) {
            g.setFont(font);
            g.setColor(selected ? SELECTED_TEXT : TEXT);
            g.drawString(title, r.x, r.y + metrics.getAscent());
        }
    }

    /** Two handles share the range rail. Space selects a handle for keyboard edits. */
    static final class RangeControl extends JComponent implements HistogramSurface {
        private final BoundedRangeModel low;
        private final BoundedRangeModel high;
        private boolean lowerActive = true;

        /** Connect two slider models to one dual-thumb range surface. */
        RangeControl(BoundedRangeModel low, BoundedRangeModel high) {
            this.low = low;
            this.high = high;
            setFocusable(true);
            setPreferredSize(new Dimension(120, 24));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
            setToolTipText("Drag the display limits. Use Space to switch handles, then Left or Right to adjust.");
            low.addChangeListener(event -> repaint());
            high.addChangeListener(event -> repaint());
            java.awt.event.MouseAdapter mouse = new java.awt.event.MouseAdapter() {
                /** Focus the range control and choose the thumb closest to the pointer. */
                @Override public void mousePressed(java.awt.event.MouseEvent event) {
                    requestFocusInWindow();
                    int x = event.getX();
                    lowerActive = Math.abs(x - xPosition(low.getValue())) <= Math.abs(x - xPosition(high.getValue()));
                    moveTo(valueAt(x));
                }

                /** Move the active range thumb to the new pointer position. */
                @Override public void mouseDragged(java.awt.event.MouseEvent event) {
                    moveTo(valueAt(event.getX()));
                }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
            addKeyListener(new java.awt.event.KeyAdapter() {
                /** Switch thumbs with Space and nudge the active thumb with an arrow key. */
                @Override public void keyPressed(java.awt.event.KeyEvent event) {
                    int code = event.getKeyCode();
                    if (code == java.awt.event.KeyEvent.VK_SPACE) lowerActive = !lowerActive;
                    else if (code == java.awt.event.KeyEvent.VK_LEFT || code == java.awt.event.KeyEvent.VK_RIGHT) {
                        int step = event.isShiftDown() ? 25 : 5;
                        moveTo((lowerActive ? low : high).getValue() + (code == java.awt.event.KeyEvent.VK_LEFT ? -step : step));
                    } else return;
                    event.consume();
                    repaint();
                }
            });
            addFocusListener(new java.awt.event.FocusAdapter() {
                /** Repaint to remove the focused-thumb marker. */
                @Override public void focusGained(java.awt.event.FocusEvent e) { repaint(); }
                @Override public void focusLost(java.awt.event.FocusEvent e) { repaint(); }
            });
        }

        /** Convert a normalized slider value into its horizontal screen position. */
        private int xPosition(int value) { return THUMB_RADIUS + value * Math.max(1, getWidth() - THUMB_SIZE) / 1000; }
        /** Convert a horizontal pointer position into a normalized slider value. */
        private int valueAt(int x) { return (int) Math.round(1000.0 * (x - THUMB_RADIUS) / Math.max(1, getWidth() - THUMB_SIZE)); }

        /** Move the active thumb while respecting the other range limit. */
        private void moveTo(int value) {
            if (lowerActive) low.setValue(Math.max(0, Math.min(high.getValue() - 1, value)));
            else high.setValue(Math.min(1000, Math.max(low.getValue() + 1, value)));
        }

        /** Paint both range thumbs and show which one has keyboard focus. */
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int y = getHeight() / 2, start = xPosition(low.getValue()), end = xPosition(high.getValue());
            paintRail(g, 1, y, Math.max(0, getWidth() - 2), TRACK_HEIGHT, start, end, ACCENT);
            g.setColor(ACCENT);
            g.fillOval(start - THUMB_RADIUS, y - THUMB_RADIUS, THUMB_SIZE, THUMB_SIZE);
            g.fillOval(end - THUMB_RADIUS, y - THUMB_RADIUS, THUMB_SIZE, THUMB_SIZE);
            if (hasFocus()) {
                int x = lowerActive ? start : end;
                g.setColor(TEXT);
                g.drawOval(x - THUMB_RADIUS, y - THUMB_RADIUS, THUMB_SIZE - 1, THUMB_SIZE - 1);
            }
            g.dispose();
        }
    }

    private static final class ScrollbarSkin extends BasicScrollBarUI {
        /** Create a zero-size scrollbar arrow placeholder. */
        @Override protected void configureScrollBarColors() { trackColor = PANEL; }
        @Override protected JButton createDecreaseButton(int direction) { return noArrow(); }
        @Override protected JButton createIncreaseButton(int direction) { return noArrow(); }
        private JButton noArrow() {
            JButton button = new JButton();
            button.setPreferredSize(new Dimension(0, 0));
            return button;
        }
        /** Draw the review thumb in the current slider or scrollbar thumb bounds. */
        @Override protected void paintThumb(Graphics g, JComponent c, Rectangle bounds) {
            if (!c.isEnabled() || bounds.isEmpty()) return;
            g.setColor(BORDER);
            g.fillRoundRect(bounds.x + 1, bounds.y + 1, Math.max(2, bounds.width - 2),
                    Math.max(2, bounds.height - 2), 6, 6);
        }
        /** Report the component's preferred dimensions for the current layout. */
        @Override public Dimension getPreferredSize(JComponent c) { return new Dimension(9, 9); }
    }

    /** A read-only text area wraps to the sidebar width and anchors at its bottom. */
    static final class Hint extends JTextArea {
        /** Wrap the bottom-aligned help text to the width of its sidebar. */
        Hint() {
            setFont(FONT.deriveFont(13f));
            setForeground(MUTED);
            setBackground(PANEL);
            setEditable(false);
            setFocusable(false);
            setLineWrap(true);
            setWrapStyleWord(true);
            setBorder(new CompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, LINE),
                    new EmptyBorder(10, 16, 10, 16)));
        }
        /** Report the component's preferred dimensions for the current layout. */
        @Override public Dimension getPreferredSize() {
            int width = getParent() == null || getParent().getWidth() <= 0 ? 227 : getParent().getWidth() - 1;
            Insets insets = getInsets();
            javax.swing.text.View view = getUI().getRootView(this);
            view.setSize(Math.max(1, width - insets.left - insets.right), Short.MAX_VALUE);
            int height = (int) Math.ceil(view.getPreferredSpan(javax.swing.text.View.Y_AXIS));
            return new Dimension(width, height + insets.top + insets.bottom);
        }
    }

    /** Width-tracking vertical column for sidebars, including when a scrollbar appears. */
    static final class Column extends JPanel implements Scrollable {
        /** Build a vertically stacked scrollable sidebar column. */
        Column() {
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
            setBorder(new EmptyBorder(16, 16, 16, 16));
        }
        /** Align sidebar controls to the leading edge when they are added. */
        @Override protected void addImpl(Component child, Object constraints, int index) {
            if (child instanceof JComponent) ((JComponent) child).setAlignmentX(LEFT_ALIGNMENT);
            super.addImpl(child, constraints, index);
        }
        /** Allow sidebar content to extend beyond the viewport height. */
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int orientation, int direction) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int orientation, int direction) { return Math.max(16, r.height - 16); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    /** Two tool groups share a row when they fit, with history kept to the right. */
    static final class ToolStrip extends JPanel {
        private final JComponent tools;
        private final JComponent actions;
        /** Arrange the editing tools and action controls as independently measured groups. */
        ToolStrip(JComponent tools, JComponent actions) {
            super(null);
            this.tools = tools;
            this.actions = actions;
            add(tools);
            add(actions);
            setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, LINE));
            addComponentListener(new java.awt.event.ComponentAdapter() {
                /** Revalidate the toolbar when its row count changes with the width. */
                @Override public void componentResized(java.awt.event.ComponentEvent event) {
                    if (getHeight() != getPreferredSize().height) revalidate();
                }
            });
        }
        /** Check whether the two toolbar groups fit side by side. */
        private boolean wraps(int width) {
            return width > 0 && tools.getPreferredSize().width + actions.getPreferredSize().width + 14 > width;
        }

        /** Measure the height needed when the tool group wraps to the available width. */
        private int toolHeight(int width) {
            if (width <= 0) return tools.getPreferredSize().height;
            int height = 3, line = 0, used = 0;
            for (Component child : tools.getComponents()) {
                if (!child.isVisible()) continue;
                Dimension size = child.getPreferredSize();
                if (used > 0 && used + 6 + size.width > width) {
                    height += line + 3;
                    used = line = 0;
                }
                used += (used == 0 ? 0 : 6) + size.width;
                line = Math.max(line, size.height);
            }
            return height + line + 3;
        }

        /** Report the component's preferred dimensions for the current layout. */
        @Override public Dimension getPreferredSize() {
            int width = getParent() == null ? 0 : getParent().getWidth();
            int leftHeight = toolHeight(Math.max(0, width - 24));
            int rightHeight = actions.getPreferredSize().height;
            return new Dimension(0, (wraps(width) ? leftHeight + rightHeight + 8 : Math.max(leftHeight, rightHeight) + 10));
        }

        /** Place the tools and actions on one or more rows based on the current width. */
        @Override public void doLayout() {
            Dimension a = tools.getPreferredSize(), b = actions.getPreferredSize();
            int width = Math.max(0, getWidth() - 12);
            int toolWidth = Math.min(width, a.width);
            int toolHeight = toolHeight(Math.max(0, toolWidth - 12));
            boolean split = wraps(getWidth());
            int height = Math.max(toolHeight, b.height);
            tools.setBounds(6, split ? 4 : 4 + (height - toolHeight) / 2, toolWidth, toolHeight);
            actions.setBounds(Math.max(6, getWidth() - 6 - b.width),
                    split ? 4 + toolHeight : 4 + (height - b.height) / 2,
                    Math.min(width, b.width), b.height);
        }
    }
}
