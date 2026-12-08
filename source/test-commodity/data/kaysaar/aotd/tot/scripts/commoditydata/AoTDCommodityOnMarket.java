package data.kaysaar.aotd.tot.scripts.commoditydata;

import com.fs.starfarer.api.combat.MutableStatWithTempMods;
import com.fs.starfarer.campaign.econ.CommodityOnMarket;
import com.fs.starfarer.campaign.econ.Market;

public final class AoTDCommodityOnMarket extends CommodityOnMarket {
  public static final class Data {
    public final MutableStatWithTempMods excess = new MutableStatWithTempMods(0f);
    public final MutableStatWithTempMods deficit = new MutableStatWithTempMods(0f);
  }

  public Data data;

  public AoTDCommodityOnMarket(Market market, String id) { super(market, id); }

  public Data getExcDefData() { return data; }

  @Override
  public void reapplyEventMod() {}
}
