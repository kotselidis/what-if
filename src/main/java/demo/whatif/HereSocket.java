package demo.whatif;

import io.quarkus.websockets.next.OnOpen;
import io.quarkus.websockets.next.WebSocket;
import org.jboss.logging.Logger;

/** Each page holds this line as long as it is open, whatever it shows, so that the demo knows when the last one was closed. */
@WebSocket(path = HereSocket.PATH)
public class HereSocket {

    static final String PATH = "/here";

    @OnOpen
    void open() {
        Logger.getLogger(HereSocket.class).debug("A page is here");
    }
}
