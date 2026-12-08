package dev.arahet.idea;

import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import org.jetbrains.annotations.NotNull;

/** Registers the "Codewalk" tool window. DumbAware: it needs no indexes, so it works while IDEA is indexing. */
public final class CodewalkToolWindowFactory implements ToolWindowFactory, DumbAware {
    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        CodewalkPanel panel = new CodewalkPanel(project);
        Content content = ContentFactory.getInstance().createContent(panel, "", false);
        content.setDisposer(panel);
        toolWindow.getContentManager().addContent(content);
        // ⚙ in the tool window title opens Settings › Tools › Codewalk (Python, Azure, answers, Go deeper session)
        toolWindow.setTitleActions(java.util.List.of(new com.intellij.openapi.project.DumbAwareAction(
                "Get Started", "Setup, the setup wizard and the sample walk (the welcome card)", com.intellij.icons.AllIcons.Actions.Help) {
            @Override public void actionPerformed(@NotNull com.intellij.openapi.actionSystem.AnActionEvent e) { panel.showWelcome(); }
        }, new com.intellij.openapi.project.DumbAwareAction(
                "Open Sample Walk…", "A small project with docs and a walk of Codewalk's own code that plays at once", com.intellij.icons.AllIcons.Actions.MenuOpen) {
            @Override public void actionPerformed(@NotNull com.intellij.openapi.actionSystem.AnActionEvent e) { OpenSampleWalk.run(project); }
        }, new com.intellij.openapi.project.DumbAwareAction(
                "Attach to a Running Player…", "Connect to a Codewalk player started outside the plugin (by port)", com.intellij.icons.AllIcons.Actions.Lightning) {
            @Override public void actionPerformed(@NotNull com.intellij.openapi.actionSystem.AnActionEvent e) { panel.promptAttach(); }
        }, new com.intellij.openapi.project.DumbAwareAction(
                "Codewalk Settings", "Python, Azure voice, answer CLI and the Go deeper session", com.intellij.icons.AllIcons.General.Settings) {
            @Override public void actionPerformed(@NotNull com.intellij.openapi.actionSystem.AnActionEvent e) {
                com.intellij.openapi.options.ShowSettingsUtil.getInstance().showSettingsDialog(project, CodewalkConfigurable.class);
            }
        }));
    }
}
