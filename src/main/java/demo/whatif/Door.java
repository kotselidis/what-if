package demo.whatif;

import io.quarkus.websockets.next.HttpUpgradeCheck;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import java.net.URI;
import java.util.Set;

/** The socket takes code. Only the demo's own page may use it, not some other page that is open in the browser. */
@ApplicationScoped
public class Door implements HttpUpgradeCheck {

    @Override
    public Uni<CheckResult> perform(HttpUpgradeContext call) {
        var request = call.httpRequest();
        boolean ours = ours(request.getHeader("Origin"), request.localAddress().port());
        return ours ? CheckResult.permitUpgrade() : CheckResult.rejectUpgrade(403);
    }

    static boolean ours(String origin, int port) {
        try {
            var from = URI.create(origin);
            return "http".equals(from.getScheme()) && Set.of("localhost", "127.0.0.1").contains(from.getHost()) && from.getPort() == port;
        } catch (RuntimeException e) {
            return false; // also without an origin
        }
    }
}
