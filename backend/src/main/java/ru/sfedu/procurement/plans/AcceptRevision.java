package ru.sfedu.procurement.plans;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

/** Единственная точка публикации. Вызывает наблюдателей до подтверждения доставки. */
@Service
public class AcceptRevision {
    /** Архив не участвует в рассылке даже при явном согласии на первичный сбор. */
    public enum Origin { LIVE, ARCHIVE, QUARANTINE }
    public enum Publication { ARCHIVE, INITIAL, MONITORING }
    public interface Listener {
        void published(PlanSnapshot s,Integer previous,long sequence,Publication mode);
    }
    public record Decision(String outcome,String note) {}
    private final JdbcTemplate db;
    private final List<Listener> listeners;
    public AcceptRevision(JdbcTemplate db,List<Listener> listeners) {
        this.db=db;
        this.listeners=listeners;
    }
    public Decision apply(PlanSnapshot s, PlanStore.Evidence evidence,long sequence,Origin origin) {
        var state=RevisionState.observe(db,s.planNumber(),s.revision());
        if (state.year()!=null && state.year()!=s.planYear()) throw new IllegalArgumentException("YEAR");
        if (state.customer()!=null && !Boolean.TRUE.equals(db.queryForObject(
                "select exists(select from customer_alias where alias_key=? and customer_id=?)",
                Boolean.class,s.customer().key(),state.customer()))) throw new IllegalArgumentException("CUSTOMER");
        var old=db.queryForList("""
                select canonical_digest,published from plan_version where plan_number=? and version=?
                """,s.planNumber(),s.revision());
        if (old.isEmpty() && state.supersedes(s.revision())) return new Decision("superseded","Замечена более новая редакция");
        var owner=PlanIdentity.resolve(db,s.customer().key());
        String hash=CanonicalSnapshot.digest(s,owner.key());
        if (!old.isEmpty()) {
            var v=old.getFirst();
            if (!hash.equals(v.get("canonical_digest"))) return new Decision("conflict","Сведения в той же редакции расходятся");
            boolean same=Objects.toString(v.get("published")).equals(Objects.toString(s.publishedDate()));
            return new Decision("duplicate",same?"Редакция уже принята":"Отличается дата публикации");
        }
        // Не позволяем пустой редакции автоматически убрать ранее известные строки.
        if(s.positions().isEmpty() && state.current()!=null && db.queryForObject(
                "select exists(select from position where plan_number=? and version=?)",
                Boolean.class,s.planNumber(),state.current()))
            return new Decision("conflict","Пустая редакция после непустой. Требуется сверка с ЕИС");
        new PlanStore(db).insert(s,owner,hash,evidence);
        db.update("insert into monitor_scope(plan_year) values (?) on conflict do nothing",s.planYear());
        boolean ready=db.queryForObject("select state='ready' from monitor_scope where plan_year=?",Boolean.class,s.planYear());
        // Отложенная форма требует явного согласия даже после закрытия годового обхода.
        var mode=switch(origin) {
            case ARCHIVE -> Publication.ARCHIVE;
            case QUARANTINE -> Publication.INITIAL;
            case LIVE -> ready ? Publication.MONITORING : Publication.INITIAL;
        };
        for (var listener:listeners) listener.published(s,state.current(),sequence,mode);
        return new Decision("applied",state.current()==null?"added":"updated");
    }
}
