package com.biliaudio.app;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** A playback-only dictionary inferred from one book's titles and one part's speech. */
final class CaptionNames {
    private static final String SURNAMES = "赵钱孙李周吴郑王冯陈褚卫蒋沈韩杨朱秦尤许何吕施张孔曹严华金魏陶姜戚谢邹喻柏窦章云苏潘葛奚范彭郎鲁韦昌马苗凤花方俞任袁柳鲍史唐费廉薛雷贺倪汤滕殷罗郝安常傅皮齐康伍余顾孟黄穆萧尹姚邵汪祁毛禹狄米贝明臧计伏戴宋茅庞熊纪舒屈项祝董梁杜阮蓝闵席季贾江郭林钟徐邱骆高夏蔡田胡霍卢莫房裘缪解应宗丁宣邓郁单杭洪包左石崔吉程邢裴陆荣翁荀羊甄曲封储段巫焦巴牧侯全班秋宫宁仇栾甘厉武刘景龙叶黎白楚冷凌洛肖温乔简易卓墨冉";
    private static final String HONORIFIC = "同学|先生|小姐|老师|大人|姑娘|师兄|师姐|哥哥|姐姐|前辈|君|酱";
    private static final Pattern ADDRESS = Pattern.compile(HONORIFIC);
    private static final Pattern PERSON = Pattern.compile(HONORIFIC
            + "|说|问|答|喊|笑|看|想|听|走|点头|摇头|抬|伸|转身|皱眉|瞥|盯|脸|心中|心里|眼|愣|叹|死|被|叫|临|你|带来|在哪|就是|只想|[，,！!？?]");
    private static final Pattern ACTION = Pattern.compile(HONORIFIC
            + "|说|问|喊|笑|叫|看|走|跑|盯|瞥|愣|叹|点头|摇头|回头|转身|伸手|皱眉|忍不住|抬起|回答|听到|发出|将|陡然|显然|低声|的脸|的眼|嘴角");
    private static final Pattern POSSIBLE_NAME = Pattern.compile("[一-鿿]{2,4}");
    private static final Pattern MATH = Pattern.compile("数学|代数|求解|解方程|列方程|方程[组式解]|方程的解|方程求|方程成立|等式|公式|函数|二次|线性|微分|未知数|[=＝]");
    private static final Pattern PERSONAL_CONTEXT = Pattern.compile(
            "(?<=废掉)三峡大河|三峡大河(?=的两腿|身边|砸得|砸的|的小动作)");
    private boolean morishita;
    private final Map<String, String> replacements = new HashMap<>();
    private final Map<String, String> addressed = new HashMap<>();
    private final Map<String, String> studentPhrases = new HashMap<>();
    private final Map<Character, String> sounds = new HashMap<>();

    private static boolean follows(Pattern pattern, String text, int end) {
        return pattern.matcher(text).region(end, text.length()).lookingAt();
    }

    // Require independent titles and different following text, not repeated serial headings.
    private static Set<String> candidates(Collection<String> titles) {
        Map<String, Set<Character>> endings = new HashMap<>();
        Set<String> addressed = new HashSet<>();
        for (String title : new HashSet<>(titles)) {
            for (int length = 2; length <= 4 && length <= title.length(); length++) {
                String name = title.substring(0, length);
                char next = length == title.length() ? 0 : title.charAt(length);
                if (name.chars().anyMatch(c -> c < '一' || c > '鿿' || "的了在是有我你他她不和与这那要个".indexOf(c) >= 0)) break;
                if (follows(PERSON, title, length)) addressed.add(name);
                endings.computeIfAbsent(name, k -> new HashSet<>()).add(next);
            }
        }
        Set<String> result = new HashSet<>();
        for (String name : addressed) {
            if (endings.get(name).size() < 2) continue;
            if (SURNAMES.indexOf(name.charAt(0)) >= 0 || name.length() >= 3
                    && addressed.contains(name.substring(0, 2))) result.add(name);
        }
        return result;
    }

