package com.verimail.server.service.impl;

import com.verimail.server.model.ExtractedCode;
import com.verimail.server.service.CodeExtractionService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Эвристическое извлечение кода подтверждения из письма.
 *
 * Правила: ключевые слова (код/code/verification/…),
 * цифровые и буквенно-цифровые коды, склейка «123 456» / «123-456», отбрасывание
 * телефонов, номеров карт, URL, e-mail и дат.
 */
@Service
public class HeuristicCodeExtractionService implements CodeExtractionService {

    private static final Pattern KEYWORD_RE = Pattern.compile(
            "(?<![\\p{L}\\p{N}])(?:код[а-яё]*|парол[а-яё]*|подтверждени[а-яё]*|code|passcode|password|passwd|otp|pin|verification|confirmation|one[\\s-]?time)(?![\\p{L}\\p{N}])",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final Pattern TOKEN_RE =
            Pattern.compile("(?<![A-Za-z0-9])([A-Za-z0-9]{4,8})(?![A-Za-z0-9])");

    private static final Pattern LONG_DIGIT_RUN_RE =
            Pattern.compile("(?:\\+?\\d[\\s()-]?){9,}\\d");

    private static final Pattern MONTH_BEFORE_RE = Pattern.compile(
            "(?:январ|феврал|март|апрел|ма[йя]|июн|июл|август|сентябр|октябр|ноябр|декабр|january|february|march|april|may|june|july|august|september|october|november|december)[а-яё]*\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DATE_BEFORE_RE =
            Pattern.compile("\\d{1,2}[./-]\\d{1,2}[./-]\\s*$");
    private static final Pattern ISO_DATE_AFTER_RE =
            Pattern.compile("^\\s*[./-]\\d{1,2}[./-]\\d{1,2}(?!\\d)");
    private static final Pattern YEAR_SUFFIX_RE =
            Pattern.compile("^\\s*(?:г\\.|года|год|year)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final Pattern DOMAIN_BEFORE_RE = Pattern.compile("^\\.[A-Za-z0-9]");
    private static final Pattern DOMAIN_REST_RE = Pattern.compile("^[\\w.-]*\\.\\w{2,}");
    private static final Pattern HTTP_RE = Pattern.compile("https?://", Pattern.CASE_INSENSITIVE);
    private static final Pattern WWW_RE = Pattern.compile("\\bwww\\.", Pattern.CASE_INSENSITIVE);
    private static final Pattern EMAIL_DOMAIN_RE = Pattern.compile("@([A-Za-z0-9.-]+)");
    private static final Pattern URL_RE = Pattern.compile(
            "https?://([A-Za-z0-9.-]+)(?:[:/?#]|$)", Pattern.CASE_INSENSITIVE);

    private static final Map<String, String> NAMED_ENTITIES = Map.of(
            "nbsp", " ",
            "amp", "&",
            "lt", "<",
            "gt", ">",
            "quot", "\"",
            "apos", "'"
    );

    /**
     * @return лучший код или null, если код не найден
     */
    @Override
    public ExtractedCode extract(String subject, String text, String html) {
        String subjectPart = normalizeText(subject);
        String textPart = normalizeText(text);
        String htmlPart = normalizeText(htmlToText(html));

        List<String> sources = new ArrayList<>();
        for (String part : List.of(textPart, htmlPart, subjectPart)) {
            if (part != null && !part.isEmpty()) sources.add(part);
        }
        if (sources.isEmpty()) return null;

        Map<String, ScoredToken> bestByCode = new LinkedHashMap<>();

        for (String source : sources) {
            List<int[]> keywords = new ArrayList<>();
            Matcher keywordMatcher = KEYWORD_RE.matcher(source);
            while (keywordMatcher.find()) {
                keywords.add(new int[]{keywordMatcher.start(), keywordMatcher.end()});
            }

            List<TokenMatch> tokens = new ArrayList<>();
            Matcher tokenMatcher = TOKEN_RE.matcher(source);
            while (tokenMatcher.find()) {
                tokens.add(new TokenMatch(tokenMatcher.group(1), tokenMatcher.start(), tokenMatcher.end()));
            }

            Map<String, Integer> counts = new LinkedHashMap<>();
            for (TokenMatch token : tokens) {
                counts.merge(token.token().toUpperCase(Locale.ROOT), 1, Integer::sum);
            }

            for (TokenMatch tokenMatch : tokens) {
                String token = tokenMatch.token();
                TokenKind kind = tokenKind(token);
                if (kind == TokenKind.INVALID) continue;
                int start = tokenMatch.start();
                int end = tokenMatch.end();
                if (isPartOfEmailOrUrl(source, start, end)) continue;
                if (isDateOrTimeToken(source, start, end, token)) continue;

                Integer keywordDistance = null;
                for (int[] keyword : keywords) {
                    int distance;
                    if (end <= keyword[0]) distance = keyword[0] - end;
                    else if (start >= keyword[1]) distance = start - keyword[1];
                    else distance = 0;
                    if (distance <= 60 && (keywordDistance == null || distance < keywordDistance)) {
                        keywordDistance = distance;
                    }
                }

                char prevChar = start > 0 ? source.charAt(start - 1) : '\0';
                char nextChar = end < source.length() ? source.charAt(end) : '\0';
                boolean formatted = "\"'«»“”`*_([{:".indexOf(prevChar) >= 0
                        || "\"'»”`*_)]}".indexOf(nextChar) >= 0;

                int score = scoreToken(
                        token,
                        keywordDistance,
                        kind,
                        counts.getOrDefault(token.toUpperCase(Locale.ROOT), 1),
                        formatted);
                if (score <= 0) continue;

                String key = token.toUpperCase(Locale.ROOT);
                ScoredToken existing = bestByCode.get(key);
                if (existing == null || score > existing.score()) {
                    bestByCode.put(key, new ScoredToken(token, score));
                }
            }
        }

        if (bestByCode.isEmpty()) return null;

        List<ExtractedCode.Candidate> candidates = bestByCode.values().stream()
                .map(item -> new ExtractedCode.Candidate(item.token(), item.score()))
                .sorted(Comparator.comparingInt(ExtractedCode.Candidate::score).reversed())
                .limit(5)
                .toList();

        ExtractedCode.Candidate best = candidates.get(0);
        // Слишком слабые кандидаты (номер заказа, год и т.п.) кодом не считаем.
        if (best.score() < 50) return null;

        String confidence = best.score() >= 100 ? "high" : "medium";
        return new ExtractedCode(best.code(), confidence, candidates);
    }

    // -------------------------------------------------------------------------
    // HTML и сущности
    // -------------------------------------------------------------------------

    public static String htmlToText(String html) {
        if (html == null || html.isEmpty()) return "";
        String stripped = html
                .replaceAll("(?is)<style[\\s\\S]*?</style>", " ")
                .replaceAll("(?is)<script[\\s\\S]*?</script>", " ")
                .replaceAll("(?is)<!--[\\s\\S]*?-->", " ")
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</(?:p|div|tr|li|h[1-6]|table)>", "\n")
                .replaceAll("<[^>]+>", " ");
        return decodeEntities(stripped)
                .replaceAll("[ \\t\\u00A0]+", " ")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
    }

    static String decodeEntities(String input) {
        String named = replaceWith(input, Pattern.compile("&([a-z]+);", Pattern.CASE_INSENSITIVE), m -> {
            String replacement = NAMED_ENTITIES.get(m.group(1).toLowerCase(Locale.ROOT));
            return replacement == null ? m.group() : replacement;
        });

        String hex = replaceWith(named, Pattern.compile("&#x([0-9a-f]+);", Pattern.CASE_INSENSITIVE), m ->
                decodeCodePoint(m.group(1), 16, m.group()));

        return replaceWith(hex, Pattern.compile("&#(\\d+);"), m ->
                decodeCodePoint(m.group(1), 10, m.group()));
    }

    private static String decodeCodePoint(String value, int radix, String fallback) {
        try {
            int codePoint = Integer.parseInt(value, radix);
            if (codePoint < 0 || codePoint > 0x10FFFF) return fallback;
            return new String(Character.toChars(codePoint));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String replaceWith(String input, Pattern pattern, java.util.function.Function<Matcher, String> replacer) {
        Matcher matcher = pattern.matcher(input);
        StringBuilder builder = new StringBuilder();
        while (matcher.find()) {
            String replacement = replacer.apply(matcher);
            matcher.appendReplacement(builder, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(builder);
        return builder.toString();
    }

    // -------------------------------------------------------------------------
    // Нормализация текста
    // -------------------------------------------------------------------------

    static String normalizeText(String text) {
        if (text == null) return "";
        return text
                .replaceAll("[\\u200B-\\u200D\\uFEFF]", "")
                .replace('\u00A0', ' ')
                .replaceAll("(?<!\\d)(\\d{3})[ -](\\d{3})(?!\\d)", "$1$2")
                .replaceAll("(?<!\\d)(\\d{2})[ -](\\d{2})[ -](\\d{2})(?!\\d)", "$1$2$3");
    }

    // -------------------------------------------------------------------------
    // Кандидаты и фильтры
    // -------------------------------------------------------------------------

    private enum TokenKind { DIGITS, ALNUM, INVALID }

    private record TokenMatch(String token, int start, int end) {
    }

    private record ScoredToken(String token, int score) {
    }

    private static TokenKind tokenKind(String token) {
        boolean hasLetter = false;
        boolean hasDigit = false;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c >= '0' && c <= '9') hasDigit = true;
            else if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) hasLetter = true;
        }
        if (!hasDigit) return TokenKind.INVALID;
        return hasLetter ? TokenKind.ALNUM : TokenKind.DIGITS;
    }

    private static boolean isWordDelimiter(char c) {
        return Character.isWhitespace(c) || "\"'<>()[]{}".indexOf(c) >= 0;
    }

    private static boolean isPartOfEmailOrUrl(String text, int start, int end) {
        String before2 = text.substring(Math.max(0, start - 2), start);
        String after2 = text.substring(end, Math.min(text.length(), end + 2));
        if (after2.startsWith("@") || before2.endsWith("@")) return true;

        String rest = text.substring(end);
        if (DOMAIN_BEFORE_RE.matcher(rest).find() && DOMAIN_REST_RE.matcher(rest).find()) {
            return true;
        }

        int wordStart = start;
        while (wordStart > 0 && !isWordDelimiter(text.charAt(wordStart - 1))) wordStart--;
        int wordEnd = end;
        while (wordEnd < text.length() && !isWordDelimiter(text.charAt(wordEnd))) wordEnd++;
        String word = text.substring(wordStart, wordEnd);
        if (HTTP_RE.matcher(word).find() || WWW_RE.matcher(word).find()) return true;

        int aroundStart = Math.max(0, start - 24);
        String around = text.substring(aroundStart, Math.min(text.length(), end + 24));
        Matcher runMatcher = LONG_DIGIT_RUN_RE.matcher(around);
        while (runMatcher.find()) {
            int runStart = aroundStart + runMatcher.start();
            int runEnd = aroundStart + runMatcher.end();
            if (runStart <= start && runEnd >= end) return true;
        }
        return false;
    }

    private static boolean isYearLike(String token) {
        return token.matches("(?:19|20)\\d{2}");
    }

    private static boolean isDateOrTimeToken(String text, int start, int end, String token) {
        if (token.length() != 4 || !token.matches("\\d{4}")) return false;
        String before = text.substring(Math.max(0, start - 16), start);
        String after = text.substring(end, Math.min(text.length(), end + 14));

        if (DATE_BEFORE_RE.matcher(before).find()) return true;
        if (ISO_DATE_AFTER_RE.matcher(after).find()) return true;
        if (MONTH_BEFORE_RE.matcher(before).find()) return true;
        if (YEAR_SUFFIX_RE.matcher(after).find()) return true;
        return false;
    }

    private static int scoreToken(
            String token,
            Integer keywordDistance,
            TokenKind kind,
            int occurrences,
            boolean formatted
    ) {
        int score = 0;
        if (kind == TokenKind.DIGITS) {
            if (token.length() == 6) score += 60;
            else if (token.length() == 4 || token.length() == 5) score += 45;
            else score += 40;
        } else {
            if (token.length() >= 6) score += 55;
            else score += 30;
        }

        boolean yearLike = kind == TokenKind.DIGITS && token.length() == 4 && isYearLike(token);

        Integer effectiveDistance = keywordDistance;
        if (yearLike && effectiveDistance != null && effectiveDistance > 20) {
            effectiveDistance = null;
        }

        if (effectiveDistance != null) {
            if (effectiveDistance <= 20) score += 100;
            else if (effectiveDistance <= 40) score += 55;
            else score += 20;
        } else if (yearLike) {
            score -= 30;
        }

        if (formatted) score += 5;
        if (occurrences > 1) score += Math.min(15, (occurrences - 1) * 5);

        boolean allSame = true;
        for (int i = 1; i < token.length(); i++) {
            if (token.charAt(i) != token.charAt(0)) {
                allSame = false;
                break;
            }
        }
        if (allSame) score -= 10;

        return score;
    }

    // -------------------------------------------------------------------------
    // Домены отправителя и ссылок
    // -------------------------------------------------------------------------

    @Override
    public List<String> extractDomains(List<String> addresses, String text, String html) {
        LinkedHashSet<String> domains = new LinkedHashSet<>();

        if (addresses != null) {
            for (String address : addresses) {
                if (address == null || address.isBlank()) continue;
                Matcher matcher = EMAIL_DOMAIN_RE.matcher(address);
                if (matcher.find()) domains.add(cleanDomain(matcher.group(1)));
            }
        }

        String haystack = (text == null ? "" : text) + "\n" + (html == null ? "" : html);
        Matcher urlMatcher = URL_RE.matcher(haystack);
        while (urlMatcher.find()) {
            domains.add(cleanDomain(urlMatcher.group(1)));
        }

        return domains.stream().filter(value -> !value.isEmpty()).limit(40).toList();
    }

    private static String cleanDomain(String value) {
        String domain = value.toLowerCase(Locale.ROOT);
        if (domain.startsWith("www.")) domain = domain.substring(4);
        if (domain.endsWith(".")) domain = domain.substring(0, domain.length() - 1);
        return domain;
    }
}
