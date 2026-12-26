package demo.whatif;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;

/** The model that looks ahead. It comes from Hugging Face at the first start, and stays in a folder of this computer. */
final class Store {

    /** @param name where it is kept @param from its place on Hugging Face, at a fixed revision */
    private record Item(String name, String from, long size, String sha256) {
    }

    private static final List<Item> ITEMS = List.of(
            new Item("toto-22m/config.json", "Datadog/Toto-2.0-22m/resolve/685e4ae3e2be8d8998025e53dd98e7fdcb296a89/config.json",
                    593, "abeaf0fcd54aaac66757fde69ec3ddb4d3bfdcf96e0c8f767aefd03ab4c9e8d9"),
            new Item("toto-22m/model.safetensors", "Datadog/Toto-2.0-22m/resolve/685e4ae3e2be8d8998025e53dd98e7fdcb296a89/model.safetensors",
                    87_669_368, "9cd503d82df3aa71747862688f47a31c1d0a4b80f898df6e046189016eaa21dd"));

    private static final String HUB = "https://huggingface.co/";

    private final Path folder;
    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20)).build();

    Store(Path folder) {
        this.folder = folder;
    }

    Path model() {
        return folder.resolve("toto-22m");
    }

    /** Downloads what is not here yet. An interrupted download goes on where it stopped. */
    void fill(Consumer<String> doing) throws IOException, InterruptedException {
        if (ITEMS.stream().allMatch(this::here)) {
            return;
        }
        Files.createDirectories(folder);
        try (var file = FileChannel.open(folder.resolve("lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            var lock = file.tryLock();
            if (lock == null) {
                doing.accept("Waiting for another start of the demo to finish its downloads");
                lock = file.lock();
            }
            fetch(doing);
        }
    }

    private void fetch(Consumer<String> doing) throws IOException, InterruptedException {
        var missing = ITEMS.stream().filter(i -> !here(i)).toList();
        long all = missing.stream().mapToLong(Item::size).sum();
        long done = 0;
        for (var item : missing) {
            long before = done;
            download(item, n -> doing.accept("Downloading the forecasting model, only this once: %,d of %,d MB".formatted((before + n) / 1_000_000, all / 1_000_000)));
            done += item.size;
        }
    }

    private boolean here(Item item) {
        try {
            return Files.size(folder.resolve(item.name)) == item.size;
        } catch (IOException e) {
            return false;
        }
    }

    private void download(Item item, Consumer<Long> progress) throws IOException, InterruptedException {
        var to = folder.resolve(item.name);
        var part = to.resolveSibling(to.getFileName() + ".part");
        Files.createDirectories(to.getParent());
        long have = Files.exists(part) ? Files.size(part) : 0;
        if (have >= item.size) {
            Files.delete(part);
            have = 0;
        }
        var request = HttpRequest.newBuilder(URI.create(HUB + item.from));
        if (have > 0) {
            request.header("Range", "bytes=" + have + "-");
        }
        var response = http.send(request.build(), BodyHandlers.ofInputStream());
        try (var in = response.body()) {
            if (response.statusCode() != 200 && response.statusCode() != 206) {
                throw new IOException(HUB + item.from + " answered " + response.statusCode());
            }
            have = response.statusCode() == 206 ? have : 0;
            try (var out = Files.newOutputStream(part, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    have > 0 ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING)) {
                byte[] piece = new byte[1 << 18];
                for (int n; (n = in.read(piece)) >= 0;) {
                    out.write(piece, 0, n);
                    have += n;
                    progress.accept(have);
                }
            }
        }
        if (!sha256(part).equals(item.sha256)) {
            Files.delete(part);
            throw new IOException("The download of " + item.name + " is damaged. Start again to repeat it");
        }
        Files.move(part, to, StandardCopyOption.REPLACE_EXISTING);
    }

    private static String sha256(Path file) throws IOException {
        try (var in = Files.newInputStream(file)) {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] piece = new byte[1 << 18];
            for (int n; (n = in.read(piece)) >= 0;) {
                digest.update(piece, 0, n);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every JDK has it
        }
    }
}
