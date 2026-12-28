package demo.whatif;

import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.websockets.next.OpenConnections;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;

/** Ends the demo when its page is closed. Reloading it is no reason to end, and neither is that nobody has opened it yet. KEEP=true keeps it running. */
@ApplicationScoped
public class Leave {

    private static final long PATIENCE = 5_000_000_000L; // ns without a page
    private static final long LONGEST = 20_000; // ms for tidying up

    @Inject
    OpenConnections connections;

    void start(@Observes StartupEvent event) {
        if (!"true".equals(System.getenv("KEEP"))) {
            Thread.ofPlatform().daemon().name("leave").start(this::watch);
        }
    }

    private void watch() {
        try {
            boolean seen = false;
            for (long last = 0; !seen || System.nanoTime() - last < PATIENCE; Thread.sleep(500)) {
                if (connections.stream().anyMatch(c -> c.handshakeRequest().path().equals(HereSocket.PATH))) {
                    seen = true;
                    last = System.nanoTime();
                }
            }
            System.out.println("The page was closed, so the demo ends.");
            Quarkus.asyncExit(0);
            Thread.sleep(LONGEST);
            Runtime.getRuntime().halt(0); // something hangs
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Also programs that the demo has started end with it. */
    void stop(@Observes ShutdownEvent event) {
        ProcessHandle.current().descendants().forEach(ProcessHandle::destroy);
    }
}
