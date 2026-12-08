package data.kaysaar.aotd.tot.scripts.commoditydata;

import data.kaysaar.aotd.tot.compat.SchedulerBridge;
import com.fs.starfarer.api.combat.MutableStatWithTempMods;
import java.util.function.BooleanSupplier;

public final class AoTDAvailableStat extends MutableStatWithTempMods implements BooleanSupplier {
  public boolean work;
  public boolean clearDuringDelivery;
  public int queries;
  public int advances;
  public float days;

  public AoTDAvailableStat() { super(0f); }

  @Override
  public boolean getAsBoolean() {
    queries++;
    return work;
  }

  public void setWork(boolean active) {
    work = active;
    SchedulerBridge.setCommodityTemporalWorkActive(this, active);
  }

  @Override
  public void advance(float amount) {
    advances++;
    days += amount;
    if (clearDuringDelivery) setWork(false);
    super.advance(amount);
  }
}
