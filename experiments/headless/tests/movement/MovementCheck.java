import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.fleet.SmoothMovementModule;
import org.lwjgl.util.vector.Vector2f;

/** Reproduce the moving Lasher checkpoint. Only movement is exercised, without the loader or plugins. */
public final class MovementCheck {
  private static final float DT = 1f / 60;

  private static CampaignFleet fleet() throws Exception {
    return CampaignFleet.class.getConstructor(SmoothMovementModule.class, Vector2f.class)
        .newInstance(new SmoothMovementModule(20, 20), new Vector2f(8000, 0));
  }

  private static void expect(float x, int bits) {
    if (Float.floatToRawIntBits(x) != bits)
      throw new AssertionError("Expected " + Float.intBitsToFloat(bits) + ", got " + x);
  }

  public static void main(String[] args) throws Exception {
    var control = fleet();
    var resumed = fleet();
    var step = CampaignFleet.class.getMethod("step", float.class);
    var motion = resumed.getMovementModule();
    for (int tick = 1; tick <= 240; tick++) {
      step.invoke(control, DT);
      step.invoke(resumed, DT);
      if (!control.getLocation().equals(resumed.getLocation()) || !control.getVelocity().equals(resumed.getVelocity())
          || !motion.getLocation().equals(control.getMovementModule().getLocation())
          || !motion.getVelocity().equals(control.getMovementModule().getVelocity()))
        throw new AssertionError("Movement changed at tick " + tick);
      var position = motion.getLocation();
      var velocity = motion.getVelocity();
      expect(resumed.getLocation().x, Float.floatToRawIntBits(position.x + velocity.x * DT));
      if (tick == 120) {
        expect(resumed.getLocation().x, 0x41f4000b);
        expect(position.x, 0x41f15560);
        expect(velocity.x, Float.floatToRawIntBits(20f));
        // CampaignGameManager unpauses the loaded sector and calls advance(0).
        step.invoke(resumed, 0f);
        expect(resumed.getLocation().x, 0x41f15560);
        expect(position.x, 0x41f15560);
        expect(velocity.x, Float.floatToRawIntBits(20f));
      }
      if (tick == 121) expect(resumed.getLocation().x, 0x41f6aab6);
    }
    System.out.println("PASS RC10 movement at tick 120, load step(0), and ticks 121..240");
  }
}
