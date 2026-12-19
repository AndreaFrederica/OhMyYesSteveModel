package cc.sirrus.ysmlib.cpm.java;

import java.util.*;

/** Prefer authored paths and stems over shorthand. Ambiguous aliases never pick a random file. */
final class CpmTextures {
    private final Set<String> paths = new HashSet<>();
    private final Map<String,String> stems = new HashMap<>();
    private final Map<String,String> aliases = new HashMap<>();

    CpmTextures(Set<String> files) {
        for (String path : files) {
            int dot = path.lastIndexOf('.');
            if (dot <= 0 || !Set.of("png", "jpg", "jpeg", "bmp").contains(path.substring(dot+1).toLowerCase(Locale.ROOT))) continue;
            paths.add(path);
            String stem = path.substring(0, dot);
            stems.merge(stem, path, CpmTextures::unique);
            int slash = stem.lastIndexOf('/')+1;
            String leaf = stem.substring(slash);
            for (String key : List.of(path, stem, path.substring(slash), leaf, leaf.substring(leaf.lastIndexOf('.')+1)))
                aliases.merge(key.toLowerCase(Locale.ROOT), path, CpmTextures::unique);
        }
    }

    private static String unique(String a, String b) { return a.equals(b) ? a : ""; }
    boolean ambiguousStem() { return stems.containsValue(""); }

    String resolve(String symbol) {
        if (symbol.isBlank()) {
            if (paths.size() == 1) return paths.iterator().next();
            return stems.getOrDefault("texture", "");
        }
        if (paths.contains(symbol)) return symbol;
        if (stems.containsKey(symbol)) return stems.get(symbol);
        String key = symbol.toLowerCase(Locale.ROOT);
        if (key.startsWith("tex.") && !aliases.containsKey(key)) key = key.substring(4);
        return aliases.getOrDefault(key, "");
    }
}
