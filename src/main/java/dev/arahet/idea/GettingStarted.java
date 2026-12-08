package dev.arahet.idea;

import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.components.JBScrollPane;
import org.jetbrains.annotations.Nullable;

import javax.swing.Action;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.event.HyperlinkEvent;
import java.awt.Dimension;

/** The setup guide (welcome card › Setup Guide): what Codewalk needs, how to set it up, the first steps. */
final class GettingStarted extends DialogWrapper {
    static final String HTML = """
        <html><body style='font-family:sans-serif'>
        <h2>Codewalk: setup guide</h2>
        <p>Codewalk plays <b>walks</b>: narrated, step-by-step tours of a project's code. As each phrase plays, the editor
        opens the code it talks about, and a floating window shows the matching part of a diagram.</p>
        <h3>What you need</h3>
        <ul>
          <li><b>Python 3.10 or newer</b> on this computer: <a href='https://www.python.org/downloads/'>python.org</a>.
              The plugin finds it by itself; otherwise set it in Settings &gt; Tools &gt; Codewalk.</li>
          <li><i>For narration (optional):</i> an <b>Azure Speech</b> key and its region. The free F0 tier is enough.
              Without a key, walks play as captions.</li>
          <li><i>For answers and new walks (optional):</i> the <b>Codex CLI</b> or <b>Claude Code</b>, installed and signed in
              with your own account.</li>
          <li><i>Diagrams of new walks:</i> nothing to install. PlantUML comes with the plugin and runs with the IDE's own Java.</li>
        </ul>
        <h3>Set up</h3>
        <ol>
          <li><b>To play a walk</b> nothing more is needed: Python is found by itself, and without a voice key walks play as
              captions.</li>
          <li><b>Voice:</b> Settings &gt; Tools &gt; Codewalk &gt; Voice: tick <i>Narrate</i>, paste your Azure Speech key and its
              region, then <b>Apply</b>. The key goes into IDEA's password store. The next <b>Start</b> asks your consent once.</li>
          <li><b>Quick answers:</b> press <b>Detect Python, Claude and Codex</b>, then choose which one answers. It must already be
              signed in. Your first question asks your consent once.</li>
          <li><b>Go deeper:</b> under <i>Go deeper session for this project</i>, choose Claude or Codex and paste the session: a Claude
              Code session id (the file names under <code>~/.claude/projects/&lt;project&gt;/</code>), or a Codex session id or
              the thread name the Codex app shows. For a Claude session in WSL, choose its distribution from the list of
              those installed on this computer.</li>
          <li><b>Or let it be set up for you</b>, from the welcome card (the <b>?</b> in the Codewalk panel's title bar):
              <b>Setup Script (PowerShell)…</b> on Windows, or <b>Copy Setup Prompt…</b> for a Codex or Claude Code session on
              any system. Both find what is installed, ask a few questions, install nothing, never ask for keys, and write
              <code>~/.config/codewalk/codewalk-setup.json</code>. <b>Import the Result…</b> lists every change before it
              applies it; settings the file leaves out stay as they are.</li>
          <li><b>From another machine:</b> there, <b>Apply</b>, then <b>Export…</b> (with or without the Azure key); here,
              <b>Import…</b>. A file with the key must be kept private.</li>
        </ol>
        <h3>First steps</h3>
        <ol>
          <li>Open the project as an IDE project. Walks are stored in its <code>walks/</code> folder.</li>
          <li>Pick a walk in the list and press <b>Start</b>, then <b>Play</b>. Use the ◀ ▶ buttons, the
              <b>Contents</b> tab, or the floating diagram's strip to move around.</li>
          <li>Just looking? <b>Open Sample Walk…</b> (folder icon in the title bar) copies a small project with a walk of
              Codewalk's own code; it plays at once.</li>
          <li>No walk yet? Press <b>＋</b>. The Codex CLI or Claude Code writes one for this project (10–40 minutes).</li>
          <li>Type a question in <b>Ask</b> while a walk plays. <b>Go deeper</b> sends it to a longer-running session
              that you set in the settings.</li>
          <li>Click a box in the diagram to open the code behind it.</li>
        </ol>
        <h3>What leaves your computer</h3>
        <p>Nothing, until you allow it. Narration sends phrase texts, and the answers it reads aloud, to Azure Speech.
        Questions, the code lines they point at, and new walks go to OpenAI or Anthropic through their CLI, under your
        own account. The plugin asks once for each of these. It has no telemetry. Details: PRIVACY.md in the plugin
        folder.</p>
        <p>The full guide: <a href='https://github.com/Will-Mld/idea-codewalk/blob/main/README.md'>Codewalk for IntelliJ IDEA</a>. Questions or bugs: <a href='https://github.com/Will-Mld/idea-codewalk/issues'>GitHub issues</a>.</p>
        </body></html>""";

    GettingStarted(Project project) {
        super(project, false);
        setTitle("Codewalk: Setup Guide");
        setOKButtonText("Close");
        init();
    }

    @Override protected Action[] createActions() { return new Action[]{getOKAction()}; }

    @Override protected @Nullable JComponent createCenterPanel() {
        JEditorPane pane = new JEditorPane("text/html", HTML);
        pane.setEditable(false);
        pane.addHyperlinkListener(e -> { if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED && e.getURL() != null) BrowserUtil.browse(e.getURL().toString()); });
        JBScrollPane scroll = new JBScrollPane(pane);
        scroll.setPreferredSize(new Dimension(560, 520));
        return scroll;
    }
}
