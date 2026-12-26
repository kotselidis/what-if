package demo.whatif;

import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.beehive.jitllm.api.CancellationToken;
import org.beehive.jitllm.api.GenerationRequest;
import org.beehive.jitllm.api.GenerationSession;
import org.beehive.jitllm.api.LocalModel;
import org.beehive.jitllm.api.LocalModels;
import org.beehive.jitllm.api.ModelOptions;
import org.beehive.jitllm.api.TextGenerationModel;
import org.beehive.jitllm.api.ThinkingMode;
import org.beehive.jitllm.runtime.backend.BackendId;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/** A language model that writes house rules from plain words, and what the papers of both worlds say. It sits in this process, and shares the GPU with the island. */
@ApplicationScoped
public class Writer {

    /** NONE: nobody has pointed to a model yet. */
    enum State {
        NONE, LOADING, READY, FAILED
    }

    /** Somebody pressed Stop. */
    static final class Stopped extends Exception {
    }

    static final String RULES = """
            You write house rules for an island of cookie-loving monsters, in Java. Somebody says what they want; you answer with exactly two Java methods and nothing else.

            float give(float jars)
              How many jars of cookies a monster with this many jars has to give away each day. On average a monster has 1 jar, so 0.01 is very hungry, 10 is a lot and 100 is a huge hoard. In the beginning everybody has 1.
              It is taken a little with each game, one twelfth of it, and there are twelve games a day. (jars - 10.0) * 12.0 for everybody above 10 takes all that is above 10 at once, so it is a limit of 10.
              Nobody can give more than they have, and a negative number does not work: cookies are handed out by get.
            float get(float jars)
              All these cookies are handed out again at once, and this says who gets how much compared to others: 1 for everybody gives everybody the same,
              jars < 0.5 ? 1.0 : 0.0 gives them only to the hungry, jars * jars gives nearly everything to the biggest hoards. Never use jars alone: everybody would get back what they gave. It may not be 0 for everybody.

            The monsters play for cookies, and without rules a few end up with nearly all of them by luck alone. Giving jars * 0.05 a day keeps the island rather equal, 0.01 changes little. jars * 12.0 collects everything with each game: with get 1 all are exactly equal, always.
            Neither method knows the day, the monster or anything else. If the wish needs that, write the closest rule that is possible.
            Without a limit or a threshold in the wish, everybody gives. If the wish only says who should get cookies, everybody gives jars * 0.05.
            No sharing means: give returns 0 and get returns 1.
            Only arithmetic, if, the ?: operator, float variables, and sqrt exp abs pow min max are available. No loops, no Math., no other methods, no imports.
            Begin every answer with one short comment that says what the rule does. No markdown, no explanation.

            Example. Wish: The big hoards feed the hungry
            /** Whoever has more than 5 jars gives 10% of them to the hungry. */
            float give(float jars) {
                return jars > 5.0 ? jars * 0.1 : 0.0;
            }
            float get(float jars) {
                return jars < 0.5 ? 1.0 : 0.0;
            }""";

    private static final String EDITOR = """
            You are the editor of The Daily Crumb, the newspaper of an island where millions of little monsters play rock, paper, scissors for cookies. You get today's facts and write the top of the front page.
            First line: a funny headline of at most 8 words. Second line: one funny sentence of at most 24 words. Nothing else, no markdown, no quotes around it, no date.
            Each time find another joke. Use only the facts of today. Do not invent names, places or numbers, and copy numbers exactly. Never write Java or method names. Do not say that this is a simulation.
            Cookies come and go by luck, not by merit. Take cookies as seriously as a real paper takes the economy.""";

    private static final int CONTEXT = 8192;
    private static final int FULL = 7000; // then the conversation begins again, in a pause
    private static final int TRIES = 3;
    private static final Logger LOG = Logger.getLogger("Writer");

    @ConfigProperty(name = "whatif.model")
    Optional<String> file;
    @Inject
    Country country;

