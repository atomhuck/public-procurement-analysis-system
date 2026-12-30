package ru.sfedu.procurement.catalog;

/**
 * Общий источник только для текущих выборок. Приём, история и старые редакции
 * сравниваются отдельно, иначе пропадут основания для уведомления об отмене.
 */
public final class Eligibility {
    private Eligibility() {}

    public static final String FROM = " " + """
             from position p join plan a on a.number=p.plan_number and a.current_version=p.version
             join plan_version v on v.plan_number=p.plan_number and v.version=p.version
             where a.law='44' and v.region='61' and not a.stale
               and p.kind='ordinary' and p.cancelled is not true
             """;

    /** Строковый ключ с ведущими нулями не зависит от локальных номеров базы. */
    public static final String KEY = "concat_ws(':',a.law,v.region,p.plan_number,p.version,p.ikz)";
}
