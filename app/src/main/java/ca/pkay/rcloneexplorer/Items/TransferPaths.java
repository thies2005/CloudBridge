package ca.pkay.rcloneexplorer.Items;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/** Path checks for transfers. Keep the original spelling for the rclone operands. */
public final class TransferPaths {
    private TransferPaths() {}

    // Be conservative for case-insensitive backends. A trailing slash keeps "a" distinct from "ab".
    private static String key(String path) {
        if (path.startsWith("//") && path.indexOf('/', 2) < 0) return "/";
        ArrayDeque<String> parts = new ArrayDeque<>();
        for (String part : path.split("/")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) {
                if (!parts.isEmpty()) parts.removeLast();
            } else {
                parts.addLast(part.toLowerCase(Locale.ROOT));
            }
        }
        StringBuilder result = new StringBuilder("/");
        for (String part : parts) result.append(part).append('/');
        return result.toString();
    }

    public static boolean overlaps(String first, String second) {
        String a = key(first);
        String b = key(second);
        return a.startsWith(b) || b.startsWith(a);
    }

    public static String destination(String remote, String folder, String name) {
        if (folder.equals("//" + remote) || folder.isEmpty()) return name;
        return folder.endsWith("/") ? folder + name : folder + "/" + name;
    }

    /** The explorer represents either top level with a sentinel, while SFTP distinguishes roots. */
    public static String folderPath(String remote, String folder, boolean startAtRoot) {
        if (!startAtRoot) return folder;
        if (folder.equals("//" + remote)) return "/";
        return folder.startsWith("/") ? folder : "/" + folder;
    }

    public static String refreshPath(String remote, String path, boolean sftp) {
        if (path.isEmpty() || path.equals("/") || path.equals("//" + remote)) return "//" + remote;
        return sftp ? path : path.replaceFirst("^/+", "");
    }

    public static boolean validItem(String path, String name) {
        if (name.isEmpty() || name.equals(".") || name.equals("..") || name.contains("/")
                || name.contains("\\") || name.indexOf('\0') >= 0) return false;
        if (!path.substring(path.lastIndexOf('/') + 1).equals(name)) return false;
        for (String part : path.split("/")) {
            if (part.equals(".") || part.equals("..")) return false;
        }
        return true;
    }

    private static final class Endpoint {
        final String key;
        final String cryptOwner;
        final int cryptDepth;
        final List<Endpoint> backing;

        Endpoint(String key, String cryptOwner, int cryptDepth, List<Endpoint> backing) {
            this.key = key;
            this.cryptOwner = cryptOwner;
            this.cryptDepth = cryptDepth;
            this.backing = backing;
        }

        boolean isPlain() {
            return cryptOwner == null;
        }
    }

    private static boolean endpointsOverlap(Endpoint a, Endpoint b) {
        if (a.isPlain() && b.isPlain()) {
            return a.key.startsWith(b.key) || b.key.startsWith(a.key);
        }
        if (a.cryptOwner != null && a.cryptOwner.equals(b.cryptOwner)) {
            return a.key.startsWith(b.key) || b.key.startsWith(a.key);
        }
        if (a.cryptDepth >= b.cryptDepth && !a.isPlain()) {
            for (Endpoint under : a.backing) {
                if (endpointsOverlap(under, b)) return true;
            }
            return false;
        }
        for (Endpoint under : b.backing) {
            if (endpointsOverlap(a, under)) return true;
        }
        return false;
    }

    private static void collectPlainBackingKeys(Endpoint endpoint, List<String> out) {
        if (endpoint.isPlain()) {
            out.add(endpoint.key);
            return;
        }
        for (Endpoint under : endpoint.backing) {
            collectPlainBackingKeys(under, out);
        }
    }

    private static String joinTarget(String target, String path) {
        if (path.isEmpty()) return target;
        if (target.endsWith(":") || target.endsWith("/") || path.startsWith("/")) {
            return target + path;
        }
        return target + "/" + path;
    }

    private static List<String> splitUpstreams(String raw) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    current.append(c);
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (Character.isWhitespace(c)) {
                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(c);
            }
        }
        if (quote != 0) return null;
        if (current.length() > 0) tokens.add(current.toString());
        return tokens;
    }

    private static String stripQuotes(String value) {
        String s = value.trim();
        if (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\""))
                || (s.startsWith("'") && s.endsWith("'")))) {
            return s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    // Two local remotes share the same device storage. Wrapper backends (alias, cache,
    // hasher, chunker, compress, crypt, union, combine) can point to that storage or to
    // another configured remote. Resolve these before comparing paths because rclone may
    // remove a matching source even when both names refer to the very same file.
    private static List<Endpoint> resolve(JSONObject config, String operand) {
        if (operand == null || operand.isEmpty()) return null;
        // An imported path must never escape a local remote's prefix or an alias.
        String pathPart = operand.startsWith("/") ? operand : operand.substring(operand.indexOf(':') + 1);
        if (pathPart.indexOf('\0') >= 0) return null;
        for (String part : pathPart.split("/")) {
            if (part.equals("..") || part.equals(".")) return null;
        }
        return resolve(config, operand, 0);
    }

    private static List<Endpoint> resolve(JSONObject config, String operand, int depth) {
        if (depth > 8 || operand == null || operand.isEmpty()) return null;
        if (operand.startsWith("/")) {
            try {
                String canonical = new File(operand).getCanonicalPath();
                return Collections.singletonList(new Endpoint(":" + key(canonical), null, 0, Collections.emptyList()));
            } catch (IOException e) {
                return null;
            }
        }
        int colon = operand.indexOf(':');
        if (colon < 1 || config == null) return null;
        String name = operand.substring(0, colon);
        String path = operand.substring(colon + 1);
        JSONObject remote = config.optJSONObject(name);
        if (remote == null) return null;
        switch (remote.optString("type")) {
            case "local":
                if (!path.startsWith("/")) return null;
                return resolve(config, path, depth + 1);
            case "alias":
            case "cache":
            case "hasher":
            case "chunker":
            case "compress": {
                String target = remote.optString("remote").trim();
                if (target.isEmpty()) return null;
                return resolve(config, joinTarget(target, path), depth + 1);
            }
            case "crypt": {
                // Filenames inside a crypt remote are encrypted: distinct paths within the
                // same crypt remote stay separate, while any transfer crossing into or out
                // of its backing subtree overlaps.
                String target = remote.optString("remote").trim();
                if (target.isEmpty()) return null;
                List<Endpoint> backing = resolve(config, target, depth + 1);
                if (backing == null || backing.isEmpty()) return null;
                int maxChildDepth = 0;
                for (Endpoint under : backing) {
                    if (under.cryptDepth > maxChildDepth) maxChildDepth = under.cryptDepth;
                }
                return Collections.singletonList(
                        new Endpoint(name + ":" + key(path), name, maxChildDepth + 1, backing));
            }
            case "union": {
                List<String> entries = splitUpstreams(remote.optString("upstreams").trim());
                if (entries == null || entries.isEmpty()) return null;
                List<Endpoint> resolved = new ArrayList<>();
                for (String rawEntry : entries) {
                    String target = stripQuotes(rawEntry.replaceFirst(":(?:ro|nc)(?:,(?:ro|nc))*$", ""));
                    if (target.isEmpty()) return null;
                    List<Endpoint> part = resolve(config, joinTarget(target, path), depth + 1);
                    if (part == null || part.isEmpty()) return null;
                    resolved.addAll(part);
                }
                return resolved;
            }
            case "combine": {
                List<String> entries = splitUpstreams(remote.optString("upstreams").trim());
                if (entries == null || entries.isEmpty()) return null;
                String trimmedPath = path.replaceFirst("^/+", "");
                boolean atRoot = trimmedPath.isEmpty();
                int slash = trimmedPath.indexOf('/');
                String head = slash < 0 ? trimmedPath : trimmedPath.substring(0, slash);
                String rest = slash < 0 ? "" : trimmedPath.substring(slash + 1);
                List<Endpoint> resolved = new ArrayList<>();
                for (String rawEntry : entries) {
                    int eq = rawEntry.indexOf('=');
                    if (eq <= 0) return null;
                    String mount = rawEntry.substring(0, eq).trim();
                    String target = stripQuotes(rawEntry.substring(eq + 1));
                    if (mount.isEmpty() || target.isEmpty()) return null;
                    if (atRoot) {
                        List<Endpoint> part = resolve(config, target, depth + 1);
                        if (part == null || part.isEmpty()) return null;
                        resolved.addAll(part);
                    } else if (mount.equalsIgnoreCase(head)) {
                        List<Endpoint> part = resolve(config, joinTarget(target, rest), depth + 1);
                        if (part == null || part.isEmpty()) return null;
                        resolved.addAll(part);
                    }
                }
                if (!resolved.isEmpty()) return resolved;
                return Collections.singletonList(new Endpoint(name + ":" + key(path), null, 0, Collections.emptyList()));
            }
            default:
                return Collections.singletonList(new Endpoint(name + ":" + key(path), null, 0, Collections.emptyList()));
        }
    }

    /** Reject duplicate targets, parent/child selections and writes into any selected source. */
    public static final class Selection {
        private final TreeSet<String> plainPaths = new TreeSet<>();
        private final List<Endpoint> cryptEndpoints = new ArrayList<>();

        private final JSONObject config;

        public Selection(JSONObject config) {
            this.config = config;
        }

        private boolean overlapsPlainTree(String key) {
            String before = plainPaths.floor(key);
            String after = plainPaths.ceiling(key);
            return (before != null && key.startsWith(before))
                    || (after != null && after.startsWith(key));
        }

        public boolean add(String operand) {
            List<Endpoint> entries = resolve(config, operand);
            if (entries == null || entries.isEmpty()) return false;
            // Validate every resolved endpoint against prior operands before mutating state.
            for (Endpoint entry : entries) {
                if (entry.isPlain()) {
                    if (overlapsPlainTree(entry.key)) return false;
                    for (Endpoint existing : cryptEndpoints) {
                        if (endpointsOverlap(entry, existing)) return false;
                    }
                } else {
                    for (Endpoint existing : cryptEndpoints) {
                        if (endpointsOverlap(entry, existing)) return false;
                    }
                    List<String> backingKeys = new ArrayList<>();
                    collectPlainBackingKeys(entry, backingKeys);
                    for (String backingKey : backingKeys) {
                        if (overlapsPlainTree(backingKey)) return false;
                    }
                }
            }
            for (Endpoint entry : entries) {
                if (entry.isPlain()) {
                    plainPaths.add(entry.key);
                } else {
                    cryptEndpoints.add(entry);
                }
            }
            return true;
        }
    }
}
