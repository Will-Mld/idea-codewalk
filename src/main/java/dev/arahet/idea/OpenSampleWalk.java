package dev.arahet.idea;

import com.intellij.ide.impl.ProjectUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import dev.arahet.idea.core.StarterKit;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * "Open Sample Walk…": copies the starter kit (docs + a sample walk of codewalk's own code, playable at once) to a
 * folder the user picks and opens it in a new window.
 */
final class OpenSampleWalk {
    private OpenSampleWalk() {}

    static void run(Project project) {
        Path kit = StarterKit.inPlugin(CodewalkPanel.engineDir());
        if (kit == null) { Messages.showErrorDialog(project, "The starter kit was not found in the plugin folder. Reinstall the plugin.", TITLE); return; }
        // A plain question with a default place, not a bare folder chooser (the chooser read as "find the sample")
        Path target = Path.of(System.getProperty("user.home"), StarterKit.NAME);
        while (true) {
            boolean exists = Files.exists(target);
            String message = exists
                    ? "The Codewalk starter is already in\n" + target + "\n\nOpen it in a new window?"
                    : "Copy the Codewalk starter (a small project with a walk of Codewalk's own code, and its docs) to\n"
                      + target + "\n\nand open it in a new window?";
            int choice = Messages.showDialog(project, message, TITLE,
                    new String[]{exists ? "Open" : "Copy and Open", "Choose Another Folder…", "Cancel"}, 0, Messages.getQuestionIcon());
            if (choice == 0) break;
            if (choice != 1) return;
            FileChooserDescriptor d = FileChooserDescriptorFactory.createSingleFolderDescriptor()
                    .withTitle("Folder for " + StarterKit.NAME)
                    .withDescription("The folder \"" + StarterKit.NAME + "\" is created inside the folder you choose.");
            VirtualFile parent = FileChooser.chooseFile(d, project, LocalFileSystem.getInstance().findFileByPath(System.getProperty("user.home")));
            if (parent != null) target = parent.toNioPath().resolve(StarterKit.NAME);
        }
        Path chosen = target;
        if (Files.exists(chosen)) { openLater(chosen); return; }
        ProgressManager.getInstance().run(new Task.Modal(project, "Copying the Codewalk starter", true) {
            private IOException error;
            @Override public void run(@NotNull ProgressIndicator indicator) {
                indicator.setIndeterminate(true);
                try { StarterKit.copy(kit, chosen); } catch (IOException e) { error = e; return; }
                LocalFileSystem.getInstance().refreshAndFindFileByNioFile(chosen);   // here, off the EDT
            }
            @Override public void onSuccess() {
                if (error != null) { Messages.showErrorDialog(project, "Could not copy the starter: " + error.getMessage(), TITLE); return; }
                openLater(chosen);
            }
        });
    }

    private static final String TITLE = "Codewalk: Open Sample Walk";

    /**
     * Opens the starter in a NEW window, once the copy's dialog has closed. Passing the current project as
     * openOrImport's "projectToClose" made IDEA close it from inside the copy dialog, and the two waited on each other.
     */
    private static void openLater(Path target) {
        ApplicationManager.getApplication().invokeLater(
                () -> ProjectUtil.openOrImport(target, null, true), ModalityState.nonModal());
    }
}
