package dev.deadbean.secrets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.deadbean.search.Hit;
import dev.deadbean.search.SearchService;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Workspace;

/** Recognizes credentials by their form. */
final class SecretScanner {
    /** @param kind what it probably is, such as {@code GitHub token} */
    record Secret(String kind, String value, String place) {
    }

    private static final int MOST = 10_000;
    private static final Map<String, Pattern> KINDS = new LinkedHashMap<>();

    static {
        KINDS.put("Private key", Pattern.compile("-----BEGIN (?:RSA |EC |DSA |OPENSSH |ENCRYPTED )?PRIVATE KEY-----"));
        KINDS.put("AWS access key", Pattern.compile("\\b(?:AKIA|ASIA)[0-9A-Z]{16}\\b"));
        KINDS.put("Google API key", Pattern.compile("\\bAIza[0-9A-Za-z_-]{35}"));
        KINDS.put("GitHub token", Pattern.compile("\\b(?:gh[pousr]_[A-Za-z0-9]{36,}|github_pat_[A-Za-z0-9_]{60,})"));
        KINDS.put("GitLab token", Pattern.compile("\\bglpat-[A-Za-z0-9_-]{20,}"));
        KINDS.put("Slack token", Pattern.compile("\\bxox[abeprs]-[A-Za-z0-9-]{10,}"));
        KINDS.put("Webhook", Pattern.compile("https://(?:hooks\\.slack\\.com/services|(?:\\w+\\.)?discord(?:app)?\\.com/api/webhooks)/[\\w/-]{10,}"));
        KINDS.put("Telegram bot token", Pattern.compile("\\b\\d{8,10}:AA[A-Za-z0-9_-]{33}\\b"));
        KINDS.put("Stripe key", Pattern.compile("\\b[rs]k_live_[0-9A-Za-z]{20,}"));
        KINDS.put("SendGrid key", Pattern.compile("\\bSG\\.[A-Za-z0-9_-]{16,}\\.[A-Za-z0-9_-]{16,}"));
        KINDS.put("npm token", Pattern.compile("\\bnpm_[A-Za-z0-9]{36}\\b"));
        KINDS.put("AI service key", Pattern.compile("\\bsk-(?:ant-|proj-)?[A-Za-z0-9_-]{32,}"));
        KINDS.put("JSON web token", Pattern.compile("\\beyJ[A-Za-z0-9_-]{10,}\\.eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}"));
        KINDS.put("Password in an address", Pattern.compile("\\b[a-zA-Z][a-zA-Z0-9+.-]*://[^\\s/:@\"'{}$%<>]+:[^\\s/:@\"'{}$%<>]+@[\\w.-]+"));
        KINDS.put("Database password", Pattern.compile("(?i)\\bjdbc:[^\\s\"']*[?&;]password=[^&;\\s\"'{}$]+"));
        KINDS.put("Authorization header", Pattern.compile("\\b(?:Basic [A-Za-z0-9+/]{12,}={0,2}|Bearer [A-Za-z0-9._~+/-]{20,}=*)"));
        KINDS.put("Password setting", Pattern.compile("(?im)^\\s*[\\w.-]*(?:password|passwd|secret|api[_.-]?key|access[_.-]?token)[\\w.-]*\\s*[=:]\\s*(?![\\s{$%<*])\\S{4,}"));
    }

    private SecretScanner() {
    }

    static List<Secret> scan(Workspace workspace, Work work) {
        Set<Secret> found = new LinkedHashSet<>();
        SearchService.strings(workspace, SecretScanner::mayMatch, SearchService.Scope.ALL, MOST, work).hits().forEach(hit -> collect(hit, found));
        SearchService.files(workspace, SecretScanner::mayMatch, true, MOST, work).hits().forEach(hit -> collect(hit, found));
        return new ArrayList<>(found);
    }

    private static boolean mayMatch(String text) {
        return KINDS.values().stream().anyMatch(pattern -> pattern.matcher(text).find());
    }

    private static void collect(Hit hit, Set<Secret> found) {
        KINDS.forEach((kind, pattern) -> {
            Matcher matcher = pattern.matcher(hit.text());
            while (matcher.find()) {
                found.add(new Secret(kind, matcher.group().strip(), hit.location() + (hit.member() == null && hit.line() > 0 ? ", line " + hit.line() : "")));
            }
        });
    }

    static String report(List<Secret> secrets, boolean reveal) {
        if (secrets.isEmpty()) {
            return "No credentials were found.\n";
        }
        Map<String, List<Secret>> byKind = new LinkedHashMap<>();
        KINDS.keySet().forEach(kind -> byKind.put(kind, new ArrayList<>()));
        secrets.forEach(secret -> byKind.get(secret.kind()).add(secret));
        StringBuilder text = new StringBuilder();
        text.append(secrets.size() == 1 ? "1 possible credential" : secrets.size() + " possible credentials").append(reveal ? "\n" : ", shortened\n");
        byKind.forEach((kind, group) -> {
            if (!group.isEmpty()) {
                text.append('\n').append(kind).append('\n');
                group.forEach(secret -> text.append("  ").append(reveal ? secret.value() : shorten(secret.value())).append("\n      in ").append(secret.place()).append('\n'));
            }
        });
        return text.toString();
    }

    /** Enough to recognize a value, but not to use it. */
    static String shorten(String value) {
        if (value.length() < 12) {
            return value.charAt(0) + "…";
        }
        int shown = Math.min(8, value.length() / 4);
        return value.substring(0, shown) + "…" + value.substring(value.length() - Math.min(4, shown));
    }
}
