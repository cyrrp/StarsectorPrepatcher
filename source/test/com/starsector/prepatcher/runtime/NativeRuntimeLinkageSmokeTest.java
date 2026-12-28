package com.starsector.prepatcher.runtime;

import java.lang.reflect.*;
import java.lang.invoke.MethodHandle;
import java.util.*;
import java.util.jar.*;

/** Resolves the real injected payload in the native game loader, without starting a GUI. */
public final class NativeRuntimeLinkageSmokeTest {
    public static void main(String[] args) throws Exception {
        if (args[1].equals("--missing-sensor") && args[2].equals("standalone")) {
            if (!"runtime-unavailable".equals(System.getProperty("starsector.prepatcher.status"))
                    || System.getProperty("starsector.prepatcher.bindingCache") != null)
                throw new AssertionError("standalone launch attempted to use game bindings");
            return;
        }
        if (System.getProperty("starsector.prepatcher.gameNamespace") == null) throw new AssertionError("namespace not detected");
        ClassLoader loader=ClassLoader.getSystemClassLoader();
        int count=0;
        try(JarFile jar=new JarFile(args[0])) {
            for(JarEntry entry:Collections.list(jar.entries())) {
                String n=entry.getName();
                if(!n.startsWith("com/fs/starfarer/api/StarsectorPrepatcher") || !n.endsWith(".class")) continue;
                Class<?> type=Class.forName(n.substring(0,n.length()-6).replace('/','.'),false,loader);
                type.getDeclaredMethods(); type.getDeclaredFields(); type.getDeclaredConstructors(); count++;
            }
        }
        Class<?> hooks=Class.forName("com.fs.starfarer.api.StarsectorPrepatcherPresentationHooks",false,loader);
        Class<?> bridge=Class.forName("com.fs.starfarer.api.StarsectorPrepatcherPresentationHooks$SelectionIndicatorBridge",true,loader);
        Field advance=bridge.getDeclaredField("ADVANCE"); advance.setAccessible(true);
        if(!(advance.get(null) instanceof MethodHandle)) throw new AssertionError("selection indicator MethodHandle unresolved");
        if(count!=166) throw new AssertionError("payload inventory changed: "+count);
        if (args[1].equals("--missing-sensor")) {
            verifyMissingSensor(loader, hooks, args[2]);
            return;
        }
        Method sensor=Arrays.stream(hooks.getDeclaredMethods()).filter(m -> m.getName().equals("advanceSensorRangeIndicator")).findFirst().orElseThrow();
        Class<?> nativeSensor=sensor.getParameterTypes()[0];
        Class<?> fleet=Class.forName("com.fs.starfarer.campaign.fleet.CampaignFleet",false,loader);
        if(nativeSensor!=fleet.getDeclaredMethod("getSensorRangeIndicator").getReturnType())
            throw new AssertionError("sensor payload descriptor differs from the actual native fleet getter");
        // Compare runtime specialization with the independently prepared build view.
        List<String> rows = java.nio.file.Files.readAllLines(java.nio.file.Path.of(args[2]));
        String iconName = nativeClass(rows, "com/fs/starfarer/coreui/oOOO/B");
        String sensorOwner = "com/fs/starfarer/campaign/E";
        if (!nativeSensor.getName().equals(nativeClass(rows, sensorOwner).replace('/', '.')))
            throw new AssertionError("incorrect native sensor owner");
        String sensorAdvance = "\u00d200000";
        String prefix = "M\t" + sensorOwner + "\t" + sensorAdvance + "\t(F)V\t";
        List<String> members = rows.stream().filter(r -> r.startsWith(prefix)).toList();
        if (members.size() > 1) throw new AssertionError("ambiguous sensor member");
        if (!members.isEmpty()) sensorAdvance = members.get(0).substring(prefix.length());
        verifyIconAccess(Class.forName(iconName.replace('/', '.'), false, loader));
        nativeSensor.getDeclaredMethod(sensorAdvance,float.class);
        int nativeTargets=0;
        for(String target:java.nio.file.Files.readAllLines(java.nio.file.Path.of(args[1]))) {
            Class<?> type=Class.forName(target,false,loader);
            type.getDeclaredMethods();type.getDeclaredFields();type.getDeclaredConstructors();
            nativeTargets++;
        }
        if(nativeTargets!=85) throw new AssertionError("native target inventory changed: "+nativeTargets);
        for (String site : List.of("loading.LoadingUtils.startupJsonDocuments",
                "loading.ResourceLoaderState.startupScope", "loading.SpecStore.factionTagIndex",
                "campaign.rules.Rules.ruleIdIndex", "graphics.TextureLoader.graphicsLibPerSpriteNormalCache")) {
            String base = site.startsWith("graphics.") ? "com.fs." : "com.fs.starfarer.";
            String status = System.getProperty("starsector.prepatcher.patchStatus." + base + site);
            if (!"APPLIED".equals(status)) throw new AssertionError("native startup status " + site + " = " + status);
        }
        for (String site : List.of("StarSystem$UpdateFromSystemLocationOrbit.orbitProjectionCache",
                "StarSystem$UpdateFromSystemLocationOrbit.distantOrbitCadence",
                "BaseCampaignEntity.distantIdleContacts", "BaseLocation.distantPointUpdates",
                "BaseLocation.distantPointSleep", "fleet.ContrailEngineV2.contrailVectorReuse",
                "comms.v2.IntelManager.commRelaySystemIndex",
                "SensorContactIndicatorManager.staticSensorContacts", "F.tooltipDistanceCull")) {
            String status = System.getProperty("starsector.prepatcher.patchStatus.com.fs.starfarer.campaign." + site);
            if (!"APPLIED".equals(status)) throw new AssertionError("native status " + site + " = " + status);
        }
        System.out.println("OK native runtime linkage payload="+count+" nativeTargets="+nativeTargets+" sensor-native-descriptor/member selection-reflection-bridge icon-access");
    }

