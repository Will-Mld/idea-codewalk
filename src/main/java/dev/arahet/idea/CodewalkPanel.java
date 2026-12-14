package dev.arahet.idea;

import com.google.gson.JsonObject;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.jcef.JBCefApp;
import com.intellij.ui.jcef.JBCefBrowser;
import dev.arahet.idea.core.PathResolver;
import dev.arahet.idea.core.PlayerClient;
import dev.arahet.idea.core.PlayerEvent;
import dev.arahet.idea.core.WalkCatalog;
import dev.arahet.idea.core.WalkChanger;
import dev.arahet.idea.core.WalkIndex;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.Timer;
import javax.swing.KeyStroke;
import javax.swing.AbstractAction;
import java.awt.KeyboardFocusManager;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The native "Codewalk" panel (full controls in the right panel, a floating
 * semi-transparent diagram window, project-owned walks). The Codewalk page runs hidden (1×1 JCEF) only to play the
 * narration and spoken answers. The player is started for a walk of the open project through the launcher, or
 * attached to on a port. Talks only to 127.0.0.1. EDT only, except the marked background tasks.
 */
final class CodewalkPanel extends JPanel implements Disposable {
    static final com.intellij.openapi.util.Key<CodewalkPanel> KEY = com.intellij.openapi.util.Key.create("codewalk.panel");
    private int lastIndex = -1, lastTotal = -1;
    private String lastChapter;
    // MCP (CodewalkMcpTools; review MCP-01): a start in progress; a connection made by an MCP call (its automatic answers
    // never open a dialog); questions asked through MCP, matched to the ticket the tool returned (never a dialog either)
    private boolean starting, attaching, mcpConnection, mcpQuietCall;
    /** The current Start/Attach operation (re-review r3): a callback whose number is no longer current was canceled. */
    private long lifecycleOp;
    /** The walk file Start launched (null after Attach): loadWalk prefers it to a lookup by id. */
    private Path walkFile;
    private int mcpTicketSeq;
    /** An MCP ask is sent with source "idea-mcp:<this panel's nonce>:<ticket>"; the player keeps it in the question (re-review r2). */
    private final String mcpNonce = Long.toHexString(new java.security.SecureRandom().nextLong() & 0xffffffffffffL);
    private String currentDiagramUrl;
    private static final String KEY_PORT = "arahet.codewalk.port", KEY_FOLLOW = "arahet.codewalk.follow",
            KEY_DIAGRAM = "arahet.codewalk.diagram", KEY_CONNECTED = "arahet.codewalk.connectedBefore",
            KEY_WALK = "arahet.codewalk.walk", KEY_MODE = "arahet.codewalk.mode",   // mode: attach | start
            KEY_SOUND = "arahet.codewalk.sound",                                    // voice on or off, for all projects
            KEY_SCRIPT_FOLDED = "arahet.codewalk.scriptFolded",                     // the script (caption) folded, for all projects
            KEY_CONTENTS_FOLDED = "arahet.codewalk.contentsFolded", KEY_CHAPTERS_ONLY = "arahet.codewalk.chaptersOnly";   // the part below, and its tree
    private static final String DEFAULT_PORT = "60862";
    private static final String[] SPEEDS = {"0.75", "1", "1.25", "1.5", "2"};
    private static final String[] VOICES = {"en-US-AndrewNeural", "en-US-AvaNeural", "en-GB-RyanNeural"};   // replaced by outline.voices

    private final Project project;
    private final PropertiesComponent props;
    private final EditorFollower follower;
    private final DiagramWindow diagramWindow;
    private final String root;                                     // always the open project

    private final JComboBox<WalkCatalog.Entry> walks = new JComboBox<>();
    private final JButton startStop = new JButton("Start");
    private final JTextField portField = new JTextField(5);
    private final JLabel status = new JLabel("Pick a walk and press Start");
    private final JLabel chapter = new JLabel(" ");
    private final JLabel position = new JLabel(" ");
    private final JTextArea caption = new JTextArea(5, 24);
    private final javax.swing.JScrollPane captionPane = new JBScrollPane(caption);
    private final javax.swing.JToggleButton scriptToggle = new javax.swing.JToggleButton(), contentsToggle = new javax.swing.JToggleButton();
    private final JCheckBox chaptersOnly = new JCheckBox("Chapters only");
    private JPanel contentsRow;
    private final JButton play = new JButton("▶");
    private final JButton cont = new JButton("Continue ▶");
    private final JButton go = new JButton("Go to phrase");
    private final JCheckBox follow = new JCheckBox("Follow in editor", true);
    private final JCheckBox diagram = new JCheckBox("Diagram window", true);
    private final JComboBox<String> speed = new JComboBox<>(SPEEDS);
    private final JComboBox<String> voice = new JComboBox<>(VOICES);
    private final JCheckBox sound = new JCheckBox("Voice", true);
    private boolean soundReady = true;                                     // the player has recordings or may use Azure
    private final JTextField ask = new JTextField();
    private final JEditorPane qa = new JEditorPane("text/html", "");
    private final JPanel audioHolder = new JPanel(new BorderLayout());
    private final javax.swing.tree.DefaultMutableTreeNode tocRoot = new javax.swing.tree.DefaultMutableTreeNode("Contents");
    private final javax.swing.JTree toc = new javax.swing.JTree(tocRoot);
    private final Map<String, javax.swing.tree.TreePath> tocPaths = new HashMap<>();
    private Object openChapter;                                            // "Chapters only": the tree node of the chapter that is open
    private final JPanel center = new JPanel(new java.awt.CardLayout());   // the welcome card, or Contents / Q&A
    private static final int TAB_CONTENTS = 0, TAB_QA = 1;
    private final com.intellij.ui.components.JBTabbedPane tabs = new com.intellij.ui.components.JBTabbedPane();
    private WelcomeCard welcome;
    private boolean welcomeShown;
    private int failures;                                          // consecutive connection failures (auto-attach gives up)
    private boolean autoAttached;
    private final Timer idleTimer;

    private PlayerClient client;
    private JBCefBrowser audio;
    private String playerStatus;
    private long connectionGeneration, phraseSeq;
    private boolean disposed, updatingCombos;
    private String currentPhraseId, lastFollowedId, walkLoading, walkMissing, lastDiagramKey;
    private PlayerEvent.Phrase followAfterLoad;          // L1: a phrase that came while its walk (and so its root) was loading
    private String followNote, beforeFollowNote;         // L2: the status line's follow note, and what it replaced
    private String discussNote, beforeDiscuss;           // E1: the Discuss note, and what it replaced
    private boolean discussSeen;                         // the player has been in "discussing" since the note
    private long discussSeq;                             // which Discuss request the note belongs to (review R2-02 #2)
    // ✋ Discuss with a request: one change at a time. It shows in the Q&A tab as an entry of its own ("change-<n>").
    private int changeSeq;
    private String changing;                             // the entry whose change is being made, else null
    private java.util.concurrent.Future<?> changeTask;
    private Path pendingReload;                          // a new version that waits for the walk to pause
    private int pendingVersion;
    private boolean reloading;
    private String changeStatus;                         // what the status line says about it, until the walk goes on
    private boolean welcomeByUser;                       // F4: the card was opened with ?, not shown by itself
    private WalkIndex walk;
    private dev.arahet.idea.core.NativePlayer.Running running;     // the player this panel started (null if attached)
    // A question can have two answers on their way at once, so notes and clocks are kept per job: "<qid>:q" (quick answer)
    // and "<qid>:d" (Go deeper). With one note per question, a quick answer that arrived took away "Go deeper … is answering".
    private final Map<String, String> qaNote = new HashMap<>();     // job -> "answering…" / "failed: …"
    private final Map<String, Long> answeringSince = new HashMap<>(); // job -> start (nanoTime), for the seconds counter
    private final java.util.Set<String> changeAsked = new java.util.HashSet<>();  // qids that turned out to be a request for a change, passed on
    private final java.util.Set<String> deeperDone = new java.util.HashSet<>();   // qids Go deeper has answered: a later quick answer is dropped
    /** Source of a question sent straight to Go deeper (plus this panel's nonce: only the panel that asked runs it). */
    private static final String DEEPER_SOURCE = "idea-plugin:deeper:";
    private static final String NO_DEEPER = "No Go deeper session set (⚙ settings › Go deeper session)";
    /** Shows the seconds while an answer is on its way. */
    private final Timer answerClock = new Timer(1000, e -> { if (answeringSince.isEmpty()) ((Timer) e.getSource()).stop(); else renderQa(true); });
    private final java.util.Set<String> answering = new java.util.HashSet<>();
    private final java.util.Set<String> attempted = new java.util.HashSet<>();   // quick answers tried on this connection
    private final java.util.Set<String> declined = new java.util.HashSet<>();    // "Not now" this session: no dialog on reconnect
    private PlayerEvent.Phrase lastShownPhrase;                                   // for the diagram toggle
    private final List<java.util.concurrent.Future<?>> tasks = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile java.util.concurrent.Future<?> primingTask;   // the Codex priming run: ended when the project closes
    private final Map<String, String> svgCache = new HashMap<>();
    private final Map<String, JsonObject> questions = new LinkedHashMap<>();

