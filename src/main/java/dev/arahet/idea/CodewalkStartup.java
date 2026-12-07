package dev.arahet.idea;

import com.intellij.ide.util.PropertiesComponent;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.ProjectActivity;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import org.jetbrains.annotations.NotNull;

/**
 * Once per installation: a notice that points at the Codewalk panel, where the
 * welcome card has setup, the setup wizard and the sample walk. Runs when a project opens; {@link CodewalkInstallListener}
 * covers an install without restart.
 */
public final class CodewalkStartup implements ProjectActivity {
    static final String KEY_NOTICE = "codewalk.installNoticeShown";     // application level

    /** A suspend function in Kotlin; returning at once means it finished without suspending. */
    @Override public Object execute(@NotNull Project project, @NotNull Continuation<? super Unit> continuation) {
        noticeOnce(project);
        return Unit.INSTANCE;
    }

    static void noticeOnce(Project project) {
        PropertiesComponent app = PropertiesComponent.getInstance();
        if (app.getBoolean(KEY_NOTICE, false)) return;
        app.setValue(KEY_NOTICE, true);
        ApplicationManager.getApplication().invokeLater(() -> {
            if (project.isDisposed()) return;
            NotificationGroupManager.getInstance().getNotificationGroup("Codewalk")
                    .createNotification("Codewalk is installed",
                            "Open the Codewalk panel to set it up (by hand, with a setup script, or with a prompt for your agent) "
                                    + "and to try the sample walk.", NotificationType.INFORMATION)
                    .addAction(NotificationAction.createSimpleExpiring("Open Codewalk", () -> {
                        ToolWindow tw = ToolWindowManager.getInstance(project).getToolWindow("Codewalk");
                        if (tw != null) tw.activate(null);
                    }))
                    .notify(project);
        });
    }
}
