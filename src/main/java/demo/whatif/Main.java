package demo.whatif;

import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.annotations.QuarkusMain;

@QuarkusMain
public class Main {

    public static void main(String[] args) {
        prepareGpu();
        Quarkus.run(args);
    }

    /** What TornadoVM has to know before its first use. */
    static void prepareGpu() {
        if (System.getProperty("tornado.device.memory") == null) {
            System.setProperty("tornado.device.memory", System.getenv().getOrDefault("GPU_MEMORY", "20GB"));
        }
        if (System.getProperty("tornado.tc.divergence") == null) {
            System.setProperty("tornado.tc.divergence", "off"); // or the kernels of the language model fill the terminal with warnings
        }
        // with the drivers for CUDA and Metal side by side, TornadoVM would ask for CUDA, also on a Mac
        if (System.getProperty("os.name").startsWith("Mac") && System.getProperty("tornado.metal.priority") == null) {
            System.setProperty("tornado.metal.priority", "100");
        }
    }
}