    CodewalkPanel(Project project) {
        super(new BorderLayout());
        this.project = project;
        for (JLabel l : List.of(status, chapter, position)) l.putClientProperty("html.disable", Boolean.TRUE);   // walk text stays plain
        this.props = PropertiesComponent.getInstance(project);
        this.root = PathResolver.root(null, project.getBasePath(), SystemInfo.isWindows);
        if (dev.arahet.idea.core.ProcessEnv.path == null)                 // macOS: CLIs need the login shell's PATH
            ApplicationManager.getApplication().executeOnPooledThread(() -> dev.arahet.idea.core.ProcessEnv.path = CodewalkSettings.shellPath());
        this.follower = new EditorFollower(project);
        Disposer.register(this, follower);
        this.diagramWindow = new DiagramWindow(project, () -> { diagram.setSelected(false); props.setValue(KEY_DIAGRAM, false, true); }, cmd -> send(cmd, null));
        Disposer.register(this, diagramWindow);
        diagramWindow.setOnPartClick(this::openPartCode);

        // walk bar
        JButton refresh = small("↻", "Look for walks in this project again", this::loadCatalog);
        startStop.addActionListener(e -> { if (running != null) stopPlayer(); else startPlayer(); });
        portField.setText(props.getValue(KEY_PORT, DEFAULT_PORT));
        JButton attach = new JButton("Attach");
        attach.setToolTipText("Connect to a player that is already running on this port");
        attach.addActionListener(e -> { props.setValue(KEY_MODE, "attach"); attach(); });
        JPanel walkRow = new JPanel(new BorderLayout(4, 0));          // the combo shrinks; Start always stays visible
        walkRow.add(new JLabel(" Walk"), BorderLayout.WEST);
        walkRow.add(walks, BorderLayout.CENTER);
        JButton newWalk = small("＋", "New walk: let Codex or Claude write a walk for this project from a prompt…", () ->
                GenerateWalk.open(project, root, engineDir(), file -> { if (file != null && !disposed) { props.setValue(KEY_WALK, file.toString()); loadCatalog(); } }));
        JButton share = small("⇅", "Export this walk to a file for someone else, or import one…", null);
        share.addActionListener(e -> shareMenu().show(share, 0, share.getHeight()));
        walkRow.add(row(newWalk, refresh, share, startStop), BorderLayout.EAST);
        walks.setPrototypeDisplayValue(null);
        walks.setRenderer(new javax.swing.DefaultListCellRenderer() {       // a row is cut to fit: the tooltip has the whole name and its version
            @Override public Component getListCellRendererComponent(javax.swing.JList<?> list, Object value, int index, boolean selected, boolean focus) {
                JComponent c = (JComponent) super.getListCellRendererComponent(list, value, index, selected, focus);
                c.setToolTipText(value instanceof WalkCatalog.Entry e ? e.tooltip() : null);
                return c;
            }
        });
        walks.addPopupMenuListener(new javax.swing.event.PopupMenuListener() {
            @Override public void popupMenuWillBecomeVisible(javax.swing.event.PopupMenuEvent e) {
                if (walks.getUI().getAccessibleChild(walks, 0) instanceof javax.swing.plaf.basic.ComboPopup popup)
                    javax.swing.ToolTipManager.sharedInstance().registerComponent(popup.getList());   // so that the rows' tooltips show
            }
            @Override public void popupMenuWillBecomeInvisible(javax.swing.event.PopupMenuEvent e) {}
            @Override public void popupMenuCanceled(javax.swing.event.PopupMenuEvent e) {}
        });
        walks.addItemListener(e -> walkTooltip());
        walks.setMinimumSize(new Dimension(80, walks.getPreferredSize().height));
        // Attach is not needed in the panel; it stays as a title action for players started elsewhere

        // header and caption
        chapter.setFont(chapter.getFont().deriveFont(Font.BOLD));
        caption.setLineWrap(true); caption.setWrapStyleWord(true); caption.setEditable(false);
        caption.setFont(caption.getFont().deriveFont(caption.getFont().getSize2D() + 3f));
        caption.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        caption.setName("script-text");
        foldHeader(scriptToggle, "script-toggle", "Script", "Folds or unfolds the text of the phrase that is being spoken");
        foldHeader(contentsToggle, "contents-toggle", "Contents", "Folds or unfolds the contents and the questions and answers");
        contentsToggle.addActionListener(e -> setContentsFolded(contentsToggle.isSelected(), true));
        chaptersOnly.setName("chapters-only");
        chaptersOnly.setToolTipText("Fold the contents to the chapter titles. Only the chapter that is playing stays open");
        chaptersOnly.setSelected(PropertiesComponent.getInstance().getBoolean(KEY_CHAPTERS_ONLY, false));
        chaptersOnly.addActionListener(e -> {
            PropertiesComponent.getInstance().setValue(KEY_CHAPTERS_ONLY, chaptersOnly.isSelected(), false);
            foldTree();
        });
        scriptToggle.addActionListener(e -> setScriptFolded(scriptToggle.isSelected()));
        setScriptFolded(PropertiesComponent.getInstance().getBoolean(KEY_SCRIPT_FOLDED, false), false);

        // controls
        play.addActionListener(e -> send(isPlaying() ? "pause" : "play", null));
        cont.addActionListener(e -> send("continue", null));
        cont.setVisible(false);
        compact(play); compact(cont);
        JPanel nav1 = wrapRow(button("⏮", "prev-chapter", "Previous chapter"), button("◀◀", "prev-item", "Previous topic"), button("◀", "prev", "Previous phrase"), play,
                button("▶", "next", "Next phrase"), button("▶▶", "next-item", "Next topic"), button("⏭", "next-chapter", "Next chapter"), cont);
        JButton discuss = small("✋ Discuss", "Stop and say what should change in this walk: an agent writes a new version, and you go on from here (D)", null);
        discuss.addActionListener(e -> stopAndDiscuss());
        speed.setSelectedItem("1");
        speed.addActionListener(e -> { if (!updatingCombos) { JsonObject a = new JsonObject(); a.addProperty("value", Double.parseDouble((String) speed.getSelectedItem())); send("speed", a); } });
        voice.addActionListener(e -> { if (!updatingCombos) { JsonObject a = new JsonObject(); a.addProperty("value", (String) voice.getSelectedItem()); send("voice", a); } });
        sound.setToolTipText("Voice on or off (M). Off: the text shows and moves on by itself, and no text goes to Azure Speech");
        sound.setSelected(PropertiesComponent.getInstance().getBoolean(KEY_SOUND, true));
        voice.setEnabled(sound.isSelected());
        sound.addActionListener(e -> soundToggled());
        JPanel nav3 = wrapRow(discuss, new JLabel("Speed"), speed, sound, voice);
        for (JComponent c : new JComponent[]{speed, voice}) c.setFont(c.getFont().deriveFont(c.getFont().getSize2D() - 1f));

        // toggles
        follow.setSelected(props.getBoolean(KEY_FOLLOW, true));
        follow.addActionListener(e -> {
            props.setValue(KEY_FOLLOW, follow.isSelected(), true);
            if (!follow.isSelected()) {
                follower.reset(); go.setVisible(false);
                ++phraseSeq; followAfterLoad = null; setFollowNote(null);   // review L1L2-01 #2, #4: no late lookup, no stale note
            }
        });
        diagram.setSelected(props.getBoolean(KEY_DIAGRAM, true));
        diagram.addActionListener(e -> diagramToggled());
        go.setVisible(false);
        go.addActionListener(e -> { if (follow.isSelected() && follower.jumpPending()) setFollowNote(null); go.setVisible(follower.hasPending()); });
        JPanel toggles = wrapRow(follow, diagram, go);

        // ask
        JButton askButton = new JButton("Ask");
        askButton.setToolTipText("A quick answer (Enter). If you ask for a change to the walk, an agent makes it");
        askButton.addActionListener(e -> sendQuestion(false));
        ask.addActionListener(e -> sendQuestion(false));
        JButton deeperButton = new JButton("Go deeper");
        deeperButton.setToolTipText("Send the question straight to your Go deeper session, without a quick answer first. A copy of that session answers here; nothing shows in the session itself");
        deeperButton.addActionListener(e -> sendQuestion(true));
        JButton stopAnswer = new JButton("Stop answer");
        stopAnswer.addActionListener(e -> send("stop-answer", null));
        JPanel askRow = new JPanel(new BorderLayout(4, 0));
        askRow.add(new JLabel("Ask"), BorderLayout.WEST); askRow.add(ask, BorderLayout.CENTER);
        askRow.add(wrapRow(askButton, deeperButton, stopAnswer), BorderLayout.SOUTH);   // own line: the field keeps its width in a narrow panel
        qa.setEditable(false);
        qa.addHyperlinkListener(e -> {
            if (e.getEventType() != javax.swing.event.HyperlinkEvent.EventType.ACTIVATED || e.getDescription() == null) return;
            if (e.getDescription().startsWith("change:")) { JsonObject q = questions.get(e.getDescription().substring(7)); if (q != null) changeFrom(q); return; }
            if (e.getDescription().startsWith("cancel:")) { cancelChange(e.getDescription().substring(7)); return; }
            if (e.getDescription().startsWith("deeper:")) { JsonObject q = questions.get(e.getDescription().substring(7)); if (q != null) answer(q, true); }
        });

        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        for (JComponent c : new JComponent[]{walkRow, row(status), row(chapter, position)}) top.add(left(c));
        top.add(left(row(scriptToggle)));
        top.add(left(captionPane));
        contentsRow = row(contentsToggle, chaptersOnly);
        for (JComponent c : new JComponent[]{nav1, nav3, toggles, askRow, contentsRow}) top.add(left(c));
        add(top, BorderLayout.NORTH);
        // D in the panel = Stop & discuss (the Codewalk page's shortcut). Not while typing in a text field, and not in the
        // walk list or the contents tree, where typing finds an entry: disabled there, so they get the key.
        shortcut(java.awt.event.KeyEvent.VK_D, "codewalk-discuss", this::stopAndDiscuss);
        shortcut(java.awt.event.KeyEvent.VK_M, "codewalk-sound", sound::doClick);
        project.putUserData(KEY, this);
        toc.setRootVisible(false);
        toc.setShowsRootHandles(true);
        toc.setToolTipText("Double-click (or Enter) to jump there");
        toc.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2) { javax.swing.tree.TreePath tp = toc.getPathForLocation(e.getX(), e.getY()); if (tp != null) jumpTo(tp); }
            }
        });
        toc.addKeyListener(new java.awt.event.KeyAdapter() {
            @Override public void keyPressed(java.awt.event.KeyEvent e) { if (e.getKeyCode() == java.awt.event.KeyEvent.VK_ENTER && toc.getSelectionPath() != null) jumpTo(toc.getSelectionPath()); }
        });
        tabs.addTab("Contents", new JBScrollPane(toc));
        tabs.addTab("Q&A", new JBScrollPane(qa));
        // a new user lands on the welcome card (setup, the setup wizard, the sample walk) until a walk plays
        welcome = new WelcomeCard(project, this::hideWelcome, this::importWalk);
        center.add(new JBScrollPane(welcome), "welcome");
        center.add(tabs, "tabs");
        add(center, BorderLayout.CENTER);
        setContentsFolded(contentsFoldedByUser(), false);
        showCenter(!com.intellij.ide.util.PropertiesComponent.getInstance().getBoolean(WelcomeCard.KEY_HIDDEN, false));
        audioHolder.setPreferredSize(new Dimension(1, 1));
        add(audioHolder, BorderLayout.SOUTH);
        renderQa();

        idleTimer = new Timer(1000, e -> {
            if (disposed || project.isDisposed() || !follow.isSelected()) return;
            if (follower.jumpIfIdle()) setFollowNote(null);
            go.setVisible(follower.hasPending());
        });
        idleTimer.start();
        loadCatalog();
        // Auto-attach only to a player the user attached to before; a player started here was stopped when the
        // project closed (after a restart the panel kept retrying that dead port).
        if (props.getBoolean(KEY_CONNECTED, false) && "attach".equals(props.getValue(KEY_MODE)))
            ApplicationManager.getApplication().invokeLater(() -> { if (!disposed && client == null) { autoAttached = true; attach(); } }, project.getDisposed());
        else status.setText("Pick a walk and press Start");
    }

    /** A key of the Codewalk page, in the panel too. */
    private void shortcut(int key, String name, Runnable run) {
        getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(key, 0), name);
        getActionMap().put(name, new AbstractAction() {
            @Override public boolean isEnabled() {
                Component f = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
                return !(f instanceof javax.swing.text.JTextComponent t && t.isEditable()) && !(f instanceof javax.swing.JTree)
                        && !(f instanceof javax.swing.JComboBox<?>) && !(f instanceof javax.swing.JList<?>);
            }
            @Override public void actionPerformed(java.awt.event.ActionEvent e) { if (isEnabled()) run.run(); }
        });
    }

    // ---- the script (caption) and the contents: fold and unfold
    private static void foldHeader(javax.swing.JToggleButton b, String name, String label, String description) {
        b.setBorderPainted(false); b.setContentAreaFilled(false); b.setFocusPainted(true);
        b.setHorizontalAlignment(javax.swing.SwingConstants.LEFT);
        b.setMargin(new java.awt.Insets(0, 2, 0, 2));
        b.setFont(b.getFont().deriveFont(Font.BOLD));
        b.setName(name);
        b.getAccessibleContext().setAccessibleName(label);
        b.getAccessibleContext().setAccessibleDescription(description);
    }

    private static boolean contentsFoldedByUser() { return PropertiesComponent.getInstance().getBoolean(KEY_CONTENTS_FOLDED, false); }

    /** {@code remember} false: only for now, as when an answer comes while the user keeps this part folded (see showTab). */
    private void setContentsFolded(boolean folded, boolean remember) {
        contentsToggle.setSelected(folded);
        contentsToggle.setText((folded ? "▸ " : "▾ ") + "Contents");
        contentsToggle.setToolTipText(folded ? "Unfold the contents and the Q&A" : "Fold the contents and the Q&A. The walk goes on");
        if (remember) PropertiesComponent.getInstance().setValue(KEY_CONTENTS_FOLDED, folded, false);
        layOutCenter();
    }

    /** The welcome card is never folded, and it has no header. */
    private void layOutCenter() {
        contentsRow.setVisible(!welcomeShown);
        chaptersOnly.setVisible(!contentsToggle.isSelected());
        center.setVisible(welcomeShown || !contentsToggle.isSelected());
        revalidate(); repaint();
    }

    /** Q&A has news: it opens even if this part is folded. Contents, when the walk goes on: folded again if the user keeps it so. */
    private void showTab(int tab) {
        tabs.setSelectedIndex(tab);
        boolean folded = tab == TAB_CONTENTS && contentsFoldedByUser();
        if (folded != contentsToggle.isSelected()) setContentsFolded(folded, false);
    }

    /** All chapters open, or with "Chapters only" just the one with the current phrase. */
    private void foldTree() {
        javax.swing.tree.TreePath now = tocPaths.get(currentPhraseId);
        openChapter = now == null ? null : now.getPathComponent(1);
        for (int i = 0; i < tocRoot.getChildCount(); i++) {
            javax.swing.tree.TreePath chapterPath = new javax.swing.tree.TreePath(((javax.swing.tree.DefaultMutableTreeNode) tocRoot.getChildAt(i)).getPath());
            if (chaptersOnly.isSelected() && tocRoot.getChildAt(i) != openChapter) toc.collapsePath(chapterPath); else toc.expandPath(chapterPath);
        }
        if (now != null) { toc.setSelectionPath(now); toc.scrollPathToVisible(now); }
    }

    private void setScriptFolded(boolean folded) { setScriptFolded(folded, true); }

    private void setScriptFolded(boolean folded, boolean remember) {
        scriptToggle.setSelected(folded);
        scriptToggle.setText((folded ? "▸ " : "▾ ") + "Script");
        scriptToggle.setToolTipText(folded ? "Unfold the script: the text of the phrase that is being spoken" : "Fold the script: the contents below get the space. The walk goes on");
        captionPane.setVisible(!folded);                                  // only the view: the caption keeps its text and the player is not told
        if (remember) PropertiesComponent.getInstance().setValue(KEY_SCRIPT_FOLDED, folded, false);
        revalidate(); repaint();
    }

    /** For the tests and the MCP status: whether the script is folded now. */
    boolean scriptFolded() { return scriptToggle.isSelected(); }

    // ---- voice on/off, walks as files
    private void soundToggled() {
        voice.setEnabled(sound.isSelected());
        PropertiesComponent.getInstance().setValue(KEY_SOUND, sound.isSelected(), true);      // also for the next walk
        if (client == null) return;
        JsonObject a = new JsonObject(); a.addProperty("value", sound.isSelected() ? "on" : "off");
        send("sound", a);
        if (sound.isSelected() && !soundReady) status.setText("There is nothing to speak with: this walk has no recordings, and no Azure key is set and allowed (⚙ › Voice)");
    }

    private JPopupMenu shareMenu() {
        JPopupMenu m = new JPopupMenu();
        JMenuItem out = new JMenuItem("Export This Walk…"), in = new JMenuItem("Import a Walk…");
        WalkCatalog.Entry e = (WalkCatalog.Entry) walks.getSelectedItem();
        out.setEnabled(e != null && e.playable());
        out.addActionListener(x -> exportWalk());
        in.addActionListener(x -> importWalk());
        m.add(out); m.add(in);
        return m;
    }

    void exportWalk() {
        WalkCatalog.Entry e = (WalkCatalog.Entry) walks.getSelectedItem();
        if (e == null || !e.playable()) { status.setText("Pick a walk of this project to export"); return; }
        String own = dev.arahet.idea.core.WalkShare.recorded(e.file()) ? null : (String) voice.getSelectedItem();      // null: the voice it came with
        ShareWalk.export(project, e, own, engineDir(), stateDir());
    }

    void importWalk() {
        ShareWalk.importWalk(project, root, engineDir(), stateDir(), this::detachPlayerIn, r -> {
            if (disposed) return;
            props.setValue(KEY_WALK, r.walk().toString());
            if (welcomeShown) hideWelcome();
            loadCatalog();                                                // selects it
            status.setText((r.already() ? "This walk is here already (" + r.folder() + ")" : "Imported \"" + r.title() + "\"" + (r.replacedTo() != null ? ". The old one is in " + r.replacedTo() : "")) + (running == null && client == null ? ": press Start" : ": press Stop, then Start to play it"));
        });
    }

    /** A walk is about to be replaced: if this panel's player has it open, it is detached now (EDT); the returned step stops it (off the EDT). */
    private Runnable detachPlayerIn(Path folder) {
        dev.arahet.idea.core.NativePlayer.Running r = running;
        if (r == null || walkFile == null || !walkFile.toAbsolutePath().normalize().startsWith(folder.toAbsolutePath().normalize())) return null;
        running = null;
        disconnect();
        startStop.setText("Start");
        status.setText("The player is stopped, because the walk in it is being replaced");
        return () -> dev.arahet.idea.core.NativePlayer.stop(r);
    }

    // ---- layout helpers
    private static JPanel row(Component... cs) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        for (Component c : cs) p.add(c);
        return p;
    }
    /** A row of buttons that wraps in a narrow panel instead of cutting the last ones off (review F3). */
    private static JPanel wrapRow(Component... cs) {
        JPanel p = new JPanel(new com.intellij.util.ui.WrapLayout(FlowLayout.LEFT, 4, 2));
        for (Component c : cs) p.add(c);
        return p;
    }
    private static JComponent left(JComponent c) { c.setAlignmentX(Component.LEFT_ALIGNMENT); return c; }
    private JButton button(String label, String cmd, String tip) { return small(label, tip, () -> send(cmd, null)); }

    /** A compact button (small margins, slightly smaller font); used by the panel and the diagram window. */
    static JButton small(String label, String tip, Runnable action) {
        JButton b = new JButton(label);
        compact(b);
        if (tip != null) b.setToolTipText(tip);
        if (action != null) b.addActionListener(e -> action.run());
        return b;
    }

    static void compact(JButton b) {
        b.setMargin(new java.awt.Insets(1, 5, 1, 5));
        b.setFont(b.getFont().deriveFont(b.getFont().getSize2D() - 1f));
    }

    // ---- walks of this project, player start/stop/attach
    private void loadCatalog() {
        if (root == null) { status.setText("This project has no folder"); return; }
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            List<WalkCatalog.Entry> list = WalkCatalog.list(Path.of(root));
            ApplicationManager.getApplication().invokeLater(() -> {
                if (disposed) return;
                walks.removeAllItems();
                String saved = props.getValue(KEY_WALK);
                for (WalkCatalog.Entry e : list) { walks.addItem(e); if (e.file().toString().equals(saved)) walks.setSelectedItem(e); }
                walkTooltip();
                if (list.isEmpty()) status.setText("No walks here yet: ＋ writes one; ? shows setup and the sample walk.");
            }, project.getDisposed());
        });
    }

    /** The closed walk list shows the selected walk cut to fit; its tooltip has the whole name and version. */
    private void walkTooltip() {
        walks.setToolTipText(walks.getSelectedItem() instanceof WalkCatalog.Entry e ? e.tooltip() : "The walks of this project");
    }

    private void diagramToggled() {
        props.setValue(KEY_DIAGRAM, diagram.isSelected(), true);
        if (!diagram.isSelected()) { diagramWindow.setVisible(false); return; }
        lastDiagramKey = null;                                            // review: show the current phrase's diagram, not an old one
        if (lastShownPhrase != null) showDiagram(lastShownPhrase);
    }

    private void startPlayer() { startPlayer(false); }

    /** {@code quiet} (MCP): no dialogs; a missing narration consent means captions only. */
    private void startPlayer(boolean quiet) {
        if (starting || attaching) { status.setText(starting ? "A start is already in progress" : "An attach is in progress"); return; }
        WalkCatalog.Entry e = (WalkCatalog.Entry) walks.getSelectedItem();
        if (e == null) { status.setText("No walk selected"); return; }
        if (quiet && !e.playable()) { status.setText("Not playable here: " + e); return; }
        if (!e.owned()) {
            Messages.showInfoMessage(project, "This walk belongs to another folder:\n" + e.walkRoot()
                    + "\n\nOpen that folder as a project to play it (File → Open).", "Codewalk: Walk of Another Project");
            return;
        }
        if (!e.sourceExists()) {
            Messages.showInfoMessage(project, "This walk's source folder is missing:\n" + e.walkRoot(), "Codewalk: Source Missing");
            return;
        }
        props.setValue(KEY_WALK, e.file().toString());
        props.setValue(KEY_MODE, "start");
        startStop.setEnabled(false);
        starting = true;
        mcpConnection = quiet;                                            // an MCP start: its automatic answers never open a dialog
        long op = ++lifecycleOp;
        status.setText("Starting the player for " + e.title() + "…");
        CodewalkSettings settings = CodewalkSettings.get();
        CodewalkSettings.Data d = settings.getState();
        ApplicationManager.getApplication().executeOnPooledThread(() -> { try {
            Path engine = engineDir();                                                            // file checks: off the EDT
            String python = d.python.isBlank() ? CodewalkSettings.detectPython() : d.python;
            if (python.isBlank()) {
                ApplicationManager.getApplication().invokeLater(() -> {
                    if (op != lifecycleOp) return;                         // canceled meanwhile
                    starting = false;
                    startStop.setEnabled(true);
                    status.setText("Python 3.10 or newer is needed: install it, then ⚙ › Python › Detect. (? for Getting started)");
                }, com.intellij.openapi.application.ModalityState.any());
                return;
            }
            // The bundled engine with a local Python. The Azure key comes from the password store, used only with consent
            // (asked once, when a key is set; "Captions only" turns narration off).
            String found = settings.effectiveAzureKey(), region = settings.effectiveAzureRegion();
            if (found != null && !settings.hasConsent("azure") && quiet) found = null;
            if (found != null && !settings.hasConsent("azure")) {
                boolean[] ok = {false};
                ApplicationManager.getApplication().invokeAndWait(() -> ok[0] = !disposed && Consent.azure(project), com.intellij.openapi.application.ModalityState.any());   // #31: also over Settings
                if (!ok[0]) found = null;
            }
            String key = found;
            dev.arahet.idea.core.NativePlayer.Running r = null;
            String error = null;
            try {
                if (engine == null) throw new java.io.IOException("the bundled engine was not found");
                r = dev.arahet.idea.core.NativePlayer.start(new dev.arahet.idea.core.NativePlayer.Config(python, engine, e.file(), e.walkRoot(), stateDir(),
                        d.portFrom, d.portTo, key, region, PropertiesComponent.getInstance().getBoolean(KEY_SOUND, true)), Duration.ofSeconds(40));
            } catch (java.io.IOException | RuntimeException ex) { error = ex.getMessage(); }   // always reaches the callback (starting = false)
            dev.arahet.idea.core.NativePlayer.Running started = r;
            String failure = error;
            // review MCP-01: no expiry on project close, so a player started meanwhile is always stopped
            ApplicationManager.getApplication().invokeLater(() -> {
                if (disposed || op != lifecycleOp) { stopQuietly(started); return; }   // closed or canceled: the late player is stopped
                starting = false;
                startStop.setEnabled(true);
                if (started == null) { status.setText("Start failed: " + failure + " (⚙ settings)"); return; }
                running = started;
                startStop.setText("Stop");
                portField.setText(String.valueOf(started.port));
                walkFile = e.file();                               // M03: this file, not another walk with the same id
                connect(started.port, "Started " + e.title() + " (" + (!sound.isSelected() ? "voice off" : dev.arahet.idea.core.WalkShare.recorded(e.file()) ? "recorded voice"
                        : key != null ? "Azure voice" : "captions only: no Azure key, set one in ⚙") + ")");
                preloadWalk(e.file());                             // after connect: it belongs to the new connection
            }, com.intellij.openapi.application.ModalityState.defaultModalityState());
        } catch (RuntimeException ex) {                                   // re-review r2: a failure before launch also ends the start
            ApplicationManager.getApplication().invokeLater(() -> {
                if (disposed || op != lifecycleOp) return;
                starting = false;
                startStop.setEnabled(true);
                status.setText("Start failed: " + ex.getMessage() + " (⚙ settings)");
            }, com.intellij.openapi.application.ModalityState.any());
        } });
    }

    private void stopPlayer() {
        dev.arahet.idea.core.NativePlayer.Running r = running;
        if (r == null) return;
        running = null;
        disconnect();
        startStop.setText("Start");
        status.setText("Stopping the player…");
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            dev.arahet.idea.core.NativePlayer.stop(r);
            ApplicationManager.getApplication().invokeLater(() -> { if (!disposed) status.setText(r.alive() ? "The player is still running" : "Player stopped"); }, project.getDisposed());
        });
    }

    private static void stopQuietly(dev.arahet.idea.core.NativePlayer.Running r) {
        if (r != null) ApplicationManager.getApplication().executeOnPooledThread(() -> dev.arahet.idea.core.NativePlayer.stop(r));
    }

    /** The engine bundled in the plugin (codewalk/engine). Public API only (Plugin Verifier: no internal calls). */
    static Path engineDir() {
        // <plugin folder>/lib/codewalk.jar holds this class; the engine sits next to lib/
        try {
            Path jar = Path.of(CodewalkPanel.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path engine = jar.getParent().getParent().resolve("engine");
            if (java.nio.file.Files.isRegularFile(engine.resolve("codewalk.py"))) return engine;
        } catch (Exception ignored) {}
        // fallback: the IDE's plugins folder, where the ZIP's top folder "codewalk" is installed
        Path engine = Path.of(com.intellij.openapi.application.PathManager.getPluginsPath(), "codewalk", "engine");
        return java.nio.file.Files.isRegularFile(engine.resolve("codewalk.py")) ? engine : null;
    }

    /** Run state per project under IDEA's system folder (never in the project). */
    private Path stateDir() {
        String name = project.getName().replaceAll("[^A-Za-z0-9._-]", "_");
        return com.intellij.openapi.application.PathManager.getSystemDir().resolve("arahet-codewalk").resolve(name + "-" + Integer.toHexString(Objects.hashCode(root)));
    }

    /** Title action "Attach to a Running Player…": for a player started outside the plugin. */
    void promptAttach() {
        String value = Messages.showInputDialog(project, "Port of a Codewalk player that is already running\n(players started with Start connect by themselves).\n\n"
                + "A player you started outside the IDE uses its own settings and consent, not this plugin's.",
                "Attach to a Running Player", null, portField.getText(), null);
        if (value == null || value.isBlank()) return;
        portField.setText(value.trim());
        props.setValue(KEY_MODE, "attach");
        attach();
    }

    private void attach() { attach(false); }

    private void attach(boolean viaMcp) {
        if (starting || attaching) { status.setText(starting ? "A start is in progress" : "An attach is already in progress"); return; }
        int port;
        try { port = Integer.parseInt(portField.getText().trim()); } catch (NumberFormatException e) { status.setText("Port must be a number"); return; }
        if (port < 1 || port > 65535) { status.setText("Port must be 1–65535"); return; }
        status.setText("Looking for a player on port " + port + "…");
        attaching = true;
        mcpConnection = viaMcp;
        long op = ++lifecycleOp;
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            // Attach only joins a player that is already running: check once, don't retry an empty port.
            boolean probe;
            try { probe = isPlayerState(PlayerClient.forTest(port, ev -> {}).getText("/api/state")); }   // #15: a Codewalk player, not any server
            catch (RuntimeException e) { probe = false; }
            boolean up = probe;
            ApplicationManager.getApplication().invokeLater(() -> {
                if (disposed || op != lifecycleOp) return;                 // closed or canceled (re-review r3)
                attaching = false;
                if (client != null) return;
                if (up) { walkFile = null; connect(port, "Attached to port " + port); return; }
                props.setValue(KEY_MODE, "start");
                props.setValue(KEY_CONNECTED, false, false);
                status.setText("No player on port " + port + ". Attach joins a running player only; press Start to launch this walk.");
            }, com.intellij.openapi.application.ModalityState.defaultModalityState());
        });
    }

    static boolean isPlayerState(String body) {
        if (body == null) return false;
        try {
            JsonObject o = com.google.gson.JsonParser.parseString(body).getAsJsonObject();
            return o.has("state") && o.get("state").isJsonObject() && o.has("pageVersion") && o.has("outline");
        } catch (RuntimeException e) { return false; }
    }

    private void connect(int port, String note) {
        props.setValue(KEY_PORT, String.valueOf(port), DEFAULT_PORT);
        props.setValue(KEY_CONNECTED, true, false);
        disconnect();
        failures = 0;
        long generation = connectionGeneration;
        status.setText(note + " · connecting…");
        client = new PlayerClient(port, new PlayerClient.Listener() {
            @Override public void onEvent(PlayerEvent ev) { postForConnection(generation, () -> handle(ev)); }
            @Override public void onConnection(boolean connected, String detail) {
                postForConnection(generation, () -> {
                    if (connected) { failures = 0; status.setText(note + " · connected"); return; }
                    failures++;
                    if (running == null && failures >= 3) {            // attached player gone: stop retrying (a started one may restart)
                        disconnect();
                        status.setText("No player on port " + port + ". Pick a walk and press Start, or check the port.");
                        return;
                    }
                    status.setText("Disconnected (" + detail + "), retrying…");
                });
            }
        });
        client.start();
        String url = client.baseUrl();
        if (JBCefApp.isSupported()) {
            if (audio == null) {
                audio = JBCefBrowser.createBuilder().setUrl(url).build();
                Disposer.register(this, audio);
                // the hidden page never gets the microphone or camera (no voice questions in the IDE)
                audio.getJBCefClient().addPermissionHandler((browser, frame, origin, permissions, callback) -> { callback.Cancel(); return true; },
                        audio.getCefBrowser());
                audioHolder.add(audio.getComponent(), BorderLayout.CENTER);
                audioHolder.revalidate();
            } else audio.loadURL(url);
        } else status.setText(note + " · no embedded browser: narration unavailable here");
    }

    private void disconnect() {
        connectionGeneration++;
        autoAttached = false;
        if (client != null) client.stop();
        client = null;
        follower.reset();
        go.setVisible(false);
        sound.setSelected(PropertiesComponent.getInstance().getBoolean(KEY_SOUND, true));      // an attached player had its own
        voice.setEnabled(sound.isSelected());
        playerStatus = null; currentPhraseId = null; lastFollowedId = null; walkLoading = null; walkMissing = null; lastDiagramKey = null;
        followAfterLoad = null; followNote = null; beforeFollowNote = null;
        discussNote = null; beforeDiscuss = null; discussSeen = false; discussSeq++;
        changing = null; changeTask = null; pendingReload = null; reloading = false; changeStatus = null;   // the task is ended below
        walk = null;                                       // M03: the next player may play another file with the same id
        play.setText("▶");
        diagramWindow.setPlaying(false);
        cont.setVisible(false);
        questions.clear();
        tasks.forEach(f -> f.cancel(true));                // review: running answer CLIs end with the connection
        tasks.clear(); answering.clear(); attempted.clear(); qaNote.clear(); answeringSince.clear(); deeperDone.clear(); changeAsked.clear();
        svgCache.clear();                                  // review: a new player may serve other drawings under the same ids
        renderQa();
        if (audio != null) audio.loadHTML("<html><body></body></html>");
    }

    private void postForConnection(long generation, Runnable update) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (!disposed && generation == connectionGeneration) update.run();
        }, project.getDisposed());
    }

    // ---- events
    private boolean isPlaying() { return "playing".equals(playerStatus) || "answering".equals(playerStatus); }

    private void handle(PlayerEvent ev) {
        if (project.isDisposed()) return;
        if ("hello".equals(ev.type)) applyOutline(dev.arahet.idea.core.Outline.fromHello(ev.raw));
        else if ("reloaded".equals(ev.type)) reloaded(ev);
        syncCombos(ev);
        if (ev.status != null) {
            // The walk goes on (Play, Continue, a jump): back to Contents. Asking pauses the walk, and after an answer it stays
            // paused, so the Q&A tab that a question opened (trackQuestions) is never taken away while it is being read.
            if ("playing".equals(ev.status) && !"playing".equals(playerStatus)) showTab(TAB_CONTENTS);
            playerStatus = ev.status;
            if (changeStatus != null && "playing".equals(ev.status) && pendingReload == null) {      // "press Continue" is done
                if (changeStatus.equals(status.getText())) status.setText(" ");
                else if (changeStatus.equals(beforeFollowNote)) beforeFollowNote = null;      // a follow note hid it: it must not come back
                changeStatus = null;
            }
            loadPending();
            if (welcomeShown && "playing".equals(ev.status)) hideWelcome();   // a walk has played: the card has done its job
            play.setText(isPlaying() ? "⏸" : "▶");
            play.setToolTipText(isPlaying() ? "Pause" : "Play");
            diagramWindow.setPlaying(isPlaying());
            cont.setVisible(List.of("chapter-end", "discussing").contains(ev.status));
            if (discussNote != null) {                                     // review E1: "press Continue" is done once it went on
                // The player's "discussion" event says it took the Discuss; it carries the state at sending time, which
                // is already "playing" if a Continue came right after (found by the IDE test: 2 ms apart, from MCP)
                if ("discussing".equals(ev.status) || "discussion".equals(ev.type)) discussSeen = true;
                if (discussSeen && !"discussing".equals(ev.status)) {
                    String back = beforeDiscuss == null || beforeDiscuss.isBlank() ? " " : beforeDiscuss;
                    if (discussNote.equals(status.getText())) status.setText(back);
                    else if (discussNote.equals(beforeFollowNote)) beforeFollowNote = back;   // review R2 #2: a follow note hid it; clearing that must not bring it back
                    discussNote = null; beforeDiscuss = null; discussSeen = false;
                }
            }
        }
        if (ev.chapterTitle != null) chapter.setText(ev.chapterTitle + (ev.itemTitle != null ? "  ·  " + ev.itemTitle : ""));
        if (ev.index >= 0 && ev.total > 0) { position.setText((ev.index + 1) + " / " + ev.total); lastIndex = ev.index; lastTotal = ev.total; }
        if (ev.chapterTitle != null) lastChapter = ev.chapterTitle;
        if (ev.statePhraseId != null) currentPhraseId = ev.statePhraseId;
        // a diagram click said "walk is not loaded yet": phrase events carry their phrase, so the walk was
        // only ever loaded on state-only events. Load it as soon as the player names it.
        if (ev.scriptId != null && (walk == null || !ev.scriptId.equals(walk.id))) loadWalk(ev.scriptId);
        trackQuestions(ev);
        if (ev.phrase != null) { show(ev.phrase); return; }
        if (ev.statePhraseId == null || ev.statePhraseId.equals(lastFollowedId)) return;
        PlayerEvent.Phrase p = walk != null && Objects.equals(walk.id, ev.scriptId) ? walk.phrase(ev.statePhraseId) : null;
        if (p != null) show(p);
        else loadWalk(ev.scriptId);
    }

    /** A phrase became current: caption, editor, diagram. */
    private void show(PlayerEvent.Phrase p) {
        lastFollowedId = p.id;
        if (p.text != null) { caption.setText(p.text); caption.setCaretPosition(0); }
        javax.swing.tree.TreePath tp = tocPaths.get(p.id);
        if (tp != null) {
            if (chaptersOnly.isSelected() && tp.getPathComponent(1) != openChapter) { currentPhraseId = p.id; foldTree(); }   // the next chapter: the last one folds
            toc.setSelectionPath(tp); toc.scrollPathToVisible(tp);
        }
        if (follow.isSelected()) followInEditor(p);
        showDiagram(p);
    }

    // ---- quick answers from a primed Codex session: it has read the README and the documents it links to
    private static final String Q_THREAD = "codewalk.quick.thread", Q_FP = "codewalk.quick.fp", Q_COUNT = "codewalk.quick.count";
    private static final int Q_MAX_QUESTIONS = 40;               // then a fresh session, so it doesn't grow without end
    private volatile java.util.concurrent.CompletableFuture<String> priming;
    private volatile String primedFor;

    /** When a walk is known and Codex quick answers are allowed: prepare the session in the background. */
    private void maybePrime() {
        CodewalkSettings.Data d = CodewalkSettings.get().getState();
        if (!"codex".equals(d.quickProvider) || !CodewalkSettings.get().hasConsent(Consent.answerKey(false, "codex")) || walk == null) return;
        primed();
    }

    /** The quick-answer session id (prepared once per project overview), or null if it couldn't be made. */
    private synchronized java.util.concurrent.CompletableFuture<String> primed() {
        java.util.concurrent.CompletableFuture<String> f = priming;
        WalkIndex w = walk;
        com.intellij.ide.util.PropertiesComponent props = com.intellij.ide.util.PropertiesComponent.getInstance(project);
        String forWalk = w == null ? "" : String.valueOf(w.id);
        if (f != null && forWalk.equals(primedFor)) {
            if (!f.isDone()) return f;
            if (f.getNow(null) != null && props.getInt(Q_COUNT, 0) < Q_MAX_QUESTIONS) return f;
        }
        CodewalkSettings.Data d = CodewalkSettings.get().getState();
        String base = codeRoot(), project0 = root, model = d.codexModel, effort = d.codexEffort, configuredExe = d.codexExe;
        f = new java.util.concurrent.CompletableFuture<>();
        priming = f;
        primedFor = forWalk;
        java.util.concurrent.CompletableFuture<String> result = f;
        primingTask = ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                // M04: the walk's folder must really be in the project (not a link out of it), else the project itself
                String base0 = PathResolver.insideReal(project0, base) ? base : project0;
                dev.arahet.idea.core.QuickContext.Pack pack = dev.arahet.idea.core.QuickContext.build(Path.of(base0), w);
                String fp = pack.fingerprint() + "|" + model + "|" + effort;
                String known = props.getValue(Q_THREAD);
                if (known != null && fp.equals(props.getValue(Q_FP)) && props.getInt(Q_COUNT, 0) < Q_MAX_QUESTIONS) { result.complete(known); return; }
                String exe = !configuredExe.isBlank() ? configuredExe : CodewalkSettings.detectCodex();
                if (exe.isBlank()) { result.complete(null); return; }
                ApplicationManager.getApplication().invokeLater(() -> { if (!disposed) status.setText("Quick answers: Codex is reading the README and "
                        + (pack.fullFiles().size() - 1) + " linked document(s)…"); });
                dev.arahet.idea.core.AnswerCli.Primed pr = dev.arahet.idea.core.AnswerCli.primeCodex(exe, model, effort, Path.of(base),
                        dev.arahet.idea.core.QuickContext.primePrompt(pack), Duration.ofMinutes(4));
                if (pr.threadId() != null) { props.setValue(Q_THREAD, pr.threadId()); props.setValue(Q_FP, fp); props.setValue(Q_COUNT, 0, 0); }
                ApplicationManager.getApplication().invokeLater(() -> { if (!disposed) status.setText(pr.threadId() != null
                        ? "Quick answers ready: Codex has read " + String.join(", ", pack.fullFiles()) + " (" + (pr.ms() / 1000) + " s)"
                        : "Quick answers: Codex couldn't read the overview (" + pr.error() + "); answering without it"); });
                result.complete(pr.threadId());
            } catch (RuntimeException e) { result.complete(null); }
        });
        return f;
    }

    /** The primed session failed (e.g. deleted): forget it, so the next question prepares a new one. */
    private void forgetPrimed() {
        com.intellij.ide.util.PropertiesComponent props = com.intellij.ide.util.PropertiesComponent.getInstance(project);
        props.unsetValue(Q_THREAD); props.unsetValue(Q_FP);
        priming = null;
    }

    /** The walk that Start launched: read it from its file at once (no search). */
    private void preloadWalk(Path file) {
        long generation = connectionGeneration;
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            WalkIndex w;
            try { w = WalkIndex.load(file); }
            catch (java.io.IOException | RuntimeException ex) { w = null; }
            WalkIndex found = w;
            postForConnection(generation, () -> {        // the started file is exact: it replaces a lookup by id (M03)
                if (found != null && (walk == null || found.id.equals(walk.id))) { walk = found; walkMissing = null; maybePrime(); followHeld(); }
            });
        });
    }

    private void loadWalk(String scriptId) {
        if (scriptId == null || scriptId.equals(walkLoading) || scriptId.equals(walkMissing) || root == null) return;
        if (walk != null && scriptId.equals(walk.id)) return;
        walkLoading = scriptId;
        long generation = connectionGeneration;
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            WalkIndex found = null;
            Path started = walkFile;                       // M03: the file that was started, when its id matches
            if (started != null) {
                try { WalkIndex w = WalkIndex.load(started); if (w != null && scriptId.equals(w.id)) found = w; }
                catch (java.io.IOException | RuntimeException ignored) {}
            }
            if (found == null) found = WalkIndex.find(Path.of(root), scriptId);
            WalkIndex result = found;
            postForConnection(generation, () -> {
                WalkIndex found2 = result;
                walkLoading = null;
                if (found2 == null) { walkMissing = scriptId; status.setText("Walk \"" + scriptId + "\" is not in this project; following phrase events only"); followHeld(); return; }
                walk = found2;
                maybePrime();
                PlayerEvent.Phrase p = currentPhraseId == null || currentPhraseId.equals(lastFollowedId) ? null : walk.phrase(currentPhraseId);
                if (p != null) show(p); else followHeld();
            });
        });
    }

    /** Where the walk's code paths start: the loaded walk's own root (inside the project), else the project. */
    private String codeRoot() {
        WalkIndex w = walk;
        if (w != null && w.root != null && PathResolver.inside(root, w.root.toString())) return w.root.toString();
        return root;
    }

    private void followInEditor(PlayerEvent.Phrase phrase) {
        // L1: the walk names its own root (the starter kit's is ../../sample-source); until it has loaded, a path would
        // be resolved against the project and not be found. Hold the phrase; followHeld() follows it once the walk is in.
        if (walk == null && walkLoading != null) { followAfterLoad = phrase; ++phraseSeq; return; }   // ++: an older lookup must not land
        followAfterLoad = null;
        String path = PathResolver.resolve(codeRoot(), root, phrase.file, SystemInfo.isWindows);
        long seq = ++phraseSeq, generation = connectionGeneration;
        if (path != null && !PathResolver.inside(root, path)) { setFollowNote(phrase.file + " is outside this project: not opened"); return; }
        if (!phrase.hasCode() || path == null) { applyFollow(phrase, path, null); return; }
        String project0 = root;
        ApplicationManager.getApplication().executeOnPooledThread(() -> {     // VFS lookup off the EDT (review W2)
            if (java.nio.file.Files.exists(Path.of(path)) && !PathResolver.insideReal(project0, path)) {   // M04: a link out of the project
                postForConnection(generation, () -> { if (seq == phraseSeq) setFollowNote(phrase.file + " leads outside this project (a link): not opened"); });
                return;
            }
            VirtualFile vf = EditorFollower.lookUp(path);
            postForConnection(generation, () -> { if (seq == phraseSeq && follow.isSelected()) applyFollow(phrase, path, vf); });
        });
    }

    private void applyFollow(PlayerEvent.Phrase phrase, String path, VirtualFile vf) {
        String note = follower.show(phrase, path, vf);
        go.setVisible(follower.hasPending());
        if (note != null || !follower.hasPending()) setFollowNote(note);   // a repeated event keeps "you are typing, use Go"
    }

    /** L1: the walk has loaded (or is not in the project): follow the phrase held meanwhile, if it is still the last one shown. */
    private void followHeld() {
        PlayerEvent.Phrase held = followAfterLoad;
        followAfterLoad = null;
        if (held == null || !held.id.equals(lastFollowedId) || !follow.isSelected()) return;
        // review L1L2-01 #1: the player may have moved on meanwhile (a state-only event; every event carries its state):
        // follow where it is now, or nothing if that phrase can't be resolved, never the older held one
        if (currentPhraseId != null && !currentPhraseId.equals(held.id)) {
            PlayerEvent.Phrase now = walk != null ? walk.phrase(currentPhraseId) : null;
            if (now != null) show(now);
            return;
        }
        PlayerEvent.Phrase p = walk != null ? walk.phrase(held.id) : null;
        followInEditor(p != null ? p : held);
    }

    /**
     * L2: a note about following (not found, outside the project, "you are typing, use Go") shows until a later phrase
     * follows cleanly or the held jump happens; then the status line gets back what the note replaced, unless
     * something else has written to it meanwhile.
     */
    private void setDiscussNote(String note) {
        if (discussNote == null || !discussNote.equals(status.getText())) beforeDiscuss = status.getText();
        discussNote = note; discussSeen = false;
        status.setText(note);
    }

    private void setFollowNote(String note) {
        if (note != null) {
            // "Version 3 is loaded: press Continue" matters more than "no code" for the place the walk already stands at
            if (changeStatus != null && changeStatus.equals(status.getText()) && !isPlaying()) return;
            if (followNote == null || !followNote.equals(status.getText())) beforeFollowNote = status.getText();
            followNote = note;
            status.setText(note);
        } else if (followNote != null) {
            if (followNote.equals(status.getText())) status.setText(beforeFollowNote == null || beforeFollowNote.isEmpty() ? " " : beforeFollowNote);
            followNote = null;
            beforeFollowNote = null;
        }
    }

    private String currentDiagramId;                          // the diagram on show (for clicks on its parts)

    /** A click on a diagram part: open the code of the phrase that talks about it. */
    /** The phrase whose code is being opened, or null (the reason is in the status line). */
    private PlayerEvent.Phrase openPartCode(String part) {
        if (disposed) return null;
        WalkIndex w = walk;
        if (w == null) {
            tell(walkLoading != null ? "The walk is still loading; click again in a moment"
                    : walkMissing != null ? "Walk \"" + walkMissing + "\" is not in this project: no code to open"
                    : "No walk is loaded: start or attach to a walk first");
            return null;
        }
        PlayerEvent.Phrase p = w.codeFor(currentDiagramId, part);
        if (p == null) { tell("No code is linked to \"" + part + "\" in this walk"); return null; }
        String path = PathResolver.resolve(codeRoot(), root, p.file, SystemInfo.isWindows);
        if (path == null || !PathResolver.inside(root, path)) { tell(p.file + " is outside this project: not opened"); return null; }
        String project0 = root;
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            boolean linkOut = java.nio.file.Files.exists(Path.of(path)) && !PathResolver.insideReal(project0, path);   // M04
            VirtualFile vf = linkOut ? null : EditorFollower.lookUp(path);
            ApplicationManager.getApplication().invokeLater(() -> {
                if (disposed) return;
                if (linkOut) { tell(p.file + " leads outside this project (a link): not opened"); return; }
                String note = follower.open(p, path, vf);
                go.setVisible(follower.hasPending());
                tell(note != null ? note : part + " → " + p.file + ":" + p.start + "–" + p.end + " (phrase " + p.id + ")");
            }, project.getDisposed());
        });
        return p;
    }

    /** A click result: in the panel's status line and in the diagram window's own strip (where the user looks). */
    private void tell(String text) {
        status.setText(text);
        diagramWindow.note(text);
    }

    private void showDiagram(PlayerEvent.Phrase p) {
        PlayerEvent.Diagram d = p.diagram;
        lastShownPhrase = p;
        currentDiagramId = d == null ? null : d.id;
        currentDiagramUrl = d == null ? null : d.url;
        if (!diagram.isSelected()) return;                                // review: don't advance the key while hidden
        String key = d == null ? null : d.url + "|" + d.components + "|" + d.focus;
        if (Objects.equals(key, lastDiagramKey)) return;
        lastDiagramKey = key;
        if (d == null || d.url == null) { if (diagramWindow.isShowing()) diagramWindow.show(null, null, null, null); return; }
        PlayerClient c = client;
        long generation = connectionGeneration;
        String cached = svgCache.get(d.url);
        if (cached != null) { diagramWindow.show(d.title, cached, d.components, d.focus); diagramWindow.setVisible(true); return; }
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            String svg = c == null ? null : c.getText(d.url);
            postForConnection(generation, () -> {
                if (!Objects.equals(lastDiagramKey, key) || !diagram.isSelected()) return;
                if (svg != null) svgCache.put(d.url, svg);
                diagramWindow.show(d.title, svg, d.components, d.focus);
                diagramWindow.setVisible(true);
            });
        });
    }

    // ---- contents (TOC) and settings from the player
    private record TocNode(String label, String phraseId) { @Override public String toString() { return dev.arahet.idea.core.UiText.plain(label); } }

    private void applyOutline(dev.arahet.idea.core.Outline o) {
        if (o == null) return;
        tocRoot.removeAllChildren();
        tocPaths.clear();
        javax.swing.tree.DefaultTreeModel model = (javax.swing.tree.DefaultTreeModel) toc.getModel();
        int ci = 0;
        for (dev.arahet.idea.core.Outline.Chapter c : o.chapters) {
            javax.swing.tree.DefaultMutableTreeNode cn = new javax.swing.tree.DefaultMutableTreeNode(new TocNode(++ci + ". " + c.title(), c.firstPhrase()));
            for (dev.arahet.idea.core.Outline.Item it : c.items()) {
                javax.swing.tree.DefaultMutableTreeNode in = new javax.swing.tree.DefaultMutableTreeNode(new TocNode(it.title(), it.firstPhrase()));
                for (dev.arahet.idea.core.Outline.Phrase ph : it.phrases()) {
                    String t = ph.text() == null ? "" : ph.text();
                    in.add(new javax.swing.tree.DefaultMutableTreeNode(new TocNode(ph.n() + "  " + (t.length() > 70 ? t.substring(0, 70) + "…" : t), ph.id())));
                }
                cn.add(in);
            }
            tocRoot.add(cn);
        }
        model.reload();
        for (int i = 0; i < toc.getRowCount(); i++) toc.expandRow(i);
        java.util.Enumeration<javax.swing.tree.TreeNode> all = tocRoot.depthFirstEnumeration();
        while (all.hasMoreElements()) {
            javax.swing.tree.DefaultMutableTreeNode n = (javax.swing.tree.DefaultMutableTreeNode) all.nextElement();
            if (n.isLeaf() && n.getUserObject() instanceof TocNode t && t.phraseId() != null) tocPaths.put(t.phraseId(), new javax.swing.tree.TreePath(n.getPath()));
        }
        openChapter = null;
        if (chaptersOnly.isSelected()) foldTree();
        if (!o.voices.isEmpty()) {
            updatingCombos = true;
            Object sel = voice.getSelectedItem();
            voice.removeAllItems();
            for (String v : o.voices) voice.addItem(v);
            if (sel != null && o.voices.contains(sel)) voice.setSelectedItem(sel);
            updatingCombos = false;
        }
    }

    private void jumpTo(javax.swing.tree.TreePath tp) {
        Object last = ((javax.swing.tree.DefaultMutableTreeNode) tp.getLastPathComponent()).getUserObject();
        if (!(last instanceof TocNode t) || t.phraseId() == null) return;
        JsonObject a = new JsonObject(); a.addProperty("phrase", t.phraseId());
        send("goto", a);
    }

    /** Shows the player's current voice and speed without sending them back. */
    private void syncCombos(PlayerEvent ev) {
        JsonObject state = ev.raw != null && ev.raw.has("state") && ev.raw.get("state").isJsonObject() ? ev.raw.getAsJsonObject("state") : null;
        if (state != null && state.has("sound") && state.get("sound").isJsonPrimitive()) {     // also switched on the player's page
            sound.setSelected(state.get("sound").getAsBoolean());
            voice.setEnabled(sound.isSelected());
            soundReady = !state.has("soundReady") || state.get("soundReady").getAsBoolean();
        }
        updatingCombos = true;
        try {
            if (ev.voice != null && !ev.voice.equals(voice.getSelectedItem())) {
                boolean known = false;
                for (int i = 0; i < voice.getItemCount(); i++) known |= ev.voice.equals(voice.getItemAt(i));
                if (!known) voice.addItem(ev.voice);
                voice.setSelectedItem(ev.voice);
            }
            if (!Double.isNaN(ev.rate)) {
                String r = ev.rate == Math.rint(ev.rate) ? String.valueOf((long) ev.rate) : String.valueOf(ev.rate);
                if (!r.equals(speed.getSelectedItem())) speed.setSelectedItem(r);
            }
        } finally { updatingCombos = false; }
    }

    // ---- questions and answers
    /** {@code deeper}: straight to the Go deeper session, without a quick answer. */
    private void sendQuestion(boolean deeper) {
        String text = ask.getText().trim();
        if (text.isEmpty()) return;
        if (deeper) {                                                     // say it before asking, and keep the typed text
            CodewalkProjectSettings.Data pd = CodewalkProjectSettings.get(project).getState();
            if (pd.t2Provider == null || "none".equals(pd.t2Provider) || pd.t2Session.isBlank()) { status.setText(NO_DEEPER); return; }
        }
        JsonObject a = new JsonObject(); a.addProperty("text", text);
        send("ask", a, deeper ? DEEPER_SOURCE + mcpNonce : null);
        if (NO_DEEPER.equals(status.getText())) status.setText(" ");        // said for an earlier question
        ask.setText("");
    }

    private void trackQuestions(PlayerEvent ev) {
        if (ev.type == null || ev.raw == null) return;
        boolean changed = false;
        if ("hello".equals(ev.type) && ev.raw.has("questions") && ev.raw.get("questions").isJsonArray()) {
            JsonObject newest = null;
            for (var el : ev.raw.getAsJsonArray("questions")) if (el.isJsonObject()) {
                JsonObject q = el.getAsJsonObject();
                put(q); changed = true;
                if (!q.has("answer") || q.get("answer").isJsonNull()) newest = q;
            }
            if (newest != null) firstAnswer(newest, true);    // only the newest unanswered one, no dialog flood
        } else if (List.of("question", "question-update", "answer").contains(ev.type) && ev.raw.has("question") && ev.raw.get("question").isJsonObject()) {
            JsonObject q = ev.raw.getAsJsonObject("question");
            put(q); changed = true;
            if ("question".equals(ev.type)) {
                if (welcomeShown) hideWelcome();                        // the card would cover the answer
                showTab(TAB_QA);
                firstAnswer(q, false);
            }
        }
        if (changed) renderQa();
    }

    /** A new question's first answer: a quick one by the configured CLI, or Go deeper when it was asked with that button. */
    private void firstAnswer(JsonObject q, boolean automatic) {
        String source = text(q, "source");
        if (!source.startsWith(DEEPER_SOURCE)) answer(q, false, automatic);
        else if (source.equals(DEEPER_SOURCE + mcpNonce) && attempted.add(text(q, "id"))) answer(q, true, automatic);   // once per connection
    }

    /** Answers a question with the configured CLI: quick (fresh, read-only) or deeper (resumes the project's Go deeper session). */
    private void answer(JsonObject q, boolean deeper) { answer(q, deeper, false); }

    /** {@code automatic}: started by a reconnect, not by the user; then a "Not now" given earlier this session is kept. */
    private void answer(JsonObject q, boolean deeper, boolean automatic) {
        String qid = text(q, "id"), question = text(q, "text");
        if (qid.isEmpty() || question.isEmpty()) return;
        if (!deeper && !attempted.add(qid)) return;                       // one quick try per question and connection
        String job = qid + (deeper ? ":d" : ":q");
        if (!answering.add(job)) return;
        CodewalkSettings.Data d = CodewalkSettings.get().getState();
        CodewalkProjectSettings.Data pd = CodewalkProjectSettings.get(project).getState();
        String provider = deeper ? pd.t2Provider : d.quickProvider;
        String fail = null;
        if (provider == null || "none".equals(provider)) fail = deeper ? NO_DEEPER : null;
        else if (deeper && pd.t2Session.isBlank()) fail = "No Go deeper session id set (⚙ settings › Go deeper session)";
        dev.arahet.idea.core.AnswerCli.Kind kind = "codex".equals(provider) ? dev.arahet.idea.core.AnswerCli.Kind.CODEX : dev.arahet.idea.core.AnswerCli.Kind.CLAUDE;
        String consentKey = Consent.answerKey(deeper, provider);
        boolean quiet = mcpQuietCall || mcpTicket(q) != null || (automatic && mcpConnection);   // review MCP-01 P1
        if (fail == null && provider != null && !"none".equals(provider) && !CodewalkSettings.get().hasConsent(consentKey)) {
            if (quiet) fail = "consent needed: " + consentKey + " (allow it once in the panel: Ask there, or click Go deeper)";
            else if (automatic && declined.contains(consentKey)) fail = "Quick answers not allowed yet: ask again, or change ⚙ settings";
            else if (!Consent.answers(project, deeper, provider, pd.t2Session)) {
                declined.add(consentKey);
                fail = (deeper ? "Go deeper" : "Quick answers") + " not allowed yet: ask again, or change ⚙ settings";
            }
        }
        if (fail != null || provider == null || "none".equals(provider)) {
            answering.remove(job);
            if (!deeper && fail != null) attempted.remove(qid);              // a later ask may try again
            if (fail != null) { qaNote.put(job, fail); renderQa(); }
            return;
        }
        String model = deeper ? pd.t2Model : (kind == dev.arahet.idea.core.AnswerCli.Kind.CODEX ? d.codexModel : d.claudeModel);
        String effort = kind != dev.arahet.idea.core.AnswerCli.Kind.CODEX ? null : deeper ? pd.t2Effort : d.codexEffort;
        String session = deeper ? pd.t2Session : null;
        String label = (deeper ? "Go deeper: " + provider + " (" + pd.t2Session + ")" : provider + " quick");
        JsonObject ctx = q.has("context") && q.get("context").isJsonObject() ? q.getAsJsonObject("context") : new JsonObject();
        String phraseText = text(ctx, "phraseText");
        JsonObject code = ctx.has("code") && ctx.get("code").isJsonObject() ? ctx.getAsJsonObject("code") : null;
        qaNote.put(job, label + " is answering…");
        answeringSince.put(job, System.nanoTime());
        if (!answerClock.isRunning()) answerClock.start();
        renderQa();
        long generation = connectionGeneration;
        // quick answers work in the walked project's folder; Go deeper keeps the project folder (Claude finds sessions by folder)
        Path codeBase = Path.of(codeRoot()).toAbsolutePath().normalize(), workDir = deeper ? Path.of(root) : codeBase;
        String configuredExe = kind == dev.arahet.idea.core.AnswerCli.Kind.CODEX ? d.codexExe : d.claudeExe;
        tasks.removeIf(java.util.concurrent.Future::isDone);
        tasks.add(ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                String exe = !configuredExe.isBlank() ? configuredExe            // detection: file checks, off the EDT (#5)
                        : kind == dev.arahet.idea.core.AnswerCli.Kind.CODEX ? CodewalkSettings.detectCodex() : CodewalkSettings.detectClaude();
                if (exe.isBlank()) {
                    postForConnection(generation, () -> { answering.remove(job); answeringSince.remove(job); if (!deeper) attempted.remove(qid);
                        qaNote.put(job, provider + " CLI not found (⚙ settings)"); renderQa(); });
                    return;
                }
                String ref = null, excerpt = null;
                if (code != null && !text(code, "file").isEmpty()) {
                    String file = text(code, "file");
                    int start = code.has("start") ? code.get("start").getAsInt() : 1, end = code.has("end") ? code.get("end").getAsInt() : start;
                    ref = file + ":" + start + "-" + end;
                    try {
                        Path project0 = Path.of(root).toAbsolutePath().normalize(), src = codeBase.resolve(file).normalize();
                        if (!src.startsWith(project0) || !PathResolver.insideReal(project0.toString(), src.toString()))
                            throw new java.io.IOException("outside the project");   // review: no reads outside the project; M04: nor through links
                        List<String> lines = java.nio.file.Files.readAllLines(src);
                        int a = Math.max(1, start - 5), b = Math.min(lines.size(), Math.max(end, start) + 5);
                        if (b - a > 120) b = a + 120;
                        StringBuilder ex = new StringBuilder();
                        for (int i = a; i <= b; i++) ex.append(i).append(": ").append(lines.get(i - 1)).append('\n');
                        excerpt = ex.toString();
                    } catch (Exception ignored) {}
                }
                String prompt = dev.arahet.idea.core.AnswerCli.prompt(question, phraseText, ref, excerpt, deeper);
                // Codex quick answers: ask the primed session (it holds the README, linked documents and file list); wait for
                // it if it is still being prepared. Through the Codex app when it runs (no process start, ~5 s).
                String quickThread = null;
                if (!deeper && kind == dev.arahet.idea.core.AnswerCli.Kind.CODEX && walk != null) {
                    try { quickThread = primed().get(4, java.util.concurrent.TimeUnit.MINUTES); }
                    catch (InterruptedException ie) { Thread.currentThread().interrupt(); return; }   // canceled: start no CLI
                    catch (Exception ignored) {}
                    if (quickThread != null) prompt = dev.arahet.idea.core.AnswerCli.primedPrompt(question, phraseText, ref, excerpt);
                }
                String primedThread = quickThread;
                // Go deeper: a Codex session is reached through the Codex app when its service runs (no "active writer"
                // conflict with a session open there); a Claude session made in WSL runs there (⚙ › T2 › WSL distro).
                String codexApp = (deeper || primedThread != null) && kind == dev.arahet.idea.core.AnswerCli.Kind.CODEX
                        ? dev.arahet.idea.core.AnswerCli.codexAppAddress(System.getenv("CODEX_HOME"), System.getProperty("user.home")) : null;
                String wsl = deeper && kind == dev.arahet.idea.core.AnswerCli.Kind.CLAUDE && SystemInfo.isWindows && !pd.t2Wsl.isBlank() ? pd.t2Wsl : null;
                String useSession = primedThread != null ? primedThread : session;
                dev.arahet.idea.core.AnswerCli.Result first = dev.arahet.idea.core.AnswerCli.run(new dev.arahet.idea.core.AnswerCli.Request(
                        kind, exe, deeper && codexApp != null ? null : model, deeper && codexApp != null ? null : effort, workDir, prompt, useSession,
                        deeper ? Duration.ofMinutes(15) : Duration.ofSeconds(120), codexApp, wsl, primedThread != null));
                dev.arahet.idea.core.AnswerCli.Result r0 = first;
                if (primedThread != null && !first.ok()) {
                    // the primed session is gone or busy: answer this one without it, and prepare a new session next time
                    ApplicationManager.getApplication().invokeLater(this::forgetPrimed);
                    r0 = dev.arahet.idea.core.AnswerCli.run(new dev.arahet.idea.core.AnswerCli.Request(kind, exe, model, effort, workDir,
                            dev.arahet.idea.core.AnswerCli.prompt(question, phraseText, ref, excerpt, false), null, Duration.ofSeconds(120)));
                } else if (primedThread != null) {
                    com.intellij.ide.util.PropertiesComponent props = com.intellij.ide.util.PropertiesComponent.getInstance(project);
                    props.setValue(Q_COUNT, props.getInt(Q_COUNT, 0) + 1, 0);
                }
                dev.arahet.idea.core.AnswerCli.Result r = r0;
                String how = primedThread != null && first.ok() ? " (primed)" : "";
                postForConnection(generation, () -> {
                    answering.remove(job);
                    answeringSince.remove(job);
                    if (!deeper && deeperDone.contains(qid) || changeAsked.contains(qid)) { qaNote.remove(job); renderQa(); return; }   // the deeper answer came first: keep it
                    if (!r.ok()) {
                        String err = r.error() == null ? "" : r.error();
                        if (deeper && kind == dev.arahet.idea.core.AnswerCli.Kind.CLAUDE && wsl == null && err.contains("No conversation found"))
                            err += SystemInfo.isWindows ? ". If this session was made by Claude in WSL, enter its distro in ⚙ › Go deeper session › WSL distro (e.g. Ubuntu-24.04)" : "";
                        qaNote.put(job, label + " failed: " + err); renderQa(); return;
                    }
                    qaNote.remove(job);
                    if (deeper) deeperDone.add(qid);
                    String notes = dev.arahet.idea.core.AnswerCli.changeNotes(r.text());      // not a question: something is to be made
                    boolean pass = notes != null && !quiet && changing == null;
                    if (pass) changeAsked.add(qid);
                    JsonObject a = new JsonObject();
                    a.addProperty("qid", qid);
                    a.addProperty("text", notes == null ? r.text() : pass && WalkCatalog.newer(walkFile) != null
                            ? "You asked for a change, and there is a newer version of this walk. Say first which version to change."
                            : pass ? "You asked for a change, so I passed it on. The Q&A tab shows how it goes."
                            : quiet ? "This asks for a change. Press Discuss in the Codewalk panel, and an agent makes it."
                            : "This asks for a change, but another one is being made now. Ask again when it is done.");
                    a.addProperty("by", label + how + (r.via().isEmpty() ? "" : " " + r.via()) + (wsl != null ? " in WSL (forked)" : "") + " · " + (r.ms() / 1000) + " s");
                    send("answer", a);
                    if (pass && !requestChange(question, notes)) { changeAsked.remove(qid); renderQa(); }   // not made: the link offers it again
                });
            } catch (RuntimeException e) {                                     // never leave the question at "answering…"
                postForConnection(generation, () -> { answering.remove(job); answeringSince.remove(job);
                    if (!deeper) attempted.remove(qid); qaNote.put(job, "answer failed: " + e); renderQa(); });
            }
        }));
    }

    private void put(JsonObject q) {
        if (q.has("id") && q.get("id").isJsonPrimitive()) questions.put(q.get("id").getAsString(), q);
    }

    private void renderQa() { renderQa(false); }

    /** {@code keepScroll}: a clock tick; keep where the reader has scrolled to. */
    private void renderQa(boolean keepScroll) {
        java.awt.Point at = keepScroll && qa.getParent() instanceof javax.swing.JViewport vp ? vp.getViewPosition() : null;
        StringBuilder html = new StringBuilder("<html><body style='font-family:sans-serif;font-size:11px'>");
        if (questions.isEmpty()) html.append("<i>Questions and answers appear here.</i>");
        List<JsonObject> list = List.copyOf(questions.values());
        for (int i = list.size() - 1; i >= 0; i--) {
            JsonObject q = list.get(i);
            html.append("<p><b>").append(esc(text(q, "text"))).append("</b><br>");
            JsonObject ans = q.has("answer") && q.get("answer").isJsonObject() ? q.getAsJsonObject("answer") : null;
            String qid = text(q, "id");
            List<String> notes = notes(qid, true);
            if (ans != null) html.append(esc(text(ans, "text"))).append("<br><span style='color:gray'>").append(esc(text(ans, "by"))).append("</span>");
            if (ans == null && notes.isEmpty()) html.append("<span style='color:gray'>").append(esc(q.has("status") ? text(q, "status")
                    : "none".equals(CodewalkSettings.get().getState().quickProvider) ? "No answerer set: choose Codex or Claude in ⚙ › Quick answers, or use Go deeper."
                    : "waiting for an answer…")).append("</span>");
            for (int n = 0; n < notes.size(); n++) html.append(ans == null && n == 0 ? "" : "<br>").append("<span style='color:gray'>").append(esc(notes.get(n))).append("</span>");
            if (!q.has("change")) {
                html.append("<br><a href='deeper:").append(esc(qid)).append("'>Go deeper</a>");
                if (ans != null && !changeAsked.contains(qid)) html.append(" &nbsp; <a href='change:").append(esc(qid)).append("'>✋ Make this change</a>");
            }
            else if (qid.equals(changing)) html.append("<br><a href='cancel:").append(esc(qid)).append("'>Cancel</a>");
            html.append("</p>");
        }
        qa.setText(html.append("</body></html>").toString());
        qa.setCaretPosition(0);
        if (at != null && qa.getParent() instanceof javax.swing.JViewport vp) javax.swing.SwingUtilities.invokeLater(() -> vp.setViewPosition(at));
    }

    /** What is on its way for a question, or why it failed: the quick answer's note, then Go deeper's. */
    private List<String> notes(String qid, boolean seconds) {
        List<String> l = new java.util.ArrayList<>();
        for (String job : List.of(qid + ":q", qid + ":d")) {
            String note = qaNote.get(job);
            Long since = answeringSince.get(job);
            if (note != null) l.add(since == null || !seconds ? note : note + " " + ((System.nanoTime() - since) / 1_000_000_000L) + " s");
        }
        return l;
    }

    private static String text(JsonObject o, String k) { return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : ""; }
    private static String esc(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;").replace("\n", "<br>"); }

    /**
     * Stop &amp; discuss (button, D in the panel, or the "Codewalk: Stop and Discuss" action). Playback pauses first, then the
     * request is asked. The player keeps it as a discussion; a coding session that listens gets it there, otherwise
     * {@link #requestChange} has an agent make the change. Cancel leaves the walk paused.
     */
    void stopAndDiscuss() {
        if (client == null) { status.setText("Start a walk or attach to a player first"); return; }
        if (isPlaying()) send("pause", null);
        String note = Messages.showMultilineInputDialog(project, "What should change in this walk? An agent writes a new version, and you go on from this place.\n"
                + "Leave it empty to only stop here.", "Stop & Discuss", null, null, null);
        if (note == null) { status.setText("Paused. Press ▶ to continue"); return; }
        JsonObject a = new JsonObject(); a.addProperty("note", note.strip());
        sendDiscuss(a, "Discussing: press Continue to go on", note.isBlank() ? null : () -> requestChange(note.strip(), null));
    }

    // ---- ✋ Discuss: making the change
    static final String SWITCH = "Switch to version ", CHANGE_ANYWAY = "Change version ";

    /**
     * An older version is open and a newer one is in the folder: ask. True = go on with the change on the open version.
     * Switch opens the newer version (at the same phrase: the player's reload maps it) and sends nothing; the note goes back into the Ask field.
     */
    private boolean openVersionIsChangeable(String note) {
        WalkCatalog.Newer n = walkFile == null ? null : WalkCatalog.newer(walkFile);
        if (n == null) return true;
        int a = Messages.showDialog(project, n.message(), "Codewalk: Newer Version", new String[]{SWITCH + n.newest(), CHANGE_ANYWAY + n.open() + " anyway", "Cancel"}, 0, Messages.getQuestionIcon());
        if (a == 1) return true;
        ask.setText(note);                                                // the user's words stay, and nothing is sent
        if (a == 0) {
            pendingReload = n.file(); pendingVersion = n.newest();
            status.setText("Switching to version " + n.newest() + ": look at it, then ask for the change again");
            loadPending();
        } else status.setText("Nothing was changed");
        return false;
    }

    /** The link under an answered question: have what it asks for made, with the answer (often Go deeper's draft) as notes. */
    private void changeFrom(JsonObject q) {
        if (client == null) { status.setText("Start a walk or attach to a player first"); return; }
        if (isPlaying()) send("pause", null);
        if (requestChange(text(q, "text"), q.has("answer") && q.get("answer").isJsonObject() ? text(q.getAsJsonObject("answer"), "text") : null)) {
            changeAsked.add(text(q, "id"));                               // the link goes: this change is being made
            renderQa();
        }
    }

    /**
     * The request is with the player. Who makes the change: a listening coding session, else the agent set for New walk.
     * {@code notes}: what Ask or Go deeper wrote about it, or null. False: it was not started (and nothing was sent).
     */
    private boolean requestChange(String note, String notes) {
        if (client == null) return false;
        if (changing != null) { status.setText("One change at a time: wait for the one in Q&A, or cancel it there"); return false; }
        if (!openVersionIsChangeable(note)) return false;                 // asked before any agent is started: no tokens are spent
        if (client == null || changing != null) return false;             // the player went, or another change began, while the question was open
        String id = "change-" + (++changeSeq);
        JsonObject q = new JsonObject();
        q.addProperty("id", id); q.addProperty("text", "✋ " + note); q.addProperty("change", true);
        put(q);
        changing = id;
        qaNote.put(id + ":q", "Looking for an agent…");
        if (welcomeShown) hideWelcome();
        showTab(TAB_QA);
        renderQa();
        PlayerClient c = client;
        long generation = connectionGeneration;
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            String state = c.getText("/api/state");
            boolean listening = false;
            try { listening = com.google.gson.JsonParser.parseString(state).getAsJsonObject().getAsJsonObject("state").get("sessionListening").getAsBoolean(); }
            catch (RuntimeException ignored) {}
            boolean session = listening;
            postForConnection(generation, () -> {
                if (!id.equals(changing)) return;                         // canceled meanwhile
                String provider = CodewalkSettings.get().getState().genProvider;
                if (session) endChange(id, "A coding session is listening to this walk and has your note: it makes the change.");
                else if (walkFile == null) endChange(id, "Nothing was changed: this walk was not started from this panel, and no coding session is listening. The player keeps your note.");
                else if (!Consent.change(project, provider)) endChange(id, "Nothing was changed: you didn't allow an agent to change walks. Press ✋ Discuss to be asked again.");
                else makeChange(id, note, notes, provider);
            });
        });
        return true;
    }

    /** Ends a change that didn't come to a new version; {@code why} stays in the Q&A tab. */
    private void endChange(String id, String why) {
        if (id.equals(changing)) { changing = null; changeTask = null; }
        answeringSince.remove(id + ":q");
        if (questions.containsKey(id)) qaNote.put(id + ":q", why);
        renderQa();
    }

    private void cancelChange(String id) {
        if (!id.equals(changing)) return;
        if (changeTask != null) changeTask.cancel(true);                  // interrupts the agent; what was created is removed again
        endChange(id, "Canceled: nothing was changed.");
    }

    private void makeChange(String id, String note, String notes, String provider) {
        CodewalkSettings.Data d = CodewalkSettings.get().getState();
        dev.arahet.idea.core.AnswerCli.Kind kind = "claude".equals(provider) ? dev.arahet.idea.core.AnswerCli.Kind.CLAUDE : dev.arahet.idea.core.AnswerCli.Kind.CODEX;
        String configuredExe = kind == dev.arahet.idea.core.AnswerCli.Kind.CLAUDE ? d.claudeExe : d.codexExe, model = d.genModel, effort = d.genEffort, python0 = d.python;
        Path file = walkFile;
        WalkIndex w = walk;
        String phraseId = currentPhraseId, chapterTitle = lastChapter, base = codeRoot();
        PlayerEvent.Phrase at = w == null || phraseId == null ? null : w.phrase(phraseId);
        long generation = connectionGeneration, t0 = System.nanoTime();
        qaNote.put(id + ":q", provider + " is changing the walk…");
        answeringSince.put(id + ":q", t0);
        if (!answerClock.isRunning()) answerClock.start();
        renderQa();
        changeTask = ApplicationManager.getApplication().executeOnPooledThread(() -> {
            String failure, before = null, error = null;
            try {
                String exe = !configuredExe.isBlank() ? configuredExe : kind == dev.arahet.idea.core.AnswerCli.Kind.CLAUDE ? CodewalkSettings.detectClaude() : CodewalkSettings.detectCodex();
                String python = python0.isBlank() ? CodewalkSettings.detectPython() : python0;
                Path engine = engineDir();
                String javaExe = CodewalkSettings.ideJava(), plantuml = CodewalkSettings.detectPlantUml();
                WalkCatalog.Entry now = WalkCatalog.list(Path.of(root)).stream().filter(e -> e.file().equals(file)).findFirst().orElse(null);
                failure = exe.isBlank() ? "no " + provider + " CLI was found (⚙ settings › Walk generation)" : python.isBlank() || engine == null ? "Python or the player's engine was not found (⚙ settings)"
                        : now == null ? "the walk file is not in this project any more" : null;
                WalkChanger.Spec spec = new WalkChanger.Spec(note, file, now == null ? 1 : now.version(), phraseId, at == null ? null : at.text, chapterTitle, base, javaExe != null && plantuml != null, notes);
                String allowed = null;                                    // the new files the listener has said yes to
                for (int attempt = 1; failure == null && attempt <= 2; attempt++) {
                    dev.arahet.idea.core.AnswerCli.Result r = dev.arahet.idea.core.AnswerCli.run(new dev.arahet.idea.core.AnswerCli.Request(kind, exe, model, effort, Path.of(base),
                            WalkChanger.prompt(spec, WalkChanger.takenDiagramIds(file), error, before), null, Duration.ofMinutes(15)));
                    if (Thread.currentThread().isInterrupted()) return;   // canceled: already said so
                    if (!r.ok()) { failure = provider + " failed: " + r.error(); break; }
                    before = r.text();
                    WalkChanger.Change c;
                    try { c = WalkChanger.parse(before); WalkChanger.checkFiles(c, Path.of(base), Path.of(root)); }
                    catch (WalkChanger.Refused e) { error = e.getMessage(); continue; }
                    if (c.nothing()) { changed(generation, id, provider, t0, c.reply() + "\n\nNothing was changed.", null); return; }
                    String wanted = c.files().stream().map(f -> f.path() + "  (" + f.content().lines().count() + " lines)").collect(java.util.stream.Collectors.joining("\n"));
                    if (!wanted.isEmpty() && !wanted.equals(allowed)) {
                        boolean[] yes = {false};
                        ApplicationManager.getApplication().invokeAndWait(() -> yes[0] = !disposed && generation == connectionGeneration && id.equals(changing)
                                && Messages.showDialog(project, "For your request, the agent also wants to create in " + base + ":\n\n" + wanted + "\n\nNothing that exists is overwritten. Create "
                                        + (c.files().size() == 1 ? "this file?" : "these files?"), "Codewalk: New Files", new String[]{"Create", "Cancel the Change"}, 1, Messages.getQuestionIcon()) == 0,
                                com.intellij.openapi.application.ModalityState.defaultModalityState());
                        if (!yes[0]) { postForConnection(generation, () -> { if (id.equals(changing)) endChange(id, "Nothing was changed: you didn't allow the new files."); }); return; }
                        allowed = wanted;
                    }
                    if (Thread.currentThread().isInterrupted()) return;
                    WalkChanger.Applied done = WalkChanger.apply(c, spec, Path.of(root), new WalkChanger.Tools(python, engine, javaExe, plantuml), provider + " through the Codewalk plugin");
                    if (!done.ok()) { error = done.error(); continue; }
                    if (!c.files().isEmpty()) com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshNioFiles(c.files().stream().map(f -> Path.of(base).resolve(f.path())).toList());
                    String made = wanted.isEmpty() ? "" : "\n\nNew files: " + c.files().stream().map(WalkChanger.NewFile::path).collect(java.util.stream.Collectors.joining(", "));
                    changed(generation, id, provider, t0, c.reply() + made, done.file() == null ? null : done);
                    return;
                }
                if (failure == null) failure = "the agent's change could not be used: " + error;
            } catch (RuntimeException e) { failure = String.valueOf(e); }
            if (Thread.currentThread().isInterrupted()) return;
            String why = failure;
            postForConnection(generation, () -> { if (id.equals(changing)) endChange(id, "Nothing was changed: " + why); });
        });
        tasks.add(changeTask);
    }

    /** The change is made (or needed none): the reply goes to the Q&A tab, and a new version is loaded at the next pause. */
    private void changed(long generation, String id, String provider, long t0, String reply, WalkChanger.Applied made) {
        postForConnection(generation, () -> {
            if (!id.equals(changing)) {                                   // canceled in the very moment it was done
                if (made != null) { endChange(id, "Canceled, but version " + made.version() + " was just written. It is not loaded; the walk list has it."); loadCatalog(); }
                return;
            }
            JsonObject q = questions.get(id), a = new JsonObject();
            a.addProperty("text", reply + (made == null ? "" : "\n\nVersion " + made.version() + ": " + made.file().getFileName()));
            a.addProperty("by", provider + " · " + (System.nanoTime() - t0) / 1_000_000_000L + " s");
            if (q != null) q.add("answer", a);
            qaNote.remove(id + ":q"); answeringSince.remove(id + ":q");
            changing = null; changeTask = null;
            if (made != null) { pendingReload = made.file(); pendingVersion = made.version(); loadPending(); }
            renderQa();
        });
    }

    /** Loads a new version once the walk isn't playing: the player would stop in the middle of a phrase otherwise. */
    private void loadPending() {
        Path file = pendingReload;
        PlayerClient c = client;
        if (file == null || c == null || reloading) return;
        int version = pendingVersion;
        if (isPlaying()) { sayChange("Version " + version + " is ready: it loads when the walk pauses"); return; }
        reloading = true;
        long generation = connectionGeneration;
        JsonObject a = new JsonObject(); a.addProperty("script", file.toString());
        c.commandReply("reload", a, null).thenAccept(reply -> postForConnection(generation, () -> {
            reloading = false;
            String why = reply.has("error") && reply.get("error").isJsonPrimitive() ? reply.get("error").getAsString() : "";
            if (!reply.get("ok").getAsBoolean() && why.startsWith("wait until")) return;      // an answer is being read: at the next event
            if (file.equals(pendingReload)) pendingReload = null;
            if (reply.get("ok").getAsBoolean()) sayChange("Version " + version + " is loaded: press " + (cont.isVisible() ? "Continue" : "▶") + " to go on");
            else sayChange("Version " + version + " is written, but the player didn't load it: " + why);
        }));
    }

    private void sayChange(String text) {
        if (text.equals(changeStatus)) return;                            // said already: a later note may stand there now
        changeStatus = text; discussNote = null; beforeDiscuss = null; discussSeen = false;
        status.setText(text);
    }

    /** The player plays another version of the walk now (our change, or a coding session's): show that one. */
    private void reloaded(PlayerEvent ev) {
        applyOutline(dev.arahet.idea.core.Outline.fromHello(ev.raw));
        JsonObject m = ev.raw.has("mapping") && ev.raw.get("mapping").isJsonObject() ? ev.raw.getAsJsonObject("mapping") : new JsonObject();
        String script = text(m, "script");
        if (running != null && !script.isEmpty() && PathResolver.inside(root, script)) {
            walkFile = Path.of(script);
            props.setValue(KEY_WALK, script);
        }
        walk = null; walkLoading = null; walkMissing = null;              // its phrases, code and diagrams are read again
        svgCache.clear(); lastDiagramKey = null; lastFollowedId = null;
        loadCatalog();
    }

    /** Sends discuss and shows its note; if the player refuses (HTTP 200, ok false), says why instead (review R2 #4). */
    private void sendDiscuss(JsonObject args, String note) { sendDiscuss(args, note, null); }

    /** {@code accepted} runs when the player has taken the Discuss (EDT). */
    private void sendDiscuss(JsonObject args, String note, Runnable accepted) {
        PlayerClient c = client;
        if (c == null) { status.setText("Start a walk or attach to a player first"); return; }
        long generation = connectionGeneration;
        setDiscussNote(note);
        long seq = ++discussSeq;                                 // a later Discuss (or a disconnect) makes this reply stale
        c.commandReply("discuss", args, null).thenAccept(reply -> {
            if (reply.get("ok").getAsBoolean()) { if (accepted != null) postForConnection(generation, accepted); return; }
            String why = reply.has("error") && reply.get("error").isJsonPrimitive() ? reply.get("error").getAsString() : "refused";
            postForConnection(generation, () -> {
                if (seq != discussSeq || !note.equals(discussNote)) return;
                if (note.equals(status.getText())) status.setText("Discuss didn't start: " + why);
                else if (note.equals(beforeFollowNote)) beforeFollowNote = beforeDiscuss;
                discussNote = null; beforeDiscuss = null; discussSeen = false;
            });
        });
    }

    // ---- entry points for the MCP tools (CodewalkMcpTools). EDT. Same code paths as the buttons; never a dialog.
    java.util.List<WalkCatalog.Entry> mcpWalks() {
        java.util.List<WalkCatalog.Entry> l = new java.util.ArrayList<>();
        for (int i = 0; i < walks.getItemCount(); i++) if (walks.getItemAt(i) instanceof WalkCatalog.Entry e) l.add(e);
        return l;
    }

    // Each returns a JSON result; {"error": "..."} when refused. Asynchronous work is reported as queued: poll mcpStatus().
    private static JsonObject err(String why) { JsonObject o = new JsonObject(); o.addProperty("error", why); return o; }

    JsonObject mcpStart(String walkIdOrTitle) {
        if (starting) return err("a start is already in progress");
        if (attaching) return err("an attach is in progress");
        if (running != null || client != null) return err("a walk is already running or attached: stop it first");
        for (WalkCatalog.Entry e : mcpWalks())
            if (walkIdOrTitle.equals(e.id()) || walkIdOrTitle.equals(e.title())) {
                if (!e.playable()) return err("not playable here: " + e);
                walks.setSelectedItem(e);
                startPlayer(true);
                if (!starting) return err(status.getText());
                JsonObject r = new JsonObject(); r.addProperty("queued", true); r.addProperty("walk", e.id());
                return r;
            }
        return err("no walk \"" + walkIdOrTitle + "\" in this project");
    }

    JsonObject mcpStop() {
        JsonObject r = new JsonObject();
        if (starting || attaching) {                                       // the pending callback sees a newer op and backs off
            r.addProperty("result", starting ? "canceled start" : "canceled attach");
            lifecycleOp++;
            starting = false; attaching = false;
            startStop.setEnabled(true);
            status.setText(r.get("result").getAsString().equals("canceled start") ? "Start canceled" : "Attach canceled");
        }
        else if (running != null) { stopPlayer(); r.addProperty("result", "stopping"); }
        else if (client != null) { disconnect(); r.addProperty("result", "detached"); }
        else r.addProperty("result", "nothing to stop");
        return r;
    }

    JsonObject mcpAttach(int port) {
        if (starting) return err("a start is in progress");
        if (attaching) return err("an attach is already in progress");
        if (running != null || client != null) return err("a walk is already running or attached: stop it first");
        portField.setText(String.valueOf(port));
        attach(true);
        JsonObject r = new JsonObject(); r.addProperty("queued", true); r.addProperty("port", port);
        return r;
    }

    JsonObject mcpCommand(String cmd, String phrase) {
        if (client == null) return err("not connected");
        if ("goto".equals(cmd)) {
            if (phrase == null) return err("goto needs a phrase id");
            WalkIndex w = walk;
            if (w == null) return err("the walk is not loaded yet");
            if (w.phrase(phrase) == null) return err("no phrase " + phrase + " in this walk");
            JsonObject a = new JsonObject(); a.addProperty("phrase", phrase); send("goto", a);
        } else send(cmd, null);
        JsonObject r = new JsonObject(); r.addProperty("queued", cmd);
        return r;
    }

    /** Quick-answer consent must already exist: an MCP call never asks. The ticket finds the question in mcpStatus().qa. */
    JsonObject mcpAsk(String question) {
        if (client == null) return err("not connected");
        String provider = CodewalkSettings.get().getState().quickProvider;
        if (provider != null && !"none".equals(provider) && !CodewalkSettings.get().hasConsent(Consent.answerKey(false, provider)))
            return err("consent needed: " + Consent.answerKey(false, provider) + " (allow quick answers once in the panel)");
        int ticket = ++mcpTicketSeq;
        JsonObject a = new JsonObject(); a.addProperty("text", question); send("ask", a, "idea-mcp:" + mcpNonce + ":" + ticket);
        JsonObject r = new JsonObject(); r.addProperty("queued", true); r.addProperty("ticket", ticket); r.addProperty("text", question);
        return r;
    }

    JsonObject mcpGoDeeper(String qid) {
        JsonObject q = questions.get(qid);
        if (q == null || q.has("change")) return err("no question " + qid);
        CodewalkProjectSettings.Data pd = CodewalkProjectSettings.get(project).getState();
        if ("none".equals(pd.t2Provider) || pd.t2Session.isBlank()) return err("no Go deeper session set (⚙ settings › Go deeper session)");
        if (!CodewalkSettings.get().hasConsent(Consent.answerKey(true, pd.t2Provider)))
            return err("consent needed: " + Consent.answerKey(true, pd.t2Provider) + " (use Go deeper once in the panel)");
        mcpQuietCall = true;
        try { answer(q, true); } finally { mcpQuietCall = false; }
        JsonObject r = new JsonObject(); r.addProperty("queued", true); r.addProperty("qid", qid);
        return r;
    }

    JsonObject mcpDiscuss(String note) {
        if (client == null) return err("not connected");
        if (isPlaying()) send("pause", null);
        JsonObject a = new JsonObject(); a.addProperty("note", note.strip());
        sendDiscuss(a, "Discussing (MCP): press Continue to go on");
        JsonObject r = new JsonObject(); r.addProperty("queued", true);
        return r;
    }

    /** A click on that diagram part: {result, opening, file, start, end, phrase, diagram}; file null when nothing opens. */
    JsonObject mcpClickPart(String part) {
        // re-review r2: only a box of the diagram on screen, as a real click (its SVG data-qualified-name)
        if (!diagramWindow.isShowing() || currentDiagramUrl == null) return err("no diagram is shown (codewalk_diagram visible=true, or go to a phrase with a diagram)");
        String svg = svgCache.get(currentDiagramUrl);
        if (svg == null) return err("the diagram is still loading");
        if (!dev.arahet.idea.core.DiagramParts.has(svg, part)) return err("\"" + part + "\" is not a part of the diagram shown (" + currentDiagramId + ")");
        PlayerEvent.Phrase p = openPartCode(part);
        JsonObject r = new JsonObject();
        r.addProperty("result", status.getText());
        r.addProperty("opening", p != null);                              // queued: the editor follows in status.editor
        r.addProperty("file", p == null ? null : p.file);
        if (p != null) { r.addProperty("start", p.start); r.addProperty("end", p.end); r.addProperty("phrase", p.id); }
        r.addProperty("diagram", currentDiagramId);
        return r;
    }

    JsonObject mcpDiagram(Boolean visible, boolean fit) {
        if (visible != null && visible != diagram.isSelected()) { diagram.setSelected(visible); diagramToggled(); }
        if (fit) diagramWindow.fit();
        JsonObject r = new JsonObject(); r.add("diagram", mcpStatus().getAsJsonObject("diagram"));
        return r;
    }

    /** The "?" in the title bar: the welcome card with setup, the setup wizard and the sample walk. */
    void showWelcome() {
        welcomeByUser = true;
        com.intellij.ide.util.PropertiesComponent.getInstance().setValue(WelcomeCard.KEY_HIDDEN, false, false);
        welcome.refresh();
        showCenter(true);
    }

    private void hideWelcome() {
        com.intellij.ide.util.PropertiesComponent.getInstance().setValue(WelcomeCard.KEY_HIDDEN, true, false);
        showCenter(false);
        welcomeByUser = false;
        // review F4: the hidden flag is application-wide, so other windows that show the card by themselves hide it now
        // too; a card the user opened there with ? stays until it is hidden there
        for (Project p : com.intellij.openapi.project.ProjectManager.getInstance().getOpenProjects()) {
            CodewalkPanel other = p == project || p.isDisposed() ? null : p.getUserData(KEY);
            if (other != null && !other.disposed && other.welcomeShown && !other.welcomeByUser) other.showCenter(false);
        }
    }

    private void showCenter(boolean welcomeCard) {
        welcomeShown = welcomeCard;
        ((java.awt.CardLayout) center.getLayout()).show(center, welcomeCard ? "welcome" : "tabs");
        layOutCenter();
    }

    JsonObject mcpStatus() {
        CodewalkSettings.Data d = CodewalkSettings.get().getState();
        JsonObject o = new JsonObject();
        o.addProperty("project", root);
        o.addProperty("panel", true);
        o.addProperty("welcome", welcomeShown);
        o.addProperty("mcpControl", d.mcpControl);
        o.addProperty("starting", starting);
        o.addProperty("attaching", attaching);
        o.addProperty("connected", client != null);                      // the panel has a player connection
        o.addProperty("stateReceived", client != null && playerStatus != null);   // and the player has sent its state
        Integer port = null;
        try { port = Integer.valueOf(portField.getText().trim()); } catch (NumberFormatException ignored) {}
        o.addProperty("port", port);
        o.addProperty("startedByPlugin", running != null);
        o.addProperty("viaMcp", mcpConnection);
        o.addProperty("statusLine", status.getText());
        JsonObject wj = new JsonObject();
        WalkIndex w = walk;
        wj.addProperty("id", w != null ? w.id : null);
        wj.addProperty("title", w != null ? w.title : null);
        wj.addProperty("loaded", w != null);
        o.add("walk", wj);
        JsonObject pj = new JsonObject();
        pj.addProperty("status", playerStatus);
        pj.addProperty("phraseId", currentPhraseId);
        pj.addProperty("index", lastIndex);
        pj.addProperty("total", lastTotal);
        pj.addProperty("chapter", lastChapter);
        pj.addProperty("caption", caption.getText());
        o.add("player", pj);
        JsonObject ej = new JsonObject();
        String[] h = follower.highlighted();
        ej.addProperty("file", h == null ? null : h[0]);
        ej.addProperty("line", h == null ? null : Integer.valueOf(h[1]));
        ej.addProperty("follow", follow.isSelected());
        o.add("editor", ej);
        JsonObject dj = new JsonObject();
        dj.addProperty("visible", diagramWindow.isShowing());
        dj.addProperty("id", currentDiagramId);
        java.awt.Rectangle b = diagramWindow.bounds();
        if (b != null) { com.google.gson.JsonArray ba = new com.google.gson.JsonArray(); ba.add(b.x); ba.add(b.y); ba.add(b.width); ba.add(b.height); dj.add("bounds", ba); }
        dj.addProperty("opacity", diagramWindow.opacityPercent());
        dj.addProperty("note", diagramWindow.stripText());
        o.add("diagram", dj);
        JsonObject qj = new JsonObject();
        qj.addProperty("provider", d.quickProvider);
        java.util.concurrent.CompletableFuture<String> f = priming;
        String th = f != null && f.isDone() ? f.getNow(null) : null;
        qj.addProperty("session", f == null ? "none" : !f.isDone() ? "preparing" : th != null ? "ready" : "failed");
        qj.addProperty("thread", th == null ? null : th.substring(0, Math.min(8, th.length())));
        qj.addProperty("questionsInSession", com.intellij.ide.util.PropertiesComponent.getInstance(project).getInt(Q_COUNT, 0));
        o.add("quick", qj);
        CodewalkProjectSettings.Data pd = CodewalkProjectSettings.get(project).getState();
        JsonObject tj = new JsonObject();
        boolean t2 = pd.t2Provider != null && !"none".equals(pd.t2Provider) && !pd.t2Session.isBlank();
        tj.addProperty("provider", pd.t2Provider);
        tj.addProperty("sessionSet", t2);
        tj.addProperty("consent", t2 && CodewalkSettings.get().hasConsent(Consent.answerKey(true, pd.t2Provider)));
        o.add("t2", tj);
        com.google.gson.JsonArray qa = new com.google.gson.JsonArray();
        for (JsonObject q : List.copyOf(questions.values())) {
            JsonObject e = new JsonObject();
            String qid = text(q, "id");
            e.addProperty("qid", qid);
            e.addProperty("ticket", mcpTicket(q));
            e.addProperty("text", text(q, "text"));
            JsonObject ans = q.has("answer") && q.get("answer").isJsonObject() ? q.getAsJsonObject("answer") : null;
            e.addProperty("answer", ans == null ? null : text(ans, "text"));
            e.addProperty("by", ans == null ? null : text(ans, "by"));
            List<String> notes = notes(qid, false);
            e.addProperty("note", notes.isEmpty() ? null : String.join(" · ", notes));
            qa.add(e);
        }
        o.add("qa", qa);
        com.google.gson.JsonArray cs = new com.google.gson.JsonArray();
        for (String c : d.consents.split(",")) if (!c.isBlank()) cs.add(c);
        o.add("consents", cs);
        return o;
    }

    /** The MCP ticket of a question this panel asked through codewalk_ask, from the question's source; else null. */
    private Integer mcpTicket(JsonObject q) {
        String src = text(q, "source"), prefix = "idea-mcp:" + mcpNonce + ":";
        if (!src.startsWith(prefix)) return null;
        try { return Integer.valueOf(src.substring(prefix.length())); } catch (NumberFormatException e) { return null; }
    }

    // ---- commands
    private void send(String cmd, JsonObject args) { send(cmd, args, null); }

    private void send(String cmd, JsonObject args, String source) {
        PlayerClient c = client;
        if (c == null) { status.setText("Start a walk or attach to a player first"); return; }
        long generation = connectionGeneration;
        c.command(cmd, args, source).thenAccept(code -> {
            if (code == null || code < 200 || code >= 300)
                postForConnection(generation, () -> status.setText("Command " + cmd + " failed (" + code + ")"));
        });
    }

    @Override public void dispose() {
        disposed = true;
        answerClock.stop();
        if (project.getUserData(KEY) == this) project.putUserData(KEY, null);
        idleTimer.stop();
        if (client != null) client.stop();
        client = null;
        tasks.forEach(f -> f.cancel(true));                              // running answer CLIs
        java.util.concurrent.Future<?> pt = primingTask; if (pt != null) pt.cancel(true);   // and a priming run (it kills its CLI)
        if (running != null) { dev.arahet.idea.core.NativePlayer.kill(running); running = null; }  // at once: IDEA may exit before a pooled stop
    }
}
