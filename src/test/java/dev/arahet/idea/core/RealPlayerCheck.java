package dev.arahet.idea.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Real-path check against a running Codewalk player (not a stand-in):
 * java ... RealPlayerCheck <port> <projectRoot>
 * Connects, sends play, waits for a phrase event with code, checks the file resolves under the project root,
 * sends next and pause, and prints what it saw.
 */
public final class RealPlayerCheck {
    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        String root = args[1];
        List<PlayerEvent> seen = new CopyOnWriteArrayList<>();
        PlayerClient client = PlayerClient.forTest(port, seen::add);
        client.start();
        long t0 = System.nanoTime();
        waitFor(() -> !seen.isEmpty(), 5000);
        PlayerEvent hello = seen.isEmpty() ? null : seen.get(0);
        System.out.println("first event: " + (hello == null ? "none" : hello.type + " status=" + hello.status
                + " current=" + (hello.phrase == null ? "none" : hello.phrase.id)));
        int play = client.command("play").get(10, TimeUnit.SECONDS);
        System.out.println("play -> HTTP " + play);
        waitFor(() -> seen.stream().anyMatch(e -> "phrase".equals(e.type) && e.phrase != null && e.phrase.hasCode()), 20000);
        PlayerEvent ph = seen.stream().filter(e -> "phrase".equals(e.type) && e.phrase != null && e.phrase.hasCode()).findFirst().orElse(null);
        if (ph != null) {
            String path = PathResolver.resolve(root, null, ph.phrase.file, false);
            System.out.printf("phrase %s: %s:%d-%d  status=%s  exists=%s  after %.1f s%n", ph.phrase.id, ph.phrase.file,
                    ph.phrase.start, ph.phrase.end, ph.status, path != null && Files.isRegularFile(Path.of(path)), (System.nanoTime() - t0) / 1e9);
        } else System.out.println("no phrase with code within 20 s");
        int before = seen.size();
        System.out.println("next -> HTTP " + client.command("next").get(10, TimeUnit.SECONDS));
        waitFor(() -> seen.size() > before, 8000);
        System.out.println("pause -> HTTP " + client.command("pause").get(10, TimeUnit.SECONDS));
        Thread.sleep(800);
        System.out.println("events seen: " + seen.size() + "; types: " + seen.stream().map(e -> e.type).distinct().toList());
        System.out.println("last status: " + seen.stream().map(e -> e.status).filter(s -> s != null).reduce((a, b) -> b).orElse("?"));
        client.stop();
        System.exit(ph != null ? 0 : 1);
    }

    private static void waitFor(java.util.function.BooleanSupplier cond, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (!cond.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(100);
    }
}
