package ru.sfedu.procurement.search.ranking;

import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Считывается в том же снимке, что баллы. Отсутствие нужной пары центров оставляет H0. */
public record FeedbackFactor(String configured, String effective, String fallback,
                             long revision, UUID candidate, BigDecimal alpha, int positives, int negatives) {
    public static final String SIGNAL="""
            ,greatest(0,least(1,0.5+((e.embedding <=> c.negative)-(e.embedding <=> c.positive))/4))::numeric as f
            """;

    public boolean active() { return candidate!=null; }

    public static FeedbackFactor read(JdbcTemplate db,String profile,UUID release) {
        if (profile.isEmpty()) return new FeedbackFactor("M3","M3","no_profile",0,null,null,0,0);
        return db.queryForObject("""
                select a.revision,m.id,m.method,m.alpha,c.positive_count,c.negative_count
                from model_activation a left join model_candidate m on m.id=a.candidate_id
                left join semantic.centroids c on c.candidate_id=m.id and m.method='M4'
                    and m.scoring='hybrid-1' and m.release_id=? and m.state='active'
                    and exists(select from experiment_report r where r.candidate_id=m.id and r.approved)
                where a.profile=?
                """,(rs,n)->{
            long revision=rs.getLong("revision");
            String method=rs.getString("method");
            if (method==null) return new FeedbackFactor("M3","M3","no_active_model",revision,null,null,0,0);
            if (rs.getObject("positive_count")==null)
                return new FeedbackFactor(method,"M3","model_unavailable",revision,null,null,0,0);
            return new FeedbackFactor(method,"M4",null,revision,rs.getObject("id",UUID.class),
                    rs.getBigDecimal("alpha"),rs.getInt("positive_count"),rs.getInt("negative_count"));
        },release,profile);
    }
}
