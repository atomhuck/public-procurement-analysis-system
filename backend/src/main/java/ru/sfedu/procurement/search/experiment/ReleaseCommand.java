package ru.sfedu.procurement.search.experiment;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import ru.sfedu.procurement.search.query.SearchFault;

/** Из CLI доступна только проверка. Внутренний переход вызывается из транзакции подтверждения владельца. */
public class ReleaseCommand {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;

    public ReleaseCommand(JdbcTemplate db,TransactionTemplate tx) {
        this.db=db;
        this.tx=tx;
    }

    public static void preview(Map<String,String> env) {
        preview(ru.sfedu.procurement.search.index.IndexCommand.database(env),env);
    }

    /** Проверяем последнюю применявшуюся версию или точное совпадение отпечатка, без записи. */
    public static boolean preview(JdbcTemplate db,Map<String,String> env) {
        var tx=new TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(db.getDataSource()));
        tx.setReadOnly(true);
        var command=new ReleaseCommand(db,tx);
        String profile=env.get("MODEL_PROFILE");
        boolean rollback="rollback".equals(env.get("MODEL_ACTION"));
        String condition=rollback ? "c.id=(select previous_id from activation_event where profile=c.profile order by revision desc limit 1)"
                : "c.artifact_hash=?";
        Object[] args=rollback?new Object[]{profile}:new Object[]{profile,env.get("MODEL_HASH")};
        var rows=db.queryForList("""
                select c.id,c.artifact_hash,r.digest from model_candidate c join experiment_report r on r.candidate_id=c.id
                where c.profile=? and
                """+condition,args);
        try {
            require(rows.size()==1);
            var row=rows.getFirst();
            command.check(profile,Long.parseLong(env.get("MODEL_REVISION")),(UUID)row.get("id"),
                    (String)row.get("artifact_hash"),(String)row.get("digest"),rollback?"rollback":"activate");
            System.out.println("dry-run: eligible");
            return true;
        } catch (SearchFault denied) {
            System.out.println("dry-run: denied");
            return false;
        }
    }

    private static void require(boolean valid) {
        if (!valid) throw new SearchFault(409,"promotion_denied","Состояние версии или отчёта изменилось.");
    }

    private record Target(UUID previous,UUID release) {}

    private Target validate(String profile,long revision,UUID candidate,String hash,String report,String action,boolean lock) {
        require(Set.of("activate","disable","rollback").contains(action));
        var pointers=db.queryForList("select candidate_id,revision from model_activation where profile=?"+
                (lock?" for update":""),profile);
        require(!pointers.isEmpty() && revision==(long)pointers.getFirst().get("revision"));
        var previous=(UUID)pointers.getFirst().get("candidate_id");
        if ("disable".equals(action)) {
            require(previous!=null && candidate==null);
            return new Target(previous,null);
        }
        String state="rollback".equals(action)?"retired":"ready";
        var rows=db.queryForList("""
                select c.release_id from model_candidate c
                join learning_dataset d on d.id=c.dataset_id and d.origin='expert'
                join search_release r on r.id=c.release_id and r.state='active'
                join experiment_report e on e.candidate_id=c.id and e.approved and e.digest=?
                left join semantic.centroids v on v.candidate_id=c.id
                where c.id=? and c.profile=? and c.artifact_hash=?
                 and (c.method='M4' and v.candidate_id is not null or
                      (c.method='M5' or c.method='M6' and v.candidate_id is not null) and
                      exists(select from model_bundle b join model_decision z on z.candidate_id=b.candidate_id
                          where b.candidate_id=c.id and b.artifact_hash=c.artifact_hash
                            and z.report_id=e.id and z.result='ready'))
                 and c.scoring='hybrid-1' and c.state=?
                 and (c.state='ready' or exists(select from activation_event a
                    where a.candidate_id=c.id and a.profile=c.profile and a.report_hash=e.digest))
                """+(lock?" for update of c":""),report,candidate,profile,hash,state);
        require(rows.size()==1);
        return new Target(previous,(UUID)rows.getFirst().get("release_id"));
    }

    public void check(String profile,long revision,UUID candidate,String hash,String report,String action) {
        tx.executeWithoutResult(status->validate(profile,revision,candidate,hash,report,action,false));
    }

    /** Не публикуется как сетевой или командный обработчик. */
    public void transition(String profile,long revision,UUID candidate,String hash,String report,String action) {
        tx.executeWithoutResult(status->{
            db.execute("select pg_advisory_xact_lock(610048)");
            var target=validate(profile,revision,candidate,hash,report,action,true);
            if (target.previous()!=null)
                db.update("update model_candidate set state='retired' where id=?",target.previous());
            if (candidate!=null)
                db.update("update model_candidate set state='active' where id=?",candidate);
            db.update("""
                    update model_activation set candidate_id=?,release_id=coalesce(?,release_id),
                        revision=revision+1 where profile=?
                    """,candidate,target.release(),profile);
            db.update("""
                    insert into activation_event(profile,revision,previous_id,candidate_id,report_hash,action)
                    values(?,?,?,?,?,?)
                    """,profile,revision+1,target.previous(),candidate,report,action);
        });
    }
}
