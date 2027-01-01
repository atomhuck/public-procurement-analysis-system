package ru.sfedu.procurement.search.query;

import java.util.*;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;
import ru.sfedu.procurement.catalog.*;
import ru.sfedu.procurement.search.models.ModelRegistry;
import ru.sfedu.procurement.search.ranking.*;
import ru.sfedu.procurement.web.Rows;
import static ru.sfedu.procurement.search.experiment.BenchmarkService.columns;

/** Получаем все входы и резервный порядок в одном снимке до обращения к службе прогноза. */
@Repository
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class BoostQuery {
    private final JdbcTemplate db;
    private final SemanticRepository repository;
    private final ModelRegistry registry;
    private final ProfileRules rules;
    private final NamedParameterJdbcTemplate named;

    public BoostQuery(JdbcTemplate db,SemanticRepository repository,ModelRegistry registry,ProfileRules rules) {
        this.db=db;
        this.repository=repository;
        this.registry=registry;
        this.rules=rules;
        named=new NamedParameterJdbcTemplate(db);
    }

    public record Plan(SearchQuery q,UUID release,long revision,ModelRegistry.Bundle bundle,
                       List<BoostRanking.Row> inputs,Map<String,Object> fallback,Map<String,Object> comparison) {}

    public Plan prepare(SearchQuery q,String fingerprint,float[] vector,Map<String,String> baseline,long deadline) {
        var pointer=db.queryForList("""
                select c.id,c.release_id,a.revision,c.method from model_activation a
                join model_candidate c on c.id=a.candidate_id and c.profile=a.profile
                join search_release r on r.id=c.release_id and r.state='active' and r.fingerprint=?
                where a.profile=? and c.method in ('M5','M6') and c.state='active'
                """,fingerprint,q.profile());
        if (pointer.isEmpty()) return null;
        var p=pointer.getFirst();
        var id=(UUID)p.get("id");
        var release=(UUID)p.get("release_id");
        var fallback=repository.reserve(q,fingerprint,vector);
        var comparison=baseline==null?null:repository.compare(q,baseline,fingerprint,vector);
        long revision=(long)p.get("revision");
        ModelRegistry.Bundle bundle;
        try {
            bundle=registry.resolve(id,q.profile(),release,false);
        } catch (org.springframework.web.server.ResponseStatusException unavailable) {
            return new Plan(q,release,revision,null,List.of(),fallback,comparison);
        }
        // M3 уже рассчитана на том же снимке. После истечения срока её возвращаем
        // целиком, не читая все признаки и не занимая службу прогноза.
        var rows=FeatureBudget.read(db,deadline,()->features(q,release,bundle,vector));
        if (rows==null) return new Plan(q,release,revision,null,List.of(),fallback,comparison);
        long count=((Number)((Map<?,?>)fallback.get("coverage")).get("indexed")).longValue();
        return new Plan(q,release,revision,count==rows.size()?bundle:null,rows,fallback,comparison);
    }

    private static Double factor(java.sql.ResultSet rs,String key) throws java.sql.SQLException {
        double value=rs.getDouble(key);
        return rs.wasNull()?null:value;
    }

    public List<BoostRanking.Row> features(SearchQuery q,UUID release,ModelRegistry.Bundle bundle,float[] vector) {
        var criteria=SelectionCriteria.build(q.filters(),rules);
        var params=criteria.bind();
        params.put("release",release);
        params.put("query",Arrays.toString(vector));
        params.put("candidate",bundle.id());
        boolean extended=bundle.method().equals("M6");
        String extra=extended?",1-(e.embedding <=> c.positive) pos,1-(e.embedding <=> c.negative) neg ":" ";
        String join=extended?" join semantic.centroids c on c.candidate_id=:candidate ":" ";
        var hybrid=new HybridRepository(new FactorExtractor(rules),q);
        // Не даём планировщику подставлять нормализацию заголовка в каждую
        // проверку слова. Оставляем фильтры внутри подзапроса, до OFFSET 0.
        // У позиции только одна текущая версия плана, порядок ключа совпадает с M3.
        String sql="""
            with allowed as (
                select p.id,p.title,p.amount,p.planned_year,v.plan_year,
                    replace(lower(normalize(p.title,NFC)),'ё','е') folded,
            """+Eligibility.KEY+" as key "+Eligibility.FROM+criteria.sql()+"""
            offset 0
            )
            select a.id,a.key,a.amount,a.planned_year,a.plan_year,
                greatest(0,least(1,1-(e.embedding <=> cast(:query as vector))/2)) as s,
                array(select code from position_code where position_id=a.id) as codes
            """+hybrid.signals(params)+extra+"""
            from allowed a join search_work w on w.position_id=a.id and w.release_id=:release and w.state='done'
            join semantic.embedding e using(release_id,position_id)
            """+join+" order by a.key collate \"C\"";
        return named.query(sql,params,(rs,n)->{
            var fields=columns(rs.getDouble("s"),Arrays.asList(factor(rs,"l"),
                    factor(rs,"d"),factor(rs,"o")),
                    Arrays.asList(rs.getBigDecimal("amount"),rs.getObject("plan_year"),rs.getObject("planned_year")),
                    Arrays.asList((String[])rs.getArray("codes").getArray()));
            if (extended) {
                fields.add(rs.getDouble("pos"));
                fields.add(rs.getDouble("neg"));
            }
            return new BoostRanking.Row(rs.getLong("id"),rs.getString("key"),fields);
        });
    }

    @SuppressWarnings("unchecked")
    public Map<String,Object> finish(Plan plan,List<BoostRanking.Row> ranked) {
        var q=plan.q();
        var result=plan.fallback();
        if (ranked!=null && ranked.size()==plan.inputs().size()) {
            var bundle=plan.bundle();
            var index=(Map<String,Object>)result.get("coverage");
            var sequence=Long.parseLong(index.get("localSequence").toString());
            if (!db.queryForObject("""
                    select exists(select from model_activation a join model_candidate m on m.id=a.candidate_id
                    join search_release r on r.id=a.release_id where a.profile=? and a.revision=?
                    and a.candidate_id=? and r.id=? and r.state='active' and m.state='active'
                    and (select sequence from processing_guard)=?)
                    """,Boolean.class,q.profile(),plan.revision(),bundle.id(),plan.release(),sequence)) throw changed();
            String keys=ranked.stream().map(BoostRanking.Row::key).collect(Collectors.joining(","));
            String hash=ModelRegistry.sha(result.get("snapshot")+"|"+bundle.hash()+"|"+keys);
            result.put("snapshot",hash);
            result.put("effectiveMode",bundle.method());
            result.put("fallbackReason",null);
            var versions=(Map<String,Object>)result.get("versions");
            versions.put("candidateId",bundle.id());
            versions.put("scoring",bundle.method());
            var page=ranked.stream().skip(Rows.offset(q.page())).limit(25).toList();
            var cards=new HashMap<Object,Map<String,Object>>();
            if (!page.isEmpty()) named.queryForList("""
                    select f.*,(select min(detected) from position_event where after_id=f.id) detected
                    from position_facts f where id in (:ids)
                    """,Map.of("ids",page.stream().map(BoostRanking.Row::id).toList()))
                    .forEach(row->cards.put(row.get("id"),Rows.one(row)));
            var items=new ArrayList<Map<String,Object>>();
            var labels=new HybridRepository(new FactorExtractor(rules),q);
            var plain=new FeedbackFactor("M3","M3",null,0,null,null,0,0);
            for(var row:page) {
                if (!cards.containsKey(row.id())) throw changed();
                var item=new LinkedHashMap<String,Object>();
                item.put("position",cards.get(row.id()));
                item.put("key",row.key());
                item.put("rank",Rows.offset(q.page())+items.size()+1);
                item.put("features",row.features());
                item.put("factors",labels.explain(cards.get(row.id()),
                        java.math.BigDecimal.valueOf((double)row.features().getFirst()),null,plain,null));
                item.put("score",null);
                item.put("feedback",null);
                item.put("contextToken",null);
                items.add(item);
            }
            result.put("items",items);
            if (plan.comparison()!=null) {
                SemanticRepository.describe(plan.comparison(),result);
                ((Map<String,Object>)plan.comparison().get("methods")).put(bundle.method(),SemanticRepository.top(result));
                ((Set<String>)plan.comparison().get("unavailable")).remove(bundle.method());
            }
        }
        if (q.page()>1 && !result.get("snapshot").equals(q.snapshot())) throw changed();
        return plan.comparison()==null?result:plan.comparison();
    }

    private static SearchFault changed() {
        return new SearchFault(409,"snapshot_changed","Состав или порядок изменился. Откройте первую страницу.");
    }
}
