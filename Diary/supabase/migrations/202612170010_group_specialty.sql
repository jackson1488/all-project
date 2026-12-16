begin;

alter table public.groups
  add column specialty text,
  add constraint groups_specialty_length
    check (specialty is null or length(trim(specialty)) between 1 and 120);

commit;
