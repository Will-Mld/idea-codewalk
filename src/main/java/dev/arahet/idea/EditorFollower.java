package dev.arahet.idea;

import com.intellij.icons.AllIcons;
import com.intellij.ide.IdeEventQueue;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.editor.impl.DocumentMarkupModel;
import com.intellij.openapi.editor.markup.GutterIconRenderer;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.editor.markup.MarkupModel;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.JBColor;
import dev.arahet.idea.core.PlayerEvent;

import javax.swing.Icon;
import java.awt.Color;
import java.util.Objects;

/**
 * Shows the narrated phrase in the editor: highlights its lines (document markup, so every editor showing the
 * file sees it), puts a gutter icon on the first line, and opens/scrolls to it WITHOUT taking keyboard focus.
 * "Safe follow" (as Codewalk's own IDE follow): if the user is working in an editor right now (editor focused and
 * input within the last {@link #BUSY_MS} ms), the jump waits; {@link #jumpPending()} or the next idle check does it.
 * All methods must be called on the EDT.
 */
final class EditorFollower implements Disposable {
    static final long BUSY_MS = 3000;
    private static final TextAttributes RANGE = new TextAttributes();
    static {
        RANGE.setBackgroundColor(new JBColor(new Color(0xFF, 0xF3, 0xC4), new Color(0x4A, 0x42, 0x1E)));
    }

    private final Project project;
    private RangeHighlighter highlighter;
    private Target pending;
    private String lastKey;

    record Target(VirtualFile file, int line, String phraseId) {}

    EditorFollower(Project project) { this.project = project; }

    /**
     * Finds the phrase's file, refreshing the VFS only if it isn't known yet. May block on the file system
     * (e.g. WSL), so it must run on a background thread, never on the EDT and never under a read action.
     */
    static VirtualFile lookUp(String path) {
        if (path == null) return null;
        LocalFileSystem fs = LocalFileSystem.getInstance();
        VirtualFile vf = fs.findFileByPath(path);
        return vf != null ? vf : fs.refreshAndFindFileByPath(path);
    }

    /**
     * Shows the phrase. {@code vf} is the file found by {@link #lookUp} on a background thread (null if not found).
     * Returns a short status for the toolbar. EDT only.
     */
    String show(PlayerEvent.Phrase phrase, String path, VirtualFile vf) {
        if (project.isDisposed() || phrase == null) return null;
        if (!phrase.hasCode()) {
            reset();
            return "Phrase " + phrase.id + ": no code";
        }
        if (path == null) {
            reset();
            return "No project root for " + phrase.file;
        }
        String key = path + ":" + phrase.start + "-" + phrase.end + ":" + phrase.id;
        if (key.equals(lastKey) && highlighter != null && highlighter.isValid()) return null;   // repeated event
        reset();
        if (vf == null || !vf.isValid() || vf.isDirectory()) return "Not found: " + path;
        Document doc = FileDocumentManager.getInstance().getDocument(vf);
        if (doc == null) return "Not a text file: " + path;
        int lines = doc.getLineCount();
        if (lines == 0) return "Empty file: " + path;
        int s = Math.max(0, Math.min(phrase.start - 1, lines - 1));
        int e = Math.max(s, Math.min(phrase.end - 1, lines - 1));
        MarkupModel markup = DocumentMarkupModel.forDocument(doc, project, true);
        highlighter = markup.addRangeHighlighter(doc.getLineStartOffset(s), doc.getLineEndOffset(e),
                HighlighterLayer.SELECTION - 1, RANGE, HighlighterTargetArea.LINES_IN_RANGE);
        highlighter.setGutterIconRenderer(new PhraseGutter(phrase.id, phrase.text));
        lastKey = key;
        pending = new Target(vf, s, phrase.id);
        if (userBusy()) return "Phrase " + phrase.id + " ready: you are typing, use Go";
        jumpPending();
        return null;
    }

    /** A click on a diagram part asked for this code: highlight it and open it now, even while the user types. EDT only. */
    String open(PlayerEvent.Phrase phrase, String path, VirtualFile vf) {
        lastKey = null;                                   // always show again
        String note = show(phrase, path, vf);
        jumpPending();
        return note != null && note.contains("you are typing") ? null : note;
    }

    /** Performs the pending jump, if any. Returns true if it jumped. */
    boolean jumpPending() {
        Target t = pending;
        pending = null;
        if (t == null || project.isDisposed()) return false;
        if (!t.file().isValid()) {
            reset();
            return false;
        }
        // Opens without focus and centers the line. Not FileEditorManager.openTextEditor(descriptor, focus): deprecated
        // in 2026.3, and its non-blocking replacement (requestOpenTextEditor) is not in 2026.2, which we still support.
        OpenFileDescriptor d = new OpenFileDescriptor(project, t.file(), t.line(), 0);
        d.setScrollType(ScrollType.CENTER);
        if (!d.canNavigate()) return false;
        d.navigate(false);
        return true;
    }

    /** Called by the panel's idle timer: jump when the user stopped working in the editor. */
    boolean jumpIfIdle() { return pending != null && !userBusy() && jumpPending(); }

    boolean hasPending() { return pending != null; }

    /** The file and first line of the Codewalk highlight, or null (MCP status). EDT. */
    String[] highlighted() {
        RangeHighlighter h = highlighter;
        if (h == null || !h.isValid()) return null;
        Document doc = h.getDocument();
        VirtualFile vf = FileDocumentManager.getInstance().getFile(doc);
        return vf == null ? null : new String[]{vf.getPath(), String.valueOf(doc.getLineNumber(h.getStartOffset()) + 1)};
    }

    private boolean userBusy() {
        Editor selected = FileEditorManager.getInstance(project).getSelectedTextEditor();
        boolean editorFocused = selected != null && selected.getContentComponent().isFocusOwner();
        return editorFocused && IdeEventQueue.getInstance().getIdleTime() < BUSY_MS;
    }

    void reset() {
        pending = null;
        if (highlighter != null) {
            if (highlighter.isValid()) highlighter.dispose();
            highlighter = null;
        }
        lastKey = null;
    }

    @Override public void dispose() { reset(); }

    /** Gutter mark on the narrated phrase's first line; the tooltip shows the phrase text. */
    private static final class PhraseGutter extends GutterIconRenderer {
        private final String id, text;
        PhraseGutter(String id, String text) { this.id = id; this.text = text; }
        @Override public Icon getIcon() { return AllIcons.Actions.Execute; }
        @Override public String getTooltipText() {
            String t = text == null ? "" : text;
            // IDEA renders gutter tooltips as HTML: the walk's text is escaped
            return com.intellij.openapi.util.text.StringUtil.escapeXmlEntities("Walk phrase " + id + ": " + (t.length() > 300 ? t.substring(0, 300) + "…" : t));
        }
        @Override public boolean equals(Object o) { return o instanceof PhraseGutter g && Objects.equals(g.id, id); }
        @Override public int hashCode() { return Objects.hashCode(id); }
    }
}
