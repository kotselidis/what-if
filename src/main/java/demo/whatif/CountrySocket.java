package demo.whatif;

import io.quarkus.websockets.next.CloseReason;
import io.quarkus.websockets.next.OnClose;
import io.quarkus.websockets.next.OnOpen;
import io.quarkus.websockets.next.OnTextMessage;
import io.quarkus.websockets.next.WebSocket;
import io.quarkus.websockets.next.WebSocketConnection;
import io.vertx.core.buffer.Buffer;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jboss.logging.Logger;
import tools.jackson.databind.ObjectMapper;

/** The page asks for one picture after the other, and sends laws. The newest page gets the country. */
@Singleton
@WebSocket(path = "/country")
public class CountrySocket {

    private static final int MOVED = 4000; // tells the older page not to come back by itself
    private static final Logger LOG = Logger.getLogger("Country");

    /** One of them: a look, which asks for a picture; a law, or what it should do in plain words, with the day from which it holds; to begin again; to stop writing; the papers of today; or the file of a language model. */
    public record Wish(Country.Look look, String law, String wish, Integer day, Boolean again, Boolean stop, Boolean papers, String model) {
    }

    /** With each picture. @param ready false while the island is made @param curves only when they changed @param writer whether there is a language model @param trouble why the last one did not start */
    public record News(boolean ready, int monsters, String problem, Country.State state, History.Told told, Country.Curves curves, Writer.State writer, String trouble) {
    }

    /** Something else that was asked for is done. @param parted day in which a new history began, under this law @param broken why there was none */
    public record Done(boolean done, String law, Integer parted, String broken) {
    }

    /** While the model writes. @param piece the next letters of a law @param retry why it has to write it again @param papers all at once */
    public record Written(String piece, String retry, Writer.Papers papers) {
    }

    @Inject
    Country country;
    @Inject
    History history;
    @Inject
    Writer writer;
    @Inject
    ObjectMapper json;

    private volatile WebSocketConnection page;
    private volatile int known = -1; // the curves that the page has

    @OnOpen
    void open(WebSocketConnection next) {
        var before = page;
        page = next;
        known = -1;
        if (before != null && before.isOpen()) {
            before.close(new CloseReason(MOVED, "moved")).subscribe().with(done -> { }, failed -> { });
        }
    }

    @OnClose
    void close(WebSocketConnection gone) {
        if (page == gone) {
            page = null;
        }
    }

    @OnTextMessage
    void wish(String text, WebSocketConnection from) throws Exception {
        var wish = json.readValue(text, Wish.class);
        if (!country.ready()) {
            send(from, new News(false, 0, country.problem(), null, null, null, writer.state(), null));
        } else if (wish.look != null) {
            var frame = country.frame(wish.look);
            var curves = country.curves();
            send(from, new News(true, Country.MONSTERS, null, frame.state(), history.told(), curves.version() == known ? null : curves, writer.state(), writer.problem()));
            known = curves.version();
            if (from.isOpen()) {
                show(from, Buffer.buffer(frame.picture()));
            }
        } else if (wish.stop != null) {
            writer.stop();
        } else if (wish.model != null) {
            writer.use(wish.model);
        } else if (wish.papers != null) {
            Thread.ofVirtual().start(() -> print(from));
        } else {
            Thread.ofVirtual().start(() -> change(wish, from)); // the pictures go on meanwhile
        }
    }

    private void change(Wish wish, WebSocketConnection from) {
        Integer parted = null;
        String broken = null;
        String law = null;
        try {
            if (wish.again != null) {
                country.again();
            } else if (wish.wish != null) {
                var granted = writer.grant(wish.wish, wish.day, piece -> send(from, new Written(piece, null, null)), why -> send(from, new Written(null, why, null)));
                parted = granted.day();
                law = granted.law();
            } else {
                parted = country.whatIf(wish.day, wish.law);
            }
        } catch (Law.Broken e) {
            broken = e.getMessage();
        } catch (Writer.Stopped e) {
            broken = "Stopped";
        } catch (Exception e) {
            LOG.error("The country did not change", e);
            broken = "That did not work: " + e.getMessage();
        }
        send(from, new Done(true, law, parted, broken));
    }

    private void print(WebSocketConnection to) {
        try {
            var papers = writer.papers();
            if (papers != null) {
                send(to, new Written(null, null, papers));
            }
        } catch (Exception e) {
            LOG.warn("No papers today", e);
        }
    }

    private void send(WebSocketConnection to, Object news) {
        if (to.isOpen()) {
            try {
                to.sendTextAndAwait(json.writeValueAsString(news));
            } catch (RuntimeException e) { // the page left just now
                LOG.debug("Nobody is there", e);
            }
        }
    }

    private static void show(WebSocketConnection to, Buffer picture) {
        try {
            to.sendBinaryAndAwait(picture);
        } catch (RuntimeException e) { // the page left just now
            LOG.debug("Nobody is there", e);
        }
    }
}