    private final ExecutorService thread = Executors.newSingleThreadExecutor(Thread.ofPlatform().name("writer").daemon().factory());
    private LocalModel model;
    private final GenerationSession[] desks = new GenerationSession[2]; // of the editors on both islands
    private GenerationSession talk; // one long conversation, so the model never reads its instructions twice, and knows what "the same, but" means
    private String mine = ""; // the last law that the model knows about
    private volatile CancellationToken stop = new CancellationToken();
    private volatile CancellationToken press = new CancellationToken();
    private volatile State state = State.NONE;
    private volatile String problem;
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile Runnable listener = () -> { };

    void start(@Observes StartupEvent event) {
        if (file.isPresent() && !file.get().isBlank()) {
            use(file.get());
        }
    }

    /** Loads a model, unless there is one already. {@link #listen} tells how it went. @param file a GGUF file on this computer */
    synchronized void use(String file) {
        if (state == State.LOADING || state == State.READY) {
            return;
        }
        problem = null;
        become(State.LOADING);
        thread.submit(() -> {
            try {
                while (!country.ready()) { // one after the other: the island is what monsters came for
                    if (!country.problem().isEmpty()) {
                        throw new IllegalStateException("there is no country");
                    }
                    Thread.sleep(50);
                }
                long begin = System.nanoTime();
                Path path = path(file);
                if (Files.isDirectory(path)) {
                    throw new IllegalArgumentException(path + " is a folder. Take the .gguf file in it");
                }
                if (!Files.isRegularFile(path)) {
                    throw new IllegalArgumentException("there is no file " + path);
                }
                open(path);
                warm();
                LOG.infof("Ready for wishes after %.0f s: %s", (System.nanoTime() - begin) / 1e9, path.getFileName());
            } catch (Throwable t) {
                LOG.errorf("No wishes: %s", t.getMessage());
                LOG.debug("The model did not start", t);
                shut();
                problem = t.getMessage() == null ? t.toString() : t.getMessage();
                become(State.FAILED);
            }
        });
    }

    /** Monsters paste paths with quotes around them, or the way a terminal writes them. */
    static Path path(String text) {
        return Path.of(text.strip().replaceAll("^(['\"])(.*)\\1$", "$2").replace("\\ ", " ").replaceFirst("^~(?=/)", System.getProperty("user.home")));
    }

    private void open(Path path) throws Exception {
        var gpu = BackendId.of(System.getProperty("os.name").startsWith("Mac") ? "metal" : "cuda");
        for (var thinking : new ThinkingMode[] {ThinkingMode.DISABLED, ThinkingMode.DEFAULT}) {
            var options = ModelOptions.builder().contextLength(CONTEXT).maxConcurrentSessions(3).backend(gpu).thinkingMode(thinking).build();
            try {
                model = LocalModels.load(path, options);
                talk = ((TextGenerationModel) model).newSession();
                for (int i = 0; i < desks.length; i++) {
                    desks[i] = ((TextGenerationModel) model).newSession();
                }
                return;
            } catch (IllegalArgumentException e) { // some models cannot think, and do not like to be told not to
                if (model != null) {
                    model.close();
                    model = null;
                }
                if (thinking == ThinkingMode.DEFAULT) {
                    throw e;
                }
            }
        }
    }

    /** Lets the model read its instructions, which takes the longest, and write one law that nobody sees. */
    private void warm() {
        become(State.LOADING);
        talk.reset();
        write("Wish: No sharing", piece -> { }, new CancellationToken());
        mine = Law.FIRST;
        become(State.READY);
    }

    State state() {
        return state;
    }

    /** Why the last model did not start, or null. */
    String problem() {
        return problem;
    }

    /** @param listener is told when {@link #state()} is another one */
    void listen(Runnable listener) {
        this.listener = listener;
    }

    private void become(State next) {
        state = next;
        listener.run();
    }

    /** Ends the wish that is being written, if there is one. */
    void stop() {
        stop.cancel();
    }

    /** A law that is in force now. @param day since when */
    record Granted(String law, int day) {
    }

