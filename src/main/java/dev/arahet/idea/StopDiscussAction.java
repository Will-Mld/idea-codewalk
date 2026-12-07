package dev.arahet.idea;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindowManager;
import org.jetbrains.annotations.NotNull;

/**
 * "Codewalk: Stop and Discuss": the panel's D key, reachable from anywhere in the IDE (Find Action, or a shortcut the
 * user assigns in Settings › Keymap). Pauses the walk and asks for a note to its author.
 */
public final class StopDiscussAction extends AnAction {
    @Override public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        if (project == null) return;
        CodewalkPanel panel = project.getUserData(CodewalkPanel.KEY);
        if (panel != null) { panel.stopAndDiscuss(); return; }
        var tw = ToolWindowManager.getInstance(project).getToolWindow("Codewalk");
        if (tw != null) tw.activate(null);
    }

    @Override public void update(@NotNull AnActionEvent e) { e.getPresentation().setEnabled(e.getProject() != null); }

    @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }
}
