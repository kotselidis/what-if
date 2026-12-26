package demo.whatif;

import ai.beestream.jitcast.api.Forecast;
import ai.beestream.jitcast.api.ForecastEngine;
import ai.beestream.jitcast.api.TimeSeries;
import ai.beestream.jitcast.toto.tornado.TornadoTotoEngine;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/** Says how many of the cookies the luckiest will have. It sees only that one number for each day so far, and knows nothing about the rules. */
final class Oracle implements AutoCloseable {

    static final int DAYS = 30;
    private static final int SEEN = 128; // always as many days, or it would be compiled again for each other number
    static final int ENOUGH = 20; // days that it has to see first

    /** @param from the last day that was known @param low 10% of what may come is below @param high and 10% above @param millis what it took */
    record Ahead(int from, float[] low, float[] middle, float[] high, double millis) {
    }

    private final ForecastEngine engine;

    Oracle(Path model) throws Exception {
        engine = TornadoTotoEngine.load(model);
        ahead(new float[ENOUGH]); // the first time it is compiled
    }

    /** @param shares one for each day, the last one is now */
    Ahead ahead(float[] shares) {
        long begin = System.nanoTime();
        float[] seen = new float[SEEN];
        Arrays.fill(seen, Float.NaN); // for the days before the first
        int known = Math.min(SEEN, shares.length);
        System.arraycopy(shares, shares.length - known, seen, SEEN - known, known);
        var forecast = engine.forecast(List.of(TimeSeries.univariate(seen)), DAYS).getFirst();
        return new Ahead(shares.length - 1, line(forecast, 0.1f), line(forecast, 0.5f), line(forecast, 0.9f), (System.nanoTime() - begin) / 1e6);
    }

    private static float[] line(Forecast forecast, float level) {
        int best = 0;
        for (int q = 1; q < forecast.levels().length; q++) {
            if (Math.abs(forecast.levels()[q] - level) < Math.abs(forecast.levels()[best] - level)) {
                best = q;
            }
        }
        float[] line = forecast.values()[0][best].clone();
        for (int i = 0; i < line.length; i++) {
            line[i] = Math.clamp(line[i], 0f, 1f); // it does not know that this is a share
        }
        return line;
    }

    @Override
    public void close() {
        engine.close();
    }
}