    /**
     * Writes a law and puts it into force. If it does not compile, the model hears why, and tries again.
     *
     * @param piece gets the law while it is written @param again is told what was wrong, before the next try
     */
    Granted grant(String wish, int day, Consumer<String> piece, Consumer<String> again) throws Exception {
        if (state != State.READY) {
            throw new Law.Broken("The language model is not ready yet");
        }
        String asked = wish.strip().replaceAll("\\s+", " ");
        if (asked.isEmpty() || asked.length() > 200) {
            throw new Law.Broken(asked.isEmpty() ? "Say what should change" : "That wish is too long");
        }
        press.cancel();
        var token = new CancellationToken();
        stop = token;
        try {
            return thread.submit(() -> {
                country.share(true);
                try {
                    return grant(asked, day, piece, again, token);
                } finally {
                    country.share(false);
                    if (talk.position() > FULL) {
                        become(State.LOADING);
                        thread.submit(this::warm);
                    }
                }
            }).get();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw e;
        }
    }

    private Granted grant(String wish, int day, Consumer<String> piece, Consumer<String> again, CancellationToken token) throws Exception {
        String now = country.law();
        String say = (now.equals(mine) ? "" : now.equals(Law.FIRST) ? "Nobody has to share now, as at the beginning.\n" : "The rule in force now is:\n" + now + "\n") + "Wish: " + wish;
        mine = now;
        for (int i = 1;; i++) {
            String law = clean(write(say, piece, token));
            if (token.isCancelled()) {
                throw new Stopped();
            }
            try {
                int since = country.whatIf(day, law);
                mine = law;
                return new Granted(law, since);
            } catch (Law.Broken e) {
                LOG.infof("The model wrote a rule that does not work. %s", e.getMessage());
                if (i == TRIES) {
                    throw new Law.Broken("The language model found no rule for this. " + e.getMessage());
                }
                again.accept(e.getMessage());
                say = "That does not compile. " + e.getMessage() + ". Answer with both corrected methods only.";
            }
        }
    }

    private String write(String say, Consumer<String> piece, CancellationToken token) {
        return talk.generate(GenerationRequest.builder().systemPrompt(RULES).prompt(say).maxNewTokens(400).temperature(0f).cancellation(token)
                .onEvent(e -> piece.accept(e.text())).build()).text();
    }

    /** What the papers of one day say in both worlds. */
    record Papers(int day, List<Paper> papers) {
    }

    record Paper(String headline, String story) {
    }

    /** A wish is more urgent, and ends this. @return no papers if there was no time to finish them, and null if they are being written already */
    Papers papers() throws Exception {
        if (state != State.READY || !busy.compareAndSet(false, true)) {
            return null;
        }
        var token = new CancellationToken();
        press = token;
        try {
            return thread.submit(() -> {
                country.share(true);
                try {
                    var news = country.news();
                    var papers = new ArrayList<Paper>();
                    for (int i = 0; i < news.facts().size() && !token.isCancelled(); i++) {
                        if (desks[i].position() > FULL) {
                            desks[i].reset();
                        }
                        String[] lines = desks[i].generate(GenerationRequest.builder().systemPrompt(EDITOR).prompt(news.facts().get(i)).maxNewTokens(90).temperature(0f).cancellation(token).build()).text()
                                .replaceAll("(?s)<think>.*?</think>", "").replaceAll("[*#\"]", "").strip().split("\\s*\\n\\s*", 2);
                        papers.add(new Paper(lines[0], lines.length > 1 ? lines[1].replaceAll("\\s+", " ") : ""));
                    }
                    return new Papers(news.day(), token.isCancelled() ? List.of() : papers);
                } finally {
                    country.share(false);
                }
            }).get();
        } finally {
            busy.set(false);
        }
    }

    /** Models like to wrap code, and to write more Java than is needed here. */
    static String clean(String text) {
        return text.replaceAll("(?s)<think>.*?</think>", "").replaceAll("```(java)?", "").replaceAll("\\b(?:(?:public|private|static|final) +)+(?=float\\b)", "")
                .replaceAll("\\bMath\\.", "").replaceAll("\\(float\\) *", "").strip() + "\n";
    }

    void close(@Observes ShutdownEvent event) throws Exception {
        stop.cancel();
        press.cancel();
        thread.submit(this::shut);
        thread.shutdown();
        thread.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    private void shut() {
        for (int i = 0; i < desks.length; i++) {
            if (desks[i] != null) {
                desks[i].close();
                desks[i] = null;
            }
        }
        if (talk != null) {
            talk.close();
            talk = null;
        }
        if (model != null) {
            model.close();
            model = null;
        }
    }
}
