package dev.arahet.idea;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.wm.WindowManager;
import com.intellij.ui.jcef.JBCefApp;
import com.intellij.ui.jcef.JBCefBrowser;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.handler.CefLoadHandlerAdapter;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSlider;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Floating, semi-transparent, always-on-top diagram window. Undecorated, never takes focus when
 * shown; a top bar to drag it, an opacity slider (30–100 %, remembered), Fit and close; a bottom-right grip to resize.
 * The diagram is drawn by {@code arahet/diagram-view.html} in JCEF; {@link #show} calls its {@code cwShow}. EDT only.
 */
final class DiagramWindow implements Disposable {
    private static final String KEY_OPACITY = "arahet.codewalk.diagram.opacity", KEY_BOUNDS = "arahet.codewalk.diagram.bounds";
    private final Project project;
    private final PropertiesComponent props;
    private final Runnable onClosed;
    private final java.util.function.Consumer<String> nav;   // sends a player command (prev, play, ...)
    private JButton playButton;
    private boolean playing;
    private JDialog dialog;
    private JBCefBrowser browser;
    private boolean loaded;
    private String pendingJs;
    private final JLabel title = new JLabel("Codewalk diagram");
    private java.util.function.Consumer<String> onPartClick = part -> {};   // click a part -> its code
    private com.intellij.ui.jcef.JBCefJSQuery clickQuery;

    void setOnPartClick(java.util.function.Consumer<String> handler) { onPartClick = handler == null ? part -> {} : handler; }
    private static final com.intellij.openapi.diagnostic.Logger LOG = com.intellij.openapi.diagnostic.Logger.getInstance(DiagramWindow.class);
    private String titleText = "Codewalk diagram";
    private javax.swing.Timer noteTimer;

    /** Shows a short result in the window's own strip for 6 s (e.g. where a click on a part led). EDT only. */
    void note(String text) {
        if (noteTimer != null) noteTimer.stop();
        title.setText(text);
        title.setToolTipText(dev.arahet.idea.core.UiText.plain(text));
        noteTimer = new javax.swing.Timer(6000, e -> { title.setText(titleText); title.setToolTipText(null); });
        noteTimer.setRepeats(false);
        noteTimer.start();
    }

    DiagramWindow(Project project, Runnable onClosed, java.util.function.Consumer<String> nav) {
        this.project = project;
        title.putClientProperty("html.disable", Boolean.TRUE);           // the diagram title comes from the walk
        this.nav = nav;
        this.props = PropertiesComponent.getInstance(project);
        this.onClosed = onClosed;
    }

    boolean isShowing() { return dialog != null && dialog.isVisible(); }

    // for the MCP tools (status, Fit)
    java.awt.Rectangle bounds() { return dialog == null ? null : dialog.getBounds(); }
    int opacityPercent() { return props.getInt(KEY_OPACITY, 70); }
    String stripText() { return title.getText(); }
    void fit() { run("window.cwFit();"); }

    /** Keeps the window's Play/Pause button in step with the player. */
    void setPlaying(boolean nowPlaying) {
        playing = nowPlaying;
        if (playButton != null) { playButton.setText(playing ? "⏸" : "▶"); playButton.setToolTipText(playing ? "Pause" : "Play"); }
    }

    void setVisible(boolean visible) {
        if (visible) { build(); if (dialog != null) dialog.setVisible(true); }
        else if (dialog != null) dialog.setVisible(false);
    }

    /** Shows a diagram (svg text) with the phrase's components and focus labels marked. Null svg = "no diagram". */
    void show(String diagramTitle, String svg, List<String> components, List<String> focus) {
        JsonObject d = new JsonObject();
        d.addProperty("title", diagramTitle == null ? "" : diagramTitle);
        if (svg != null) d.addProperty("svg", svg); else d.add("svg", com.google.gson.JsonNull.INSTANCE);
        JsonArray c = new JsonArray(); if (components != null) components.forEach(c::add); d.add("components", c);
        JsonArray f = new JsonArray(); if (focus != null) focus.forEach(f::add); d.add("focus", f);
        titleText = diagramTitle == null || diagramTitle.isBlank() ? "Codewalk diagram" : diagramTitle;
        if (noteTimer == null || !noteTimer.isRunning()) title.setText(titleText);
        run(clickBridge() + "window.cwShow(" + d + ");");                 // the click bridge goes with every drawing
    }

    /** JS that (re)defines window.cwClick → the IDE; repeated with each drawing so a reload can never lose it. */
    private String clickBridge() {
        return clickQuery == null ? "" : "window.cwClick = function(name) { " + clickQuery.inject("name") + " };";
    }

    private void run(String js) {
        if (browser == null) { pendingJs = js; return; }
        if (!loaded) { pendingJs = js; return; }
        CefBrowser cef = browser.getCefBrowser();
        cef.executeJavaScript(js, cef.getURL(), 0);
    }

    private void build() {
        if (dialog != null || project.isDisposed()) return;
        if (!JBCefApp.isSupported()) return;
        Frame owner = WindowManager.getInstance().getFrame(project);
        // IDEA must stay below other apps: an always-on-top window (even owned) dragged IDEA into the topmost band on
        // Windows. A window owned by the IDE frame is already kept above that frame, and goes behind other apps with it.
        dialog = new JDialog(owner);
        dialog.setUndecorated(true);
        dialog.setFocusableWindowState(false);          // showing it never takes focus from the editor
        dialog.setDefaultCloseOperation(JDialog.HIDE_ON_CLOSE);

        browser = JBCefBrowser.createBuilder().setOffScreenRendering(true).build();
        Disposer.register(this, browser);
        clickQuery = com.intellij.ui.jcef.JBCefJSQuery.create((com.intellij.ui.jcef.JBCefBrowserBase) browser);
        Disposer.register(this, clickQuery);
        clickQuery.addHandler(part -> {
            LOG.info("Codewalk diagram click: " + part);
            ApplicationManager.getApplication().invokeLater(() -> { if (!project.isDisposed()) onPartClick.accept(part); });
            return null;
        });
        browser.getJBCefClient().addLoadHandler(new CefLoadHandlerAdapter() {
            @Override public void onLoadEnd(CefBrowser b, CefFrame frame, int httpStatusCode) {
                if (frame == null || !frame.isMain()) return;
                String inject = "window.cwClick = function(name) { " + clickQuery.inject("name") + " };";
                b.executeJavaScript(inject, b.getURL(), 0);
                ApplicationManager.getApplication().invokeLater(() -> {
                    loaded = true;
                    if (pendingJs != null) { String js = pendingJs; pendingJs = null; run(js); }
                });
            }
        }, browser.getCefBrowser());
        browser.loadHTML(viewHtml());

        JPanel bar = new JPanel(new BorderLayout());
        bar.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 2));
        bar.setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        right.setOpaque(false);
        JSlider opacity = new JSlider(30, 100, props.getInt(KEY_OPACITY, 70));
        opacity.setToolTipText("Opacity");
        opacity.setPreferredSize(new java.awt.Dimension(90, opacity.getPreferredSize().height));
        opacity.addChangeListener(e -> { props.setValue(KEY_OPACITY, opacity.getValue(), 70); applyOpacity(opacity.getValue()); });
        JButton fit = CodewalkPanel.small("Fit", "Fit the whole diagram", () -> run("window.cwFit();"));
        JButton close = CodewalkPanel.small("×", "Hide the diagram window", () -> { dialog.setVisible(false); if (onClosed != null) onClosed.run(); });
        right.add(opacity); right.add(fit); right.add(close);
        // Navigation in the same top strip
        JPanel navRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 2, 0));
        navRow.setOpaque(false);
        navRow.add(CodewalkPanel.small("⏮", "Previous chapter", () -> nav.accept("prev-chapter")));
        navRow.add(CodewalkPanel.small("◀◀", "Previous topic", () -> nav.accept("prev-item")));
        navRow.add(CodewalkPanel.small("◀", "Previous phrase", () -> nav.accept("prev")));
        playButton = CodewalkPanel.small("▶", "Play", () -> nav.accept(playing ? "pause" : "play"));
        navRow.add(playButton);
        navRow.add(CodewalkPanel.small("▶", "Next phrase", () -> nav.accept("next")));
        navRow.add(CodewalkPanel.small("▶▶", "Next topic", () -> nav.accept("next-item")));
        navRow.add(CodewalkPanel.small("⏭", "Next chapter", () -> nav.accept("next-chapter")));
        title.setMinimumSize(new java.awt.Dimension(40, 10));
        JPanel left = new JPanel(new BorderLayout());
        left.setOpaque(false);
        left.add(title, BorderLayout.CENTER);
        left.add(navRow, BorderLayout.EAST);
        bar.add(left, BorderLayout.CENTER);
        bar.add(right, BorderLayout.EAST);
        setPlaying(playing);
        // The diagram window itself could not be moved. Moving now uses IDEA's own WindowMoveListener (the one
        // its undecorated popups use), on a visible grip and on every non-button part of the strip; the place is saved
        // whenever the window moves.
        JLabel handle = new JLabel(" ⠿ ");
        handle.setToolTipText("Drag to move the diagram window");
        handle.setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
        left.add(handle, BorderLayout.WEST);
        com.intellij.ui.WindowMoveListener mover = new com.intellij.ui.WindowMoveListener(bar);
        for (JComponent c : new JComponent[]{handle, bar, left, navRow, right, title}) mover.installTo(c);
        dialog.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentMoved(java.awt.event.ComponentEvent e) { saveBounds(); }
            @Override public void componentResized(java.awt.event.ComponentEvent e) { saveBounds(); }
        });

        JLabel grip = new JLabel("◢");
        grip.setForeground(Color.GRAY);
        grip.setCursor(Cursor.getPredefinedCursor(Cursor.SE_RESIZE_CURSOR));
        MouseAdapter resizer = new MouseAdapter() {
            Point start;
            @Override public void mousePressed(MouseEvent e) { start = e.getLocationOnScreen(); }
            @Override public void mouseDragged(MouseEvent e) {
                Point now = e.getLocationOnScreen();
                dialog.setSize(Math.max(260, dialog.getWidth() + now.x - start.x), Math.max(180, dialog.getHeight() + now.y - start.y));
                start = now;
            }
            @Override public void mouseReleased(MouseEvent e) { saveBounds(); }
        };
        grip.addMouseListener(resizer); grip.addMouseMotionListener(resizer);
        JPanel south = new JPanel(new BorderLayout());
        south.add(grip, BorderLayout.EAST);

        JPanel content = new JPanel(new BorderLayout());
        content.setBorder(BorderFactory.createLineBorder(new Color(0x376dff), 1));
        content.add(bar, BorderLayout.NORTH);
        browser.getComponent().setBackground(Color.WHITE);       // white behind the diagram in every theme
        content.add(browser.getComponent(), BorderLayout.CENTER);
        content.add(south, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.setBounds(initialBounds(owner));
        applyOpacity(opacity.getValue());
    }

    private void applyOpacity(int percent) {
        if (dialog == null) return;
        GraphicsDevice gd = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
        if (gd.isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.TRANSLUCENT)) dialog.setOpacity(percent / 100f);
    }

    private Rectangle initialBounds(Frame owner) {
        String saved = props.getValue(KEY_BOUNDS);
        if (saved != null) {
            String[] p = saved.split(",");
            try {
                if (p.length == 4) {
                    Rectangle r = new Rectangle(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
                    for (GraphicsDevice gd : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices())   // review: not off-screen
                        if (gd.getDefaultConfiguration().getBounds().intersects(new Rectangle(r.x, r.y, Math.max(1, r.width), 30))) return r;
                }
            } catch (NumberFormatException ignored) {}
        }
        // review F1: 560 x 380 left the top strip's buttons no room and the diagram too small: larger, within the IDE window
        Rectangle o = owner != null ? owner.getBounds() : new Rectangle(0, 0, 1400, 900);
        int w = Math.max(com.intellij.util.ui.JBUI.scale(560), Math.min(com.intellij.util.ui.JBUI.scale(880), o.width - com.intellij.util.ui.JBUI.scale(80)));
        int h = Math.max(com.intellij.util.ui.JBUI.scale(380), Math.min(com.intellij.util.ui.JBUI.scale(580), o.height - com.intellij.util.ui.JBUI.scale(160)));
        return new Rectangle(o.x + (o.width - w) / 2, o.y + com.intellij.util.ui.JBUI.scale(90), w, h);
    }

    private void saveBounds() {
        if (dialog == null) return;
        Rectangle b = dialog.getBounds();
        props.setValue(KEY_BOUNDS, b.x + "," + b.y + "," + b.width + "," + b.height);
    }

    private static String viewHtml() {
        try (InputStream in = DiagramWindow.class.getResourceAsStream("/arahet/diagram-view.html")) {
            return in == null ? "<html><body>diagram view missing</body></html>" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "<html><body>diagram view unreadable</body></html>";
        }
    }

    @Override public void dispose() {
        if (noteTimer != null) noteTimer.stop();
        if (dialog != null) { saveBounds(); dialog.dispose(); dialog = null; }
    }
}
