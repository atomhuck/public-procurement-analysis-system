package ru.sfedu.procurement.search.query;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.*;
import ru.sfedu.procurement.catalog.ProfileRules;
import ru.sfedu.procurement.search.ranking.*;

/** Составляет только неизменяемые фрагменты SQL. Все значения, включая словарь, передаются отдельно. */
public final class HybridRepository {
    public static final String VERSION="hybrid-1";
    private final FactorExtractor extractor;
    private final Set<String> words;
    private final String profile;
    private final ProfileRules.Rule rule;

    public HybridRepository(FactorExtractor extractor, SearchQuery query) {
        this.extractor=extractor;
        this.words=extractor.words(query.query());
        this.profile=query.profile();
        this.rule=extractor.rule(profile);
    }

    public String signals(Map<String,Object> bind) {
        String lexical="null::numeric", dictionary="null::numeric", preference="null::numeric";
        if (!words.isEmpty()) {
            bind.put("wordCount",words.size());
            if (words.size()<=8) {
                // Проверяем каждое уникальное слово один раз. Границы совпадают
                // с разделителем ниже, в том числе у дефиса и подчёркивания.
                // FactorExtractor оставляет только буквы и цифры. Значения идут через JDBC.
                var hits=new StringJoiner("+","(",")::numeric / :wordCount");
                int i=0;
                for (String word:words) {
                    String name="term"+i;
                    bind.put(name,"(^|[^[:alnum:]])"+word+"($|[^[:alnum:]])");
                    String literal="literal"+i++;
                    bind.put(literal,word);
                    // Отсутствие подстроки исключает совпадение. Границы по-прежнему
                    // обязательны, в том числе для коротких частей длинного слова.
                    hits.add("(case when strpos(a.folded,:"+literal+")>0 then (a.folded ~ :"+name+")::int else 0 end)");
                }
                lexical=hits.toString();
            } else {
                bind.put("tokens",words);
                lexical="""
                    (select count(distinct token)::numeric / :wordCount
                     from regexp_split_to_table(a.folded,'[^[:alnum:]]+') token where token in (:tokens))
                    """;
            }
        }
        if (rule!=null) {
            bind.put("pattern",rule.pattern());
            bind.put("guard",rule.guard());
            dictionary="(a.folded ~ :pattern and a.title ~ :guard)::int";
        }
        var prefixes=extractor.prefixes(profile);
        if (!prefixes.isEmpty()) {
            bind.put("preferred",String.join(" ",prefixes));
            preference="""
                (a.id in (select c.position_id from position_code c, unnest(string_to_array(:preferred,' ')) prefix
                  where c.code=prefix or starts_with(c.code,prefix||'.')))::int
                """;
        }
        return ", "+lexical+" as l, "+dictionary+" as d, "+preference+" as o ";
    }

    private static final String BASE="""
        100*(45*s+20*coalesce(l,0)+15*coalesce(d,0)+10*coalesce(o,0)) /
            (45+case when l is null then 0 else 20 end+case when d is null then 0 else 15 end+
                case when o is null then 0 else 10 end)
        """;

    public static String score(boolean active) {
        return "round("+BASE+(active ? "*(1-:alpha)+100*:alpha*f" : "")+",6)";
    }

    public List<Map<String,Object>> explain(Map<String,Object> position, BigDecimal semantic, BigDecimal exact,
                                            FeedbackFactor model,BigDecimal feedback) {
        var codes=new ArrayList<String>();
        ((JsonNode)position.get("codes")).fieldNames().forEachRemaining(codes::add);
        var parts=extractor.extract(words,profile,(String)position.get("title"),codes);
        var score=HybridScore.calculate(semantic.doubleValue(),parts.lexical(),parts.dictionary(),parts.preference(),feedback,model.alpha());
        if (exact!=null && exact.compareTo(score.exact())!=0) throw new IllegalStateException("Расхождение расчётов H0");
        var pref=parts.code()==null ? (codes.isEmpty()?"Коды не указаны":"Предпочтительный код не найден")
                :"Совпадение с учебным префиксом "+String.join(", ",extractor.prefixes(profile));
        var code=factor(score,"O",parts.preference()==null?"Нет предпочтений":pref,List.of(),extractor.version());
        code.put("actualCode",parts.code());
        var factors=new ArrayList<>(List.of(
                factor(score,"S","Смысловая близость по модели E5",List.of(),VERSION),
                factor(score,"L",words.isEmpty()?"В запросе нет значимых слов":"Совпадение слов запроса",
                        parts.words(),VERSION),
                factor(score,"D",rule==null?"Направление не выбрано":rule.name()+
                        (parts.rules().isEmpty()?" · правило не выполнено":" · правило выполнено"),
                        parts.rules(),ProfileRules.VERSION),
                code));
        if (model.active()) factors.add(factor(score,"F","Сходство с оценёнными работами по направлению",
                List.of(),model.candidate().toString()));
        if (exact==null) factors.forEach(item->item.put("contribution",null));
        return factors;
    }

    private static Map<String,Object> factor(HybridScore score, String code, String explanation,
                                              List<FactorExtractor.Fragment> fragments,String version) {
        var item = new LinkedHashMap<String,Object>();
        item.put("code",code);
        item.put("explanation",explanation);
        item.put("applicable",score.contributions().containsKey(code));
        item.put("contribution",score.contributions().get(code));
        item.put("fragments",fragments);
        item.put("version",version);
        return item;
    }
}
