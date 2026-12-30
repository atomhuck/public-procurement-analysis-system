package ru.sfedu.procurement.search.ranking;

import java.io.IOException;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;
import org.springframework.core.io.ClassPathResource;
import org.yaml.snakeyaml.Yaml;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.sfedu.procurement.catalog.ProfileRules;

/** Смещения в UTF-16, как в браузере. Источник сохраняется даже при составном ё. */
public final class FactorExtractor {
    public record Fragment(int start, int end, String text) {}
    public record Parts(Double lexical, Double dictionary, Double preference, String code,
                        List<Fragment> words, List<Fragment> rules) {}
    private record Settings(String version, Set<String> stopWords, Map<String,List<String>> codes) {}
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Pattern CLUSTER = Pattern.compile("\\X");
    private final Settings settings;
    private final ProfileRules profiles;

    public FactorExtractor(ProfileRules profiles) {
        this.profiles = profiles;
        try (var stream = new ClassPathResource("search/preferences.yml").getInputStream()) {
            Object yaml = new Yaml().load(stream);
            settings = new ObjectMapper().convertValue(yaml, Settings.class);
        } catch (IOException missing) {
            throw new IllegalStateException("Нет версии предпочтений",missing);
        }
    }

    public String version() { return settings.version(); }
    public List<String> prefixes(String profile) { return settings.codes().getOrDefault(profile,List.of()); }
    public ProfileRules.Rule rule(String profile) {
        return profiles.all().stream().filter(r -> r.id().equals(profile)).findFirst().orElse(null);
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT).replace('ё','е');
    }

    public Set<String> words(String query) {
        var result = new LinkedHashSet<String>();
        var tokens = WORD.matcher(normalize(query));
        while (tokens.find()) if (!settings.stopWords().contains(tokens.group())) result.add(tokens.group());
        return result;
    }

    private static Pattern pattern(String sql) {
        // В словаре PostgreSQL границы начала и конца слова обозначены отдельно.
        return Pattern.compile(sql.replace("\\m","(?<!\\w)").replace("\\M","(?!\\w)"),
                Pattern.UNICODE_CHARACTER_CLASS);
    }

    private record Text(String source, String folded, List<Integer> starts) {
        Fragment fragment(Matcher m) {
            int a=starts.get(m.start()), b=starts.get(m.end());
            return new Fragment(a,b,source.substring(a,b));
        }
    }

    private static Text align(String title) {
        var starts = new ArrayList<Integer>();
        var folded = new StringBuilder();
        var clusters = CLUSTER.matcher(title);
        while (clusters.find()) {
            folded.append(normalize(clusters.group()));
            while (starts.size()<folded.length()) starts.add(clusters.start());
        }
        starts.add(title.length());
        return new Text(title,folded.toString(),starts);
    }

    public Parts extract(Set<String> query, String profile, String title, Collection<String> codes) {
        var aligned=align(title);
        var seen=new HashSet<String>();
        var words=new ArrayList<Fragment>();
        Matcher token=WORD.matcher(aligned.folded());
        while (token.find()) {
            if (query.contains(token.group())) {
                seen.add(token.group());
                words.add(aligned.fragment(token));
            }
        }
        Double lexical=query.isEmpty() ? null : (double)seen.size()/query.size();
        var rule=rule(profile);
        var rules=new ArrayList<Fragment>();
        Double dictionary=null;
        if (rule!=null) {
            var match=pattern(rule.pattern()).matcher(aligned.folded());
            var guard=pattern(rule.guard()).matcher(title);
            if (match.find() && guard.find()) {
                rules.add(aligned.fragment(match));
                if (!rule.guard().isEmpty()) rules.add(new Fragment(guard.start(),guard.end(),guard.group()));
            }
            dictionary=rules.isEmpty()?0.:1.;
        }
        var prefixes=prefixes(profile);
        String code=codes.stream().sorted().filter(c->prefixes.stream().anyMatch(
                prefix -> c.equals(prefix) || c.startsWith(prefix+"."))).findFirst().orElse(null);
        Double preference=prefixes.isEmpty() ? null : (code==null?0.:1.);
        return new Parts(lexical,dictionary,preference,code,words,rules);
    }
}
