-- Вид обсягу коду операції (2026-12-12): прапорець «Буріння» узагальнено.
-- 1. Код: volume_kind (none / interval / quantity / items), одиниця введення, поля рядка журналу.
--    DRL (drilling) у всіх компаніях → «інтервал, м» з полями «Типорозмір» і «Керн».
-- 2. Тип послуги: одиниці га, л, галон; «обсяг за договором» (у базовій одиниці розмірності) —
--    у типі (за замовчуванням) і в послузі (перекриває тип).
-- 3. Таблиця інтервалів → загальна таблиця обсягу рядка (shift_report_volume): quantity — у базовій
--    одиниці (м, м², л, шт), глибини — лише для інтервалу, типорозмір і керн — у fields.

-- Міграцію виконує власник схеми: на час перенесення FORCE RLS знято
alter table activity_code no force row level security;
alter table shift_report_interval no force row level security;

alter table activity_code
    add column volume_kind text  not null default 'none'
        check (volume_kind in ('none', 'interval', 'quantity', 'items')),
    add column unit        text check (unit in ('m', 'm2', 'ha', 'l', 'm3', 'gal', 'pcs')),
    add column line_fields jsonb not null default '[]';

update activity_code
set volume_kind = 'interval',
    unit        = 'm',
    line_fields = '[{"key": "coreSize", "label": {"en": "Core size", "uk": "Типорозмір", "pt": "Diâmetro"}, "type": "string"},
                    {"key": "coreLength", "label": {"en": "Core length", "uk": "Керн", "pt": "Testemunho"}, "type": "number",
                     "unit": "m", "min": 0}]'
where drilling;

alter table activity_code drop column drilling;
alter table activity_code
    add constraint activity_code_volume_unit
        check ((volume_kind = 'none') = (unit is null) and (volume_kind <> 'interval' or unit = 'm'));

alter table service_type drop constraint service_type_unit_check;
alter table service_type
    add constraint service_type_unit_check check (unit in ('m', 'm2', 'ha', 'l', 'm3', 'gal', 'pcs', 'order', 'h')),
    add column contract_quantity numeric(20, 6) check (contract_quantity > 0);
alter table service add column contract_quantity numeric(20, 6) check (contract_quantity > 0);

alter table shift_report_interval rename to shift_report_volume;
alter index shift_report_interval_service_idx rename to shift_report_volume_service_idx;
alter index shift_report_interval_time_uq rename to shift_report_volume_time_uq;
alter table shift_report_volume
    add column kind     text           not null default 'interval' check (kind in ('interval', 'quantity')),
    add column quantity numeric(20, 6),
    add column fields   jsonb          not null default '{}';

update shift_report_volume
set quantity = depth_to - depth_from,
    fields   = jsonb_strip_nulls(jsonb_build_object('coreSize', core_size, 'coreLength', core_length));

alter table shift_report_volume drop constraint shift_report_interval_depth;
alter table shift_report_volume
    alter column quantity set not null,
    alter column kind drop default,
    alter column depth_from drop not null,
    alter column depth_to drop not null,
    drop column core_size,
    drop column core_length,
    add constraint shift_report_volume_kind check (
        (kind = 'interval' and depth_from is not null and depth_to > depth_from)
            or (kind = 'quantity' and depth_from is null and depth_to is null and quantity > 0));

alter table activity_code force row level security;
alter table shift_report_volume force row level security;
