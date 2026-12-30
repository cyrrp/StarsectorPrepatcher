package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import java.lang.classfile.*;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.List;

/** In the installed Europa Federation pack, addMarketplace uses the primary entity's ID. */
public final class CampaignEuropa {
  private CampaignEuropa() {}

  public static final String TARGET = "author/modname/EFModPlugin";
  private static final String API = "com/fs/starfarer/api/campaign/";
  private static final String ID = "EUS1";
  private static volatile ClassLoader installed;

  private static boolean call(Instruction op, String type, String name, String descriptor) {
    return op instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEINTERFACE
        && i.owner().asInternalName().equals(API + type) && i.name().equalsString(name)
        && i.type().equalsString(descriptor);
  }

  private static MethodModel lookup(ClassModel model, String expected) {
    if (!model.thisClass().asInternalName().equals(TARGET)) throw new IllegalStateException("Wrong EF class");
    var method = model.methods().stream()
        .filter(m -> m.methodName().equalsString("onGameLoad") && m.methodType().equalsString("(Z)V")).findFirst()
        .orElseThrow();
    var code = method.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
        .map(Instruction.class::cast).toList();
    int keys = 0;
    for (int n = 0; n < code.size(); n++) {
      if (!(code.get(n) instanceof ConstantInstruction k) || !expected.equals(k.constantValue())) continue;
      if (n == 0 || n + 2 >= code.size()
          || !call(code.get(n - 1), "SectorAPI", "getEconomy", "()L" + API + "econ/EconomyAPI;")
          || !call(code.get(n + 1), "econ/EconomyAPI", "getMarket", "(Ljava/lang/String;)L" + API + "econ/MarketAPI;")
          || code.get(n + 2).opcode() != Opcode.IFNONNULL)
        throw new IllegalStateException("Unexpected EF station lookup");
      keys++;
    }
    if (keys != 1) throw new IllegalStateException("Expected one EF station lookup, got " + keys);
    return method;
  }

  public static byte[] apply(ClassLoader loader, byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    var method = lookup(model, "shard_station");
    byte[] output = cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> m == method, (b, e) -> {
      if (e instanceof ConstantInstruction k && "shard_station".equals(k.constantValue())) b.ldc(ID);
      else b.with(e);
    }));
    lookup(cf.parse(output), ID);
    installed = loader;
    return output;
  }

  public static void require(List<?> plugins) {
    if (installed == null || plugins.stream()
        .filter(
            p -> p.getClass().getName().equals(TARGET.replace('/', '.')) && p.getClass().getClassLoader() == installed)
        .count() != 1)
      throw new IllegalStateException("Missing Europa Federation station lookup");
  }

  // Another mod owns a second Europa. Identify each EF system by its own named bodies.
  private static StarSystemAPI system(SectorAPI sector, String name, String marker) {
    var systems = sector.getStarSystems().stream()
        .filter(
            s -> name.equals(s.getBaseName()) && s.getAllEntities().stream().anyMatch(e -> marker.equals(e.getId())))
        .toList();
    if (systems.size() != 1 || systems.getFirst().getStar() == null)
      throw new IllegalStateException("Expected one EF " + name + " with " + marker + ", got " + systems.size());
    return systems.getFirst();
  }

  private static void market(SectorAPI sector, StarSystemAPI system, String id, String name, String faction, int size) {
    var bodies = system.getAllEntities().stream().filter(e -> id.equals(e.getId())).toList();
    var market = sector.getEconomy().getMarket(id);
    if (bodies.size() != 1 || market == null || !id.equals(market.getId()) || !name.equals(market.getName())
        || !faction.equals(market.getFactionId()) || market.getSize() != size
        || market.getPrimaryEntity() != bodies.getFirst() || bodies.getFirst().getContainingLocation() != system
        || bodies.getFirst().getMarket() != market)
      throw new IllegalStateException("Unexpected EF entity or market " + id + " in " + system.getBaseName());
  }

  public static void verify(SectorAPI sector, String phase) {
    var europa = system(sector, "Europa", "Aurelion");
    var carthage = system(sector, "Carthage", "Epona");
    market(sector, europa, "Aurelion", "Aurelion", "EF", 5);
    market(sector, europa, "Lyra", "Lyra", "EF", 2);
    market(sector, europa, ID, "Europa Station", "EF", 3);
    market(sector, carthage, "Epona", "Epona", "EF", 4);
    market(sector, carthage, "freehold_station", "Freehold Station", "FH", 3);
    System.out.printf("[Campaign] EF verified phase=%s Europa=Aurelion,Lyra,EUS1 Carthage=Epona,freehold_station%n",
        phase);
  }
}
