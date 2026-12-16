-- Префікс номера послуги в типі послуги: номер нової послуги — префікс + порядковий номер у проєкті й типі
-- (BH-001). Наявним типам — з коду: кілька слів — перші літери (drill_hole → DH), одне — перші 4 літери.
alter table service_type no force row level security;

alter table service_type add column number_prefix text;
update service_type
set number_prefix = case
        when position('_' in code) > 0
            then upper((select string_agg(left(part, 1), '') from unnest(string_to_array(code, '_')) as part where part <> ''))
        else upper(left(code, 4))
    end;
alter table service_type alter column number_prefix set not null;

alter table service_type force row level security;
