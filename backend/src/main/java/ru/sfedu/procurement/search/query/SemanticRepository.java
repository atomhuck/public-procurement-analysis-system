package ru.sfedu.procurement.search.query;

import java.math.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;
import ru.sfedu.procurement.catalog.*;
import ru.sfedu.procurement.search.ranking.FactorExtractor;
import ru.sfedu.procurement.search.ranking.FeedbackFactor;
import ru.sfedu.procurement.web.Rows;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Точный косинус по каждому пригодному вектору. Подсчёт, порядок и карточки видят один снимок БД. */
@Repository
@Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
public class SemanticRepository {
    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate named;
    private final ProfileRules profiles;
    private final FactorExtractor extractor;

    public SemanticRepository(JdbcTemplate db, ProfileRules profiles) {
        this.db=db;
        this.named=new NamedParameterJdbcTemplate(db);
        this.profiles=profiles;
        this.extractor=new FactorExtractor(profiles);
    }

    public SearchQuery validate(com.fasterxml.jackson.databind.JsonNode body) {
        return SearchQuery.parse(body,profiles);
    }

    /** Пока нет схемы или активного релиза, не обращаемся к типу vector. */
    public Map<String,Object> status(String fingerprint, String failure) {
        return status(fingerprint,failure,false);
    }

    private Map<String,Object> status(String fingerprint,String failure,boolean deferCounts) {
        var result = new LinkedHashMap<String,Object>();
        result.put("state",failure);
        result.put("version",null);
        result.put("copyUpdatedAt",null);
        result.put("oldestPendingAt",null);
        result.put("lastSuccessAt",null);
        result.put("localSequence",db.queryForObject("select sequence from processing_guard",Long.class).toString());
        result.put("years",Rows.list(db.queryForList("select plan_year,state from monitor_scope order by plan_year")));
        if (failure==null && !db.queryForObject("""
            select exists(select from pg_class c join pg_namespace n on n.oid=c.relnamespace
              where n.nspname='semantic' and c.relname='embedding' and has_table_privilege(c.oid,'select'))
            """,Boolean.class)) result.put("state","unavailable");
        UUID release = db.queryForObject("""
            select (select id from search_release where fingerprint=? and state='active')
            """,UUID.class,fingerprint);
        boolean building = false;
        if (release == null && result.get("state")==null) {
            release = db.queryForObject("""
                select (select id from search_release where fingerprint=? and state in ('building','ready'))
                """, UUID.class, fingerprint);
            building = release != null;
        }
        if (release==null || result.get("state")!=null) {
            result.putIfAbsent("state","disabled");
            result.put("eligible",db.queryForObject("select count(*)"+Eligibility.FROM,Long.class));
            result.put("indexed",0);
            result.put("failed",0);
            result.put("pending",result.get("eligible"));
            return result;
        }
        if (!building) result.put("version",release.toString());
        if (!deferCounts) addCounts(result,release,building);
        return result;
    }

    private void addCounts(Map<String,Object> result,UUID release,boolean building) {
        var counts=Rows.one(db.queryForMap("""
            select count(*) eligible,count(e.position_id) indexed,
                count(*) filter(where w.state='failed') failed,
                min(w.updated_at) filter(where e.position_id is null and w.state<>'failed') oldest_pending_at,
                max(w.updated_at) filter(where e.position_id is not null) last_success_at
            from (select p.id
            """+Eligibility.FROM+"""
            ) a left join search_work w on w.position_id=a.id and w.release_id=?
            left join semantic.embedding e on e.position_id=w.position_id and e.release_id=w.release_id and w.state='done'
            """,release));
        result.putAll(counts);
        long missing = (long)counts.get("eligible")-(long)counts.get("indexed");
        result.put("pending",missing-(long)counts.get("failed"));
        result.put("state",building?"building":missing==0?"ready":"partial");
    }

