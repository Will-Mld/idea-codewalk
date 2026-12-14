// One stand-in program for the onboarding tests. It acts as python, python3, py, codex, claude or wsl depending on its
// own file name, reads its answers from "<name>.fake" next to it (key=value lines) and appends every call to
// calls.log next to it, so a test can see exactly what was run. Anything it does not know exits 3.
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Text;

static class Fake {
    static Dictionary<string, string> conf = new Dictionary<string, string>();
    static string Get(string k, string d) { string v; return conf.TryGetValue(k, out v) ? v : d; }

    static int Main(string[] args) {
        string self = Process.GetCurrentProcess().MainModule.FileName;
        string dir = Path.GetDirectoryName(self);
        string name = Path.GetFileNameWithoutExtension(self).ToLowerInvariant();
        string cf = Path.Combine(dir, name + ".fake");
        if (File.Exists(cf))
            foreach (string line in File.ReadAllLines(cf)) {
                int i = line.IndexOf('=');
                if (i > 0) conf[line.Substring(0, i).Trim()] = line.Substring(i + 1).Trim();
            }
        string joined = string.Join(" ", args);
        for (int i = 0; ; i++) {                     // two copies may log at once (the plugin's card and settings page)
            try { File.AppendAllText(Path.Combine(dir, "calls.log"), name + " " + joined + "\r\n"); break; }
            catch (IOException) { if (i >= 50) throw; System.Threading.Thread.Sleep(20); }
        }
        switch (name) {
            case "python":
            case "python3": {
                int i = Array.IndexOf(args, "-c");
                if (i < 0 || i + 1 >= args.Length) return 2;
                string code = args[i + 1], ver = Get("version", "3.12.4");
                if (code.Contains("sys.version_info[:3]")) { Console.WriteLine(ver); Console.WriteLine(Get("exe", self)); return 0; }
                if (code.Contains("sys.version_info[:2]")) { string[] p = ver.Split('.'); Console.WriteLine(p[0] + "." + p[1]); return 0; }
                if (code.Contains("sys.executable")) { Console.WriteLine(Get("exe", self)); return 0; }
                return 2;
            }
            case "py":
                if (args.Length >= 3 && args[0] == "-3" && args[1] == "-c") {
                    string t = Get("target", "");
                    if (t == "") return 1;
                    Console.WriteLine(t);
                    return 0;
                }
                return 2;
            case "codex":
                if (joined == "login status") {
                    bool ok = Get("signedIn", "1") == "1";
                    Console.WriteLine(ok ? "Logged in using ChatGPT" : "Not logged in");
                    return ok ? 0 : 1;
                }
                return 3;
            case "claude":
                if (joined == "auth status") {
                    Console.WriteLine("{\"loggedIn\": " + (Get("signedIn", "1") == "1" ? "true" : "false")
                        + ", \"authMethod\": \"claude.ai\", \"email\": \"leak-check@example.invalid\", \"orgName\": \"LEAKCHECK-ORG\"}");
                    return 0;
                }
                string prompt = args.Length > 0 && args[0] == "-p" && (Get("changeMs", "") != "" || Get("quickMs", "") != "") ? Console.In.ReadToEnd() : "";
                if (prompt.StartsWith("You change a Codewalk walk") && Get("changeMs", "") != "") {    // a walk change: answers change.1.json, then change.2.json, …
                    File.AppendAllText(Path.Combine(dir, "change-prompts.log"), prompt + "\r\n=====\r\n");
                    System.Threading.Thread.Sleep(int.Parse(Get("changeMs", "0")));
                    for (int i = 1; i < 10; i++) {
                        string f = Path.Combine(dir, "change." + i + ".json");
                        if (!File.Exists(f)) continue;
                        Console.WriteLine(File.ReadAllText(f));
                        File.Delete(f);
                        return 0;
                    }
                    return 3;
                }
                if (args.Length > 0 && args[0] == "-p" && Get("quickMs", "") != "") {     // an answer: the prompt is on stdin
                    bool deeper = Array.IndexOf(args, "--resume") >= 0;
                    System.Threading.Thread.Sleep(int.Parse(Get(deeper ? "deeperMs" : "quickMs", "0")));
                    string says = Path.Combine(dir, deeper ? "deeper.txt" : "quick.txt");        // a test's own answer, used once
                    if (File.Exists(says)) { Console.WriteLine(File.ReadAllText(says)); File.Delete(says); return 0; }
                    Console.WriteLine(deeper ? "DEEPER ANSWER" : "QUICK ANSWER");
                    return 0;
                }
                return 3;
            case "wsl":
                if (joined == "-l -q") {            // wsl.exe writes UTF-16: the script must strip the NULs
                    byte[] b = Encoding.Unicode.GetBytes(Get("distros", "Ubuntu-24.04;Debian").Replace(";", "\r\n") + "\r\n");
                    Stream o = Console.OpenStandardOutput();
                    o.Write(b, 0, b.Length);
                    o.Flush();
                    return 0;
                }
                return 3;
        }
        return 4;
    }
}