    // Count each part once, even when replaying a chapter. Only retain names and counts.
    static Map<String, Integer> learn(List<AudioLibrary.Cue> cues) {
        Map<String, Set<Character>> actions = new HashMap<>();
        for (AudioLibrary.Cue cue : cues) {
            String text = cue.text();
            for (int size = 2; size <= 4 && size < text.length(); size++) {
                if (!follows(ACTION, text, size)) continue;
                String word = text.substring(0, size);
                if (size < 4 && SURNAMES.indexOf(word.charAt(0)) < 0) continue;
                if (!POSSIBLE_NAME.matcher(word).matches()
                        || word.chars().anyMatch(c -> "的了在是有我你他她不和与这那要个就也还又把被对让才都着".indexOf(c) >= 0)) continue;
                actions.computeIfAbsent(word, k -> new HashSet<>()).add(text.charAt(size));
            }
        }
        Map<String, Integer> result = new HashMap<>();
        actions.forEach((name, verbs) -> {
            if (verbs.size() < 2) return;
            int count = 0;
            int embedded = 0;
            for (AudioLibrary.Cue cue : cues) {
                int at = cue.text().indexOf(name);
                if (at >= 0) count++;
                if (at > 0) embedded++;
            }
            if (count >= 6 && embedded >= 2) result.put(name, count);
        });
        return result;
    }

    static CaptionNames infer(Collection<String> titles, List<AudioLibrary.Cue> cues) {
        return infer(titles, cues, learn(cues));
    }

    // Constructed on the single caption worker, never on the UI thread.
    static CaptionNames infer(Collection<String> titles, List<AudioLibrary.Cue> cues, Map<String, Integer> learned) {
        CaptionNames dictionary = new CaptionNames();
        Set<String> names = candidates(titles);
        if (names.isEmpty() && learned.isEmpty()) return dictionary;
        android.icu.text.Transliterator romanizer = android.icu.text.Transliterator.getInstance("Han-Latin; Latin-ASCII; Lower");
        Set<String> fromTitles = new HashSet<>(names);
        for (String candidate : learned.keySet()) {
            boolean titled = fromTitles.stream().anyMatch(name -> name.length() == candidate.length()
                    && name.charAt(0) == candidate.charAt(0) && dictionary.matches(name, candidate, romanizer));
            if (titled) continue;
            boolean dominated = learned.entrySet().stream().anyMatch(other ->
                    other.getValue() >= 3 * learned.get(candidate)
                    && other.getKey().length() == candidate.length()
                    && other.getKey().charAt(0) == candidate.charAt(0)
                    && dictionary.matches(other.getKey(), candidate, romanizer));
            if (!dominated) names.add(candidate);
        }
        Map<String, String> choices = new HashMap<>();
        for (String name : names) {
            Map<String, Integer> counts = new HashMap<>();
            int hits = 0;
            int personal = 0;
            for (AudioLibrary.Cue cue : cues) {
                String text = cue.text();
                for (int i = text.indexOf(name.charAt(0)); i >= 0; i = text.indexOf(name.charAt(0), i + 1)) {
                    int end = i + name.length();
                    if (end > text.length()) break;
                    String word = text.substring(i, end);
                    if (!dictionary.matches(name, word, romanizer)) continue;
                    counts.merge(word, 1, Integer::sum);
                    hits++;
                    if (follows(PERSON, text, end)) personal++;
                }
            }
            boolean titled = fromTitles.contains(name);
            if (titled && (hits < 3 || name.length() == 2 && personal < 2)) continue;
            for (Map.Entry<String, Integer> match : counts.entrySet()) {
                String word = match.getKey();
                if (word.equals(name) || names.contains(word)) continue;
                if (name.length() == 2 && match.getValue() < 2) continue;
                if (!titled) {
                    // A title can override the most frequent spelling. Speech alone needs a clear lead.
                    if (learned.get(name) < 3 * match.getValue() || titles.stream().anyMatch(t -> t.contains(word))) continue;
                    if (name.length() == 2 && (personal < 3 || match.getValue() < 3)) continue;
                    if (counts.getOrDefault(name, 0) == 0 && personal == 0) continue;
                }
                choices.merge(word, name, (a, b) -> a.equals(b) ? a : "");
                if (name.length() >= 3 && !name.substring(0, 2).equals(word.substring(0, 2))) {
                    dictionary.addressed.merge(word.substring(0, 2), name.substring(0, 2),
                            (a, b) -> a.equals(b) ? a : "");
                }
            }
        }
        choices.values().removeAll(Collections.singleton(""));
        dictionary.addressed.values().removeAll(Collections.singleton(""));
        dictionary.replacements.putAll(choices);
        // A misheard title needs both a repeated form of address and the same preceding words.
        dictionary.addressed.forEach((alias, surname) -> {
            String address = alias + "同学";
            Set<String> contexts = new HashSet<>();
            int mentions = 0;
            for (AudioLibrary.Cue cue : cues) {
                int at = cue.text().indexOf(address);
                if (at < 0) continue;
                mentions++;
                if (at >= 2) contexts.add(cue.text().substring(at - 2, at));
            }
            if (mentions >= 2) {
                for (String context : contexts) {
                    dictionary.studentPhrases.put(context + alias + "洞穴", surname + "同学");
                }
            }
        });
        return dictionary;
    }