    private static void verifyMissingSensor(ClassLoader loader, Class<?> hooks, String cache) throws Exception {
        String prefix = "starsector.prepatcher.";
        if (!"transformer-installed".equals(System.getProperty(prefix + "status"))
                || !cache.equals(System.getProperty(prefix + "bindingCache"))
                || !"NO_MATCH".equals(System.getProperty(prefix + "binding.sensor.advance"))
                || System.getProperty(prefix + "binding.selection.advance") != null)
            throw new AssertionError("unexpected partial discovery state");
        if (Arrays.stream(hooks.getDeclaredMethods()).anyMatch(m -> m.getName().equals("advanceSensorRangeIndicator")))
            throw new AssertionError("unresolved sensor signature retained");
        hooks.getDeclaredMethod("advanceSelectionIndicator", Object.class, float.class);
        for (String name : List.of("BaseCampaignEntity", "CampaignState", "SensorContactIndicatorManager", "fleet.CampaignFleet")) {
            String type = "com.fs.starfarer.campaign." + name;
            Class.forName(type, false, loader);
            String status = System.getProperty(prefix + "patchStatus." + type + ".fastForwardPresentation");
            if (System.getProperty(prefix + "pipelineFailure." + type) != null || !"APPLIED".equals(status))
                throw new AssertionError(type + " partial presentation status " + status);
        }
    }

    private static String nativeClass(List<String> rows, String logical) {
        String prefix = "C\t" + logical + "\t";
        return rows.stream().filter(row -> row.startsWith(prefix)).map(row -> row.substring(prefix.length()))
                .findFirst().orElse(logical);
    }

    private interface AmbiguousIcon {
        com.fs.starfarer.api.campaign.SectorEntityToken first();
        com.fs.starfarer.api.campaign.SectorEntityToken second();
    }

    private static class BaseIcon {
        com.fs.starfarer.api.campaign.SectorEntityToken token() { return null; }
    }

    private static final class InheritedIcon extends BaseIcon {}

    private static void verifyIconAccess(Class<?> icon) throws Exception {
        Class<?> access = Class.forName("com.fs.starfarer.api.StarsectorPrepatcherIntelRuntime$IconAccess");
        Field methods = access.getDeclaredField("TOKEN_METHODS");
        methods.setAccessible(true);
        ClassValue<?> cache = (ClassValue<?>) methods.get(null);
        Method token = (Method) cache.get(icon);
        if (token.getDeclaringClass() != icon || token.getParameterCount() != 0
                || token.getReturnType() != com.fs.starfarer.api.campaign.SectorEntityToken.class)
            throw new AssertionError("map icon token accessor unresolved");
        Method inherited = (Method) cache.get(InheritedIcon.class);
        if (inherited.getDeclaringClass() != BaseIcon.class || !"token".equals(inherited.getName()))
            throw new AssertionError("inherited map icon token accessor unresolved");
        for (Class<?> invalid : List.of(Object.class, AmbiguousIcon.class)) {
            try {
                cache.get(invalid);
                throw new AssertionError("unexpected icon accessor for " + invalid.getName());
            } catch (IllegalStateException expected) {
                // Both missing and ambiguous token getters must reject the icon class.
            }
        }
    }
}
