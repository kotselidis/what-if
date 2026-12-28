# What If? The Cookie Island

Eight million little monsters live on an island and play rock, paper, scissors for cookies. Everybody starts with one full jar. Soon a few sit on towers of cookies, and millions stare into empty jars, by luck alone. So change the house rules, in Java or in plain words, and watch both islands side by side: the same 8,388,608 monsters with the same luck, and only the rules differ.

![Two islands since day 40: as it was, and with big hoards feeding the hungry](media/split.jpg)

- **TornadoVM** plays all the games and draws the island on the GPU. Your rule is compiled for it while the island goes on.
- **Apache Iceberg** keeps every monster's jar from earlier days. The other island is a branch of the table, so you can go back to any saved day and split history there.
- **jitSQL** joins both branches monster by monster: who is hungry on one island but not on the other?
- **jitCast** looks 30 days ahead on both islands. It sees only the curve so far, and the page shows how well it did.
- **jitLLM** writes rules from plain words, and prints *The Daily Crumb*, the newspaper of each island.
- **Quarkus** brings it all to the browser.

| | |
|---|---|
| ![The island on day 11](media/begin.jpg) | ![The island on day 103](media/one.jpg) |
| Day 11: nearly every village is bright | Day 103: towers for the lucky, and dark land around them |

![All cookies go to the biggest hoards, and one monster has nearly everything](media/greedy.jpg)

What if the biggest hoards get everybody's cookies? One monster ends up with 7.7 million jars.

## Run it

With [JBang](https://www.jbang.dev), without cloning anything:

```bash
jbang whatif@kotselidis/what-if
```

Or from a clone:

```bash
git clone https://github.com/kotselidis/what-if && cd what-if
jbang whatif
```

When it is ready, the terminal says so: open http://localhost:8140. JBang fetches JDK 25 if you do not have it, and everything else comes from Maven Central and GitHub; there is no SDK to install. The first start also downloads the forecasting model, 88 MB, from Hugging Face into `~/.cache/what-if`.

To end it, close the page: a few seconds later the server stops too. Ctrl+C in the terminal works as well, and `KEEP=true` keeps the server running without a page.

Drag to look around, scroll to come closer, and pick a day on the chart to go back to it. History is kept in a temporary folder that can grow to a few gigabytes, and is removed when you stop the demo.

`PORT` changes the port, `STORE` the folder for the downloads, and `GPU_MEMORY` how much memory the GPU may use (20GB).

### What it needs

A Mac with Apple silicon. It has only been run on one Mac, through Metal. The CUDA driver for Linux and NVIDIA is included and not tested.

## Say it in plain words

This part is optional and needs a language model that you download yourself:

- **Recommended:** [Qwen4 35B-A3B, IQ4_XS](https://huggingface.co/unsloth/Qwen4-35B-A3B-GGUF/tree/main/UD-IQ4_XS), 32 GB in two files. Keep both in one folder and point to the first.
- **For smaller computers:** [Qwen3 4B, Q4_K_M](https://huggingface.co/unsloth/Qwen3-4B-GGUF/blob/main/Qwen3-4B-Q4_K_M.gguf), 2.5 GB. It is less clever.

Click "Use plain words" on the page and enter the path, or start with it:

```bash
MODEL=/path/to/the/model.gguf jbang whatif@kotselidis/what-if
```

Then try:

- Nobody may keep more than 10 jars
- Whoever has nothing gets a cookie
- Big hoards feed the hungry
- All cookies to the greediest
- Make everybody exactly equal

## The rules of the island

Twelve times a day, every monster meets another one. At stake is 18% of what the one with less has, and luck decides who gets it. Nobody is smarter or works harder. `give` says how many jars a monster gives away each day, and `get` who receives them. Economists know this as the "yard sale" model. It shows how luck adds up, and is not a forecast for real cookies.

## Work on it

```bash
./run.sh
```

It builds with Maven and runs the tests. JDK 25 must be on the `PATH` or in `JAVA_HOME`. The first time, it also builds jitCast and jitSQL, which are not on Maven Central, from their repositories.

The tests need a GPU. They check that history repeats itself exactly when the rules stay the same, that sharing loses no cookies, and that jitSQL counts the same monsters as a loop in Java.