    private boolean matches(String name, String word, android.icu.text.Transliterator romanizer) {
        for (int i = 1; i < name.length(); i++) {
            char actual = word.charAt(i);
            if (name.charAt(i) == actual) continue;
            if (actual < '一' || actual > '鿿') return false;
            String a = sounds.computeIfAbsent(name.charAt(i), c -> romanizer.transliterate(c.toString()));
            String b = sounds.computeIfAbsent(actual, c -> romanizer.transliterate(c.toString()));
            if (!a.equals(b) && !(name.length() >= 3 && i == name.length() - 1
                    && (a.endsWith("n") && b.equals(a + "g") || b.endsWith("n") && a.equals(b + "g")))) return false;
        }
        return true;
    }

    // Keep confirmed non-homophones separate from automatically learned spellings.
    void addBookNames(String bvid) {
        if (!"BV1XyCTzqE6r".equals(bvid)) return;
        morishita = true;
        // The original chapter confirms 大和 even though 大河 is the most frequent ASR result.
        replacements.remove("森下大和");
        replacements.replaceAll((alias, name) -> name.equals("森下大河") ? "森下大和" : name);
        replacements.put("森下大河", "森下大和");
        replacements.put("森加大和", "森下大和");
        replacements.put("森家大河", "森下大和");
    }

    Map<String, String> automatic() {
        return Collections.unmodifiableMap(replacements);
    }

    private int longest = 4;

    void applyEdits(Map<String, String> edits) {
        if (edits.isEmpty()) return;
        replacements.entrySet().removeIf(entry -> edits.containsKey(entry.getValue()));
        if (edits.containsKey("森下大和")) morishita = false;
        edits.forEach((key, rule) -> {
            String[] fields = rule.split(" ");
            for (int i = 1; i < fields.length; i++) {
                replacements.put(fields[i], fields[0]);
                longest = Math.max(longest, fields[i].length());
            }
        });
    }

    String correct(String text) {
        if (replacements.isEmpty() && addressed.isEmpty()) return text;
        if (morishita && text.contains("三峡大河")) {
            text = PERSONAL_CONTEXT.matcher(text).replaceAll("森下大和");
        }
        StringBuilder out = new StringBuilder();
        for (int at = 0; at < text.length();) {
            String replacement = null;
            int consumed = 0;
            for (int size = Math.min(longest, text.length() - at); size >= 2; size--) {
                consumed = size;
                String word = text.substring(at, at + size);
                if (size == 4 && at >= 2 && word.endsWith("洞穴")
                        && (at + size == text.length() || "啊呀吧呢吗！？，。!?".indexOf(text.charAt(at + size)) >= 0)) {
                    replacement = studentPhrases.get(text.substring(at - 2, at + size));
                    if (replacement != null) break;
                }
                if (word.equals("方程") && MATH.matcher(text).find()) continue;
                if (word.equals("方成") && at > 0 && "对地双一各".indexOf(text.charAt(at - 1)) >= 0
                        && at + size < text.length() && "功为立员长本".indexOf(text.charAt(at + size)) >= 0) continue;
                replacement = replacements.get(word);
                if (replacement == null && size == 2 && follows(ADDRESS, text, at + size)) {
                    replacement = addressed.get(word);
                }
                if (replacement != null) break;
            }
            if (replacement == null) out.append(text.charAt(at++));
            else {
                out.append(replacement);
                at += consumed;
            }
        }
        return out.toString();
    }

    List<AudioLibrary.Cue> apply(List<AudioLibrary.Cue> cues) {
        if (replacements.isEmpty() && addressed.isEmpty()) return cues;
        List<AudioLibrary.Cue> result = new ArrayList<>(cues.size());
        for (AudioLibrary.Cue cue : cues) {
            String text = correct(cue.text());
            result.add(text.equals(cue.text()) ? cue : new AudioLibrary.Cue(cue.start(), cue.end(), text));
        }
        return result;
    }
}
