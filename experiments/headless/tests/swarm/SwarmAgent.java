import java.lang.instrument.Instrumentation;

public final class SwarmAgent {
  public static void premain(String mode, Instrumentation inst) {
    SimulationRandom.register(inst);
  }
}
