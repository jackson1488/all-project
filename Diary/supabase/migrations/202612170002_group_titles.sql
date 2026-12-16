begin;

alter table public.groups
  add column title text check (title is null or length(trim(title)) between 1 and 80);

commit;
