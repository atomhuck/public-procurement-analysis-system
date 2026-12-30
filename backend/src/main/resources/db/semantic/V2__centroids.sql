-- Только для схемы с установленным расширением. Для M5 центры запрещены.
create table semantic.centroids (
    candidate_id uuid primary key,
    method text not null check(method in ('M4','M6')),
    positive public.vector(384) not null,
    negative public.vector(384) not null,
    positive_count integer not null check(positive_count>=10),
    negative_count integer not null check(negative_count>=10),
    foreign key(candidate_id,method) references public.model_candidate(id,method),
    check(abs(public.vector_norm(positive)-1)<=0.0001),
    check(abs(public.vector_norm(negative)-1)<=0.0001),
    check(public.l2_distance(positive,negative)>0.000001)
);
grant select,insert on semantic.centroids to procurement_app;
