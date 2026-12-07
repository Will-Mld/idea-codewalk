package dev.arahet.idea;

import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;

import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.text.View;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Insets;

/**
 * Plain text that wraps at the width it is given and asks for the height that needs (found by the onboarding tests,
 * An HTML JBLabel keeps a one-line height, so in a narrow tool window the rest of the text was cut off; its
 * auto-wrapping applies to copyable labels only). Looks like a label: label font and colour, no border, not focusable.
 * Long words such as paths are broken inside the word.
 */
final class WrapText extends JTextArea {
    private final int fallbackWidth;
    private int laidOutWidth = -1;

    WrapText(String text) { this(text, 360); }

    /** {@code fallbackWidth}: the width assumed before any layout has given one (dialogs). */
    WrapText(String text, int fallbackWidth) {
        super(text);
        this.fallbackWidth = fallbackWidth;
        setLineWrap(true);
        setWrapStyleWord(true);
        setEditable(false);
        setFocusable(false);
        setOpaque(false);
        setBorder(JBUI.Borders.empty());
        setFont(UIUtil.getLabelFont());
        setForeground(UIUtil.getLabelForeground());
    }

    @Override public void updateUI() {
        super.updateUI();
        setFont(UIUtil.getLabelFont());
        setForeground(UIUtil.getLabelForeground());
    }

    /** The width this text will get: its own once laid out, else its parent's inner width, else the fallback. */
    private int targetWidth() {
        if (getWidth() > 0) return getWidth();
        Container p = getParent();
        if (p != null && p.getWidth() > 0) {
            Insets in = p.getInsets();
            return Math.max(40, p.getWidth() - in.left - in.right);
        }
        return JBUI.scale(fallbackWidth);
    }

    @Override public Dimension getPreferredSize() {
        Insets in = getInsets();
        int w = targetWidth();
        View root = getUI().getRootView(this);
        root.setSize(Math.max(1, w - in.left - in.right), Integer.MAX_VALUE);
        int h = (int) Math.ceil(root.getPreferredSpan(View.Y_AXIS)) + in.top + in.bottom;
        return new Dimension(w, h);
    }

    @Override public Dimension getMinimumSize() { return new Dimension(JBUI.scale(40), getPreferredSize().height); }

    @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }

    /** A new width can need a new height: ask the parent to lay out again (once per width). */
    @Override public void setBounds(int x, int y, int width, int height) {
        super.setBounds(x, y, width, height);
        if (width > 0 && width != laidOutWidth) {
            laidOutWidth = width;
            if (getPreferredSize().height != height) SwingUtilities.invokeLater(() -> { revalidate(); repaint(); });
        }
    }
}
