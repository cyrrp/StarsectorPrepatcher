package com.starsector.prepatcher.namespace;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

/** Shared by the offline builder and the agent before it defines game-loader payloads. */
public final class GameNamespaceDetector {
    private static final String OWNER = "com/fs/starfarer/combat/CombatEngine";
    private static final String RESULT = "com/fs/starfarer/combat/B/D";
    private static final String MAP = "com/fs/starfarer/combat/A/super";
    public static final String PROBE = OWNER + ".class";
    public static final String IDENTITY = "windows-0.98.5a-RC9";
    public static final List<String> TABLES = List.of("linux-0.98.5a-RC9");

    private GameNamespaceDetector() {}

    @FunctionalInterface
    public interface TableSource {
        InputStream open(String id) throws IOException;
    }

    public static String detect(InputStream probe, TableSource tables) throws IOException {
        ClassNode node = new ClassNode();
        new ClassReader(probe).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (!OWNER.equals(node.name)) throw new IOException("Wrong namespace probe class: " + node.name);
        String results = returnType(node, "getResults");
        String map = returnType(node, "getCombatMap");
        String match = results.equals(RESULT) && map.equals(MAP) ? IDENTITY : null;
        for (String id : TABLES) {
            String resultType = null, mapType = null;
            InputStream stream = tables.open(id);
            if (stream == null) throw new IOException("Missing namespace table: " + id);
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String resultPrefix = "C\t" + RESULT + "\t", mapPrefix = "C\t" + MAP + "\t";
                for (String line; (line = reader.readLine()) != null;) {
                    if (line.startsWith(resultPrefix)) resultType = line.substring(resultPrefix.length());
                    if (line.startsWith(mapPrefix)) mapType = line.substring(mapPrefix.length());
                    if (resultType != null && mapType != null) break;
                }
            }
            if (resultType == null || mapType == null) throw new IOException("Missing probe type in " + id);
            if (results.equals(resultType) && map.equals(mapType)) {
                if (match != null) throw new IOException("Ambiguous namespace for " + results + ", " + map);
                match = id;
            }
        }
        if (match == null) throw new IOException("Unknown Starsector namespace for " + results + ", " + map);
        return match;
    }

    private static String returnType(ClassNode node, String name) throws IOException {
        List<String> getters = node.methods.stream()
                .filter(m -> m.name.equals(name) && m.desc.startsWith("()"))
                .map(m -> m.desc).toList();
        if (getters.size() != 1 || !getters.get(0).startsWith("()L"))
            throw new IOException("Unexpected CombatEngine." + name + " declarations: " + getters);
        return org.objectweb.asm.Type.getReturnType(getters.get(0)).getInternalName();
    }
}
