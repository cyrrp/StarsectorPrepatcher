package bench;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/** Render the JFR sampling data after the game exits, outside the measured JVM. */
public final class Profile {
  private static final String CAM = "com.fs.starfarer.campaign.";

  // Exactly one bucket per main-thread sample. Inclusive rows below still overlap.
  private static String phase(Set<String> stack) {
    if (stack.contains(CAM + "CampaignState.render")) return "render";
    if (!stack.contains(CAM + "CampaignState.advance")) return "other";
    if (stack.contains(CAM + "Hyperspace.advanceEvenIfPaused")) return "hyper_even_if_paused";
    if (stack.contains(CAM + "Hyperspace.advance")) {
      if (stack.contains(CAM + "JumpPoint.advance") || stack.contains(CAM + "NascentGravityWell.advance"))
        return "hyper_jump_well";
      if (stack.contains(CAM + "StarSystem$UpdateFromSystemLocationOrbit.advance")) return "hyper_orbit";
      if (stack.contains(CAM + "SensorContactIndicatorManager.advance")) return "hyper_other_contacts";
      return "hyper_other";
    }
    if (stack.contains(CAM + "comms.v2.IntelManager.findNearestCommRelayToReceive")) return "relay";
    if (stack.contains(CAM + "F.o00000")) return "tooltip";
    // StarSystem inherits the paused pass. Hyperspace overrides it and was counted above.
    if (stack.contains(CAM + "StarSystem.advance") || stack.contains(CAM + "StarSystem.advanceEvenIfPaused")
        || stack.contains(CAM + "BaseLocation.advanceEvenIfPaused") && stack.contains(CAM + "CampaignEngine.advance"))
      return "systems";
    return "simulation_other";
  }

  public static void main(String[] args) throws Exception {
    var dir = Path.of(args[0]);
    var threadName = Files.readString(dir.resolve("scene.txt")).split(" thread=")[1];
    Map<String, Long> counts = new HashMap<>();
    long pauses = 0;
    RecordedEvent earliest = null;
    try (var file = new RecordingFile(dir.resolve("profile.jfr"))) {
      while (file.hasMoreEvents()) {
        var event = file.readEvent();
        var name = event.getEventType().getName();
        if (name.equals("jdk.GCPhasePause")) pauses += event.getDuration().toNanos();
        boolean allocation = name.equals("jdk.ObjectAllocationSample");
        if (!allocation && !name.equals("jdk.ExecutionSample") && !name.equals("jdk.NativeMethodSample")) continue;
        var thread = allocation ? event.getThread() : event.getThread("sampledThread");
        if (thread == null || !threadName.equals(thread.getJavaName())) continue;
        // JFR buffers can reach disk out of order. Hold back the chronologically first
        // weight (includes pre-recording allocations on JDK 17), not the first record read.
        if (allocation && (earliest == null || event.getStartTime().isBefore(earliest.getStartTime()))) {
          var previous = earliest;
          earliest = event;
          if (previous == null) continue;
          event = previous;
        }
        if (event.getStackTrace() == null) continue;
        long amount = allocation ? event.getLong("weight") : 1;
        String metric = allocation ? "estimated_bytes" : name.substring(4);
        counts.merge(metric + ",total,all", amount, Long::sum);
        var seen = new HashSet<String>();
        String leaf = null;
        boolean caller = false;
        for (var frame : event.getStackTrace().getFrames()) {
          var method = frame.getMethod();
          String label = method.getType().getName() + "." + method.getName();
          if (metric.equals("ExecutionSample") && label.startsWith("com.fs.starfarer.")) {
            String site = label + method.getDescriptor() + "@" + frame.getBytecodeIndex();
            if (seen.add(site)) counts.merge(metric + ",site," + site, amount, Long::sum);
          }
          if (leaf == null) {
            leaf = label;
            counts.merge(metric + ",self," + leaf, amount, Long::sum);
          } else if (!caller && !label.startsWith("java.") && !label.startsWith("jdk.")) {
            caller = true;
            counts.merge(metric + ",caller," + label + " -> " + leaf, amount, Long::sum);
          }
          if (seen.add(label)) counts.merge(metric + ",inclusive," + label, amount, Long::sum);
        }
        counts.merge(metric + ",phase," + phase(seen), amount, Long::sum);
      }
    }
    counts.put("gc_pause_ns,total,all", pauses);
    if (earliest != null) counts.put("excluded_allocation_weight,total,all", earliest.getLong("weight"));
    var report = args.length > 1 ? Path.of(args[1]) : dir.resolve("hotspots.csv");
    try (var out = Files.newBufferedWriter(report)) {
      out.write("metric,scope,method,value\n");
      for (var entry : counts.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed())
          .toList()) {
        out.write(entry.getKey() + "," + entry.getValue() + "\n");
      }
    }
  }
}
