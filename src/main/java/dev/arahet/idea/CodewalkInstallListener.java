package dev.arahet.idea;

import com.intellij.ide.plugins.DynamicPluginListener;
import com.intellij.ide.plugins.IdeaPluginDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import org.jetbrains.annotations.NotNull;

/** Installed without a restart: no project opens, so the install notice is shown here (once, see CodewalkStartup). */
public final class CodewalkInstallListener implements DynamicPluginListener {
    @Override public void pluginLoaded(@NotNull IdeaPluginDescriptor descriptor) {
        if (!"dev.arahet.codewalk".equals(descriptor.getPluginId().getIdString())) return;
        Project[] open = ProjectManager.getInstance().getOpenProjects();
        if (open.length > 0) CodewalkStartup.noticeOnce(open[0]);
    }
}
