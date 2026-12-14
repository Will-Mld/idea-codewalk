package dev.arahet.idea;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;

/**
 * Asks, once per service and provider, before anything leaves the computer (JetBrains Marketplace Approval Guidelines
 * 2.2 d: explicit permission before transferring data). A "yes" is remembered in the application settings; it is
 * never exported or imported. EDT only.
 */
final class Consent {
    private Consent() {}

    static String company(String provider) { return "claude".equals(provider) ? "Anthropic" : "OpenAI"; }
    static String cli(String provider) { return "claude".equals(provider) ? "Claude Code CLI" : "Codex CLI"; }

    /** Narration: phrase texts go to Azure Speech. False = the user chose captions only (narration turned off). */
    static boolean azure(Project project) {
        CodewalkSettings s = CodewalkSettings.get();
        if (s.hasConsent("azure")) return true;
        int r = Messages.showDialog(project,
                "Narration uses Microsoft Azure Speech with your own key.\n\n"
                + "The text of each phrase you play is sent to Azure Speech, in the region you set, and the audio comes back. "
                + "When quick answers or Go deeper are on, their answers are read aloud the same way, so the answer text goes "
                + "to Azure Speech too. No code files are sent. Your Azure account's terms apply.\n\n"
                + "Allow narration? (Captions only keeps everything on this computer. You can change this in Settings > Tools > Codewalk.)",
                "Codewalk: Narration with Azure Speech", new String[]{"Allow Narration", "Captions Only"}, 1, Messages.getQuestionIcon());
        if (r == 0) { s.grantConsent("azure"); return true; }
        s.getState().azureEnabled = false;
        return false;
    }

    /** Quick answers ("quick") or Go deeper ("deeper") through a local CLI signed in with the user's own account. */
    /** v2: Go deeper's routes changed (Codex app turn, forked Claude), so an earlier yes is asked again once. */
    static String answerKey(boolean deeper, String provider) { return (deeper ? "deeper2:" : "codex".equals(provider) ? "quick2:" : "quick:") + provider; }

    static boolean answers(Project project, boolean deeper, String provider, String session) {
        String key = answerKey(deeper, provider);
        CodewalkSettings s = CodewalkSettings.get();
        if (s.hasConsent(key)) return true;
        String what = deeper
                ? "Go deeper sends your question, the narrated phrase and the code lines it points at (with up to 5 lines around "
                  + "them) to your session " + session + ", through the " + cli(provider) + " on this computer, signed in with your "
                  + "own account. "
                  + ("codex".equals(provider)
                     ? "If the session is open in the Codex app, the question becomes a normal turn of that session, run by the app with "
                       + "the session's own model and permissions (it is asked not to change files); otherwise it is resumed read-only."
                     : "Claude answers in a forked copy of the session, so the session itself is not changed; the copy may read files "
                       + "of this project with read-only tools.")
                : "Quick answers run the " + cli(provider) + " on this computer, signed in with your own account. Each question "
                  + "(typed in the panel or asked on the player page) is sent with the narrated phrase and the code lines it points at, "
                  + "with up to 5 lines around them. The CLI may read files of this project to answer; it gets read-only tools."
                  + ("codex".equals(provider)
                     ? "\n\nTo answer quickly, Codex first reads an overview when a walk starts: the project's README, the documents it "
                       + "links to, the walk's outline and the list of files (up to 90 KB). It keeps them in one read-only session for "
                       + "this project, which you will see in your Codex history."
                     : "");
        int r = Messages.showDialog(project, what + "\n\nThis goes to " + company(provider) + " under your account's terms. "
                + "If narration is on, the answer is also read aloud through Azure Speech. Allow?",
                "Codewalk: " + (deeper ? "Go Deeper" : "Quick Answers") + " with " + company(provider),
                new String[]{"Allow", "Not Now"}, 1, Messages.getQuestionIcon());     // Enter never grants
        if (r == 0) { s.grantConsent(key); return true; }
        return false;
    }

    /** Text for the New walk dialog's consent box. */
    static String generateText(String provider) {
        return "The " + cli(provider) + " reads this project's files and sends them to " + company(provider)
                + " (your own account) to write the walk. It may write inside this project and is told to write only walks/<name>/.";
    }
    static String generateKey(String provider) { return "generate:" + provider; }

    static String changeKey(String provider) { return "change:" + provider; }

    /** ✋ Discuss: an agent reads the walk and the project, and Codewalk writes the new version. */
    static boolean change(Project project, String provider) {
        CodewalkSettings s = CodewalkSettings.get();
        if (s.hasConsent(changeKey(provider))) return true;
        int r = Messages.showDialog(project,
                "To change a walk, Codewalk runs the " + cli(provider) + " on this computer, signed in with your own account. Your note, the "
                + "narrated phrase, the walk and the project files it reads go to " + company(provider) + " under your account's terms.\n\n"
                + "The agent gets read-only tools. Codewalk itself writes the change: a new version beside the old one, which is never "
                + "overwritten. It asks you before it creates any other file. Allow?",
                "Codewalk: Change Walks with " + company(provider), new String[]{"Allow", "Not Now"}, 1, Messages.getQuestionIcon());   // Enter never grants
        if (r == 0) { s.grantConsent(changeKey(provider)); return true; }
        return false;
    }
}
