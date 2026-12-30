-- Расширение в public и схему semantic заранее создаёт администратор.
-- История Flyway этой схемы независима от ядра. Координаты относятся ровно
-- к одному заданию, включая контрольную сумму входа и релиз энкодера.
create table semantic.embedding (
    release_id uuid not null,
    position_id bigint not null,
    input_hash text not null,
    embedding public.vector(384) not null,
    tokens integer not null check (tokens between 1 and 512),
    truncated boolean not null,
    primary key (release_id, position_id),
    foreign key (release_id, position_id, input_hash)
        references public.search_work (release_id, position_id, input_hash) on delete cascade,
    -- Тип vector отвергает NaN и бесконечности. Нулевые координаты всех
    -- измерений и ненормированные векторы нарушают косинусную шкалу.
    check (abs(public.vector_norm(embedding) - 1) <= 0.0001)
);

grant usage on schema semantic to procurement_app;
grant select,insert,update,delete on semantic.embedding to procurement_app;