    /** Стабильный идентификатор порядка, чувствительный к условиям, но не к номеру страницы. */
    private static String snapshot(SearchQuery q,String version,String keys) {
        try {
            var bytes=JSON.writeValueAsBytes(List.of(q.mode(),q.query(),q.profile(),q.filters(),version,keys));
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.io.IOException | java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Сравнение в одном снимке. Для M3 отключаем F только внутри этой транзакции. */
    public Map<String,Object> compare(SearchQuery q,Map<String,String> baseline,String fingerprint,float[] vector) {
        return compare(q,baseline,fingerprint,vector,null);
    }

    Map<String,Object> compare(SearchQuery q,Map<String,String> baseline,String fingerprint,float[] vector,
                               Map<String,Object> reserved) {
        var comparison=new LinkedHashMap<String,Object>();
        var methods=new LinkedHashMap<String,Object>();
        var missing=new TreeSet<String>();
        if (baseline.isEmpty()) missing.add("M1");
        else {
            var params=new HashMap<>(q.filters());
            params.putAll(baseline);
            try {
                var catalog=new CatalogRepository(db,profiles).search(params);
                methods.put("M1",catalog.rows().stream().limit(10).map(p->Map.of(
                        "key","44:61:"+p.get("plan_number")+":"+p.get("version")+":"+p.get("ikz"),
                        "title",p.get("title"))).toList());
            } catch (IllegalArgumentException invalid) {
                throw new SearchFault(400,"invalid_baseline","Проверьте правила отбора.");
            }
        }
        try {
            if (vector==null) throw SearchFault.unavailable();
            for(String mode:List.of("semantic","hybrid")) {
                var query=new SearchQuery(mode,q.query(),q.profile(),q.filters(),1,"");
                var actual=reserved!=null && mode.equals("hybrid") ? reserved : find(query,fingerprint,vector);
                String method=actual.get("effectiveMode").toString();
                if (method.equals("M4")) methods.put("M3",top(find(query,fingerprint,vector,true,true,null)));
                methods.put(method,top(actual));
                describe(comparison,actual);
                if (!method.equals(actual.get("configuredMethod"))) missing.add(actual.get("configuredMethod").toString());
            }
        } catch (SearchFault offline) {
            missing.addAll(List.of("M2","M3"));
        }
        comparison.put("methods",methods);
        comparison.put("unavailable",missing);
        return comparison;
    }

    static void describe(Map<String,Object> comparison,Map<String,Object> actual) {
        for (String key:List.of("coverage","effectiveMode","configuredMethod","versions","fallbackReason"))
            comparison.put(key,actual.get(key));
    }

    static List<Map<String,String>> top(Map<String,Object> result) {
        var rows=JSON.valueToTree(result.get("items"));
        var items=new ArrayList<Map<String,String>>();
        for(var row:rows) {
            if (items.size()==10) break;
            items.add(Map.of("key",row.get("key").asText(),"title",row.at("/position/title").asText()));
        }
        return items;
    }

    public Map<String,Object> find(SearchQuery q, String fingerprint, float[] vector) {
        return find(q,fingerprint,vector,false,true,null);
    }

    Map<String,Object> reserve(SearchQuery q,String fingerprint,float[] vector,BoostInputs inputs) {
        return find(q,fingerprint,vector,false,false,inputs);
    }

    private Map<String,Object> find(SearchQuery q, String fingerprint, float[] vector,boolean formula,boolean checkSnapshot,BoostInputs inputs) {
        var index=status(fingerprint,null,true);
        if (index.get("version")==null) throw SearchFault.unavailable();
        var version=index.get("version").toString();
        var criteria=SelectionCriteria.build(q.filters(),profiles);
        var bind=criteria.bind();
        bind.put("release",UUID.fromString(version));
        bind.put("vector",Arrays.toString(vector));
        bind.put("offset",Rows.offset(q.page()));
        if (bind.containsKey("code")) db.execute("set local plan_cache_mode = force_custom_plan");
        // При полном сканировании L PostgreSQL иначе разбивает хеш векторов на дисковые
        // партии. Бюджет на один узел плана действует только в транзакции чтения.
        db.execute("set local work_mem = '32MB'");
        db.execute("set local jit = off");
        // Сводка и отпечаток связаны с той же полной сортировкой. Размножение строк
        // через коды и платежи исключено. Карточки читаем только для страницы.
        var hybrid = q.mode().equals("hybrid") ? new HybridRepository(extractor,q) : null;
        String extra = hybrid==null ? "" : "p.title,replace(lower(normalize(p.title,NFC)),'ё','е') folded,";
        String signals = hybrid==null ? "" : hybrid.signals(bind);
        var model=hybrid==null?null:FeedbackFactor.read(db,q.profile(),UUID.fromString(version));
        if (formula) model=new FeedbackFactor("M3","M3",null,0,null,null,0,0);
        boolean active=model!=null && model.active();
        String centers="";
        if (active) {
            bind.put("candidate",model.candidate());
            bind.put("alpha",model.alpha());
            centers=" join semantic.centroids c on c.candidate_id=:candidate ";
            signals+=FeedbackFactor.SIGNAL;
        } else signals+=",null::numeric as f ";
        String similarity="::numeric as s";
        String source="available";
        if (inputs!=null) {
            extra+="p.planned_year,v.plan_year,";
            centers=inputs.centers(bind);
            similarity=" as raw_s,a.planned_year,a.plan_year,"+inputs.distances();
            // M3 округляет numeric, модель обучена на исходном double precision.
            source="(select available.*,raw_s::numeric as s from available) signals";
        }
        String scoreSql = hybrid==null ? "round(100*s,6)" : HybridRepository.score(active);
        // У всех строк префикс 44:61, номер плана из 18 цифр и единственная текущая
        // версия на номер. Порядок ключа в C совпадает с (план, версия, ИКЗ).
        // OFFSET 0 оставляет расчёт сигналов до сортировки. Материализация
        // available нужна только двум потребителям, M3 и матрице CatBoost.
        String sql="""
            with allowed as materialized (
                select p.id,v.customer_id,p.amount,
            """+extra+Eligibility.KEY+" as key "+Eligibility.FROM+criteria.sql()+"""
            ), available as
            """+(inputs==null?"":"materialized")+"""
            (
                select a.id,a.key,a.customer_id,a.amount,w.updated_at,
                    greatest(0,least(1,1-(e.embedding <=> cast(:vector as vector))/2))
            """+similarity+signals+"""
                from allowed a join search_work w on w.release_id=:release and w.position_id=a.id and w.state='done'
                join semantic.embedding e using(release_id,position_id)
            """+centers+"""
            offset 0
            ), scored as (
                select *,
            """+scoreSql+"""
                    as score from
            """+source+"""
            ), ranked as materialized (
                select id,key,s,f,score,customer_id,amount,updated_at,
                    row_number() over(order by score desc,key collate "C") as rank
                from scored
            ), totals as (
                select max(updated_at) last_success_at, count(*) positions, count(distinct customer_id) customers, count(*)-count(amount) missing,
                    coalesce(sum(amount),0.00) total, (select count(*) from allowed) eligible,
                    (select count(*) from allowed a join search_work w on w.release_id=:release
                       and w.position_id=a.id and w.state='failed') failed,
                    encode(sha256(convert_to(coalesce(string_agg(key,',' order by rank),''),'UTF8')),'hex') keys
                from ranked
            )
            (select totals.*,page.id,page.key,page.rank,page.score,page.s,page.f
            """+(inputs==null?"":BoostInputs.EMPTY)+"""
            from totals left join
                (select * from ranked where rank>:offset and rank<=:offset+25) page on true order by page.rank)
            """;
        var hits=inputs==null ? named.queryForList(sql,bind) : inputs.read(named,sql,bind);
        var first=hits.getFirst();
        // Полная выдача без отбора уже содержит все счётчики индекса. При
        // неполном покрытии или фильтре отдельно считаем глобальную очередь.
        if (criteria.sql().isEmpty() && first.get("eligible").equals(first.get("positions"))) {
            index.put("state","ready");
            index.put("eligible",first.get("eligible"));
            index.put("indexed",first.get("positions"));
            index.put("failed",0L);
            index.put("pending",0L);
            index.put("lastSuccessAt",Rows.one(first).get("lastSuccessAt"));
        } else {
            addCounts(index,UUID.fromString(version),false);
        }
        String method = hybrid==null ? "semantic-1" : HybridRepository.VERSION;
        String signature = hybrid==null ? method : method+":"+ProfileRules.VERSION+":"+extractor.version()+":"+model;
        String hash=snapshot(q,version+":"+signature,(String)first.get("keys"));
        if (checkSnapshot && q.page()>1 && !hash.equals(q.snapshot()))
            throw new SearchFault(409,"snapshot_changed","Состав или порядок изменился. Откройте первую страницу.");
        var ids=hits.stream().map(m->m.get("id")).filter(Objects::nonNull).toList();
        var positions=new HashMap<Object,Map<String,Object>>();
        if (!ids.isEmpty()) named.queryForList("""
                select f.*,(select min(detected) from position_event where after_id=f.id) detected
                from position_facts f where id in (:ids)
                """,Map.of("ids",ids)).forEach(row->positions.put(row.get("id"),Rows.one(row)));
        var items=new ArrayList<Map<String,Object>>();
        for(var hit:hits) {
            if(hit.get("id")==null) continue;
            var item=new LinkedHashMap<String,Object>();
            var position=positions.get(hit.get("id"));
            item.put("position",position);
            item.put("key",hit.get("key"));
            item.put("rank",hit.get("rank"));
            int score=((BigDecimal)hit.get("score")).setScale(0,RoundingMode.HALF_UP).intValue();
            item.put("score",score);
            item.put("factors",hybrid!=null
                    ? hybrid.explain(position,(BigDecimal)hit.get("s"),(BigDecimal)hit.get("score"),model,(BigDecimal)hit.get("f"))
                    : List.of(Map.of("code","S","applicable",true,"contribution",score,
                    "explanation","Смысловая близость запроса к названию по E5","fragments",List.of(),"version",version)));
            item.put("feedback",null);
            item.put("contextToken",null);
            items.add(item);
        }
        return response(q,hash,items,first,index,fingerprint,method,model);
    }

    private Map<String,Object> response(SearchQuery q,String hash,List<Map<String,Object>> items,
                                               Map<String,Object> row,Map<String,Object> index,String fingerprint,String method,FeedbackFactor model) {
        long count=(long)row.get("positions"), eligible=(long)row.get("eligible"), failed=(long)row.get("failed");
        var versions=new LinkedHashMap<String,Object>();
        versions.put("encoder",fingerprint);
        versions.put("normalization","nfc-space-v1");
        versions.put("scoring",method);
        for (String key:List.of("dictionary","preferences","profileRevision","candidateId")) versions.put(key,null);
        boolean hybrid=q.mode().equals("hybrid");
        if (hybrid) {
            versions.put("dictionary",ProfileRules.VERSION);
            versions.put("preferences",extractor.version());
            versions.put("profileRevision",model.revision());
            versions.put("candidateId",model.candidate());
            versions.put("positiveCount",model.positives());
            versions.put("negativeCount",model.negatives());
        }
        var result=new LinkedHashMap<String,Object>();
        result.put("requestedMode",q.mode());
        result.put("configuredMethod",hybrid?model.configured():"M2");
        result.put("effectiveMode",hybrid?model.effective():"M2");
        result.put("fallbackReason",hybrid?model.fallback():null);
        result.put("versions",versions);
        result.put("capabilities",Map.of("feedback",false));
        result.put("snapshot",hash);
        result.put("page",q.page());
        result.put("pageSize",25);
        result.put("hasNext",count>25L*q.page());
        result.put("items",items);
        result.put("summary",Rows.one(Map.of("positions",count,"customers",row.get("customers"),
                "total",row.get("total"),"missing",row.get("missing"))));
        var coverage=new LinkedHashMap<>(index);
        coverage.put("index",index);
        coverage.put("eligible",eligible);
        coverage.put("indexed",count);
        coverage.put("failed",failed);
        coverage.put("pending",eligible-count-failed);
        result.put("coverage",coverage);
        result.put("warnings",count<eligible?List.of("Выдача неполная. Часть названий ещё не проиндексирована."):List.of());
        return result;
    }
}
