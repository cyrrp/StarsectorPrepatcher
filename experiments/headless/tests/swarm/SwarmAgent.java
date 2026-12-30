import java.lang.instrument.Instrumentation;

public final class SwarmAgent {
  public static void premain(String mode, Instrumentation inst) {
    if (mode.equals("compat")) SwarmCompatibility.register(inst);
    SimulationRandom.register(inst);
  }
}
