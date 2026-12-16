begin;

alter table public.profiles add column must_change_password boolean not null default false;

create function diary_private.sync_password_reset() returns trigger
language plpgsql security definer set search_path = '' as $$
declare
  reset_id text := new.raw_app_meta_data->>'diary_password_reset';
begin
  if reset_id is distinct from old.raw_app_meta_data->>'diary_password_reset' then
    update public.profiles set must_change_password = (reset_id is not null) where id = new.id;
  elsif new.encrypted_password is distinct from old.encrypted_password and reset_id is not null then
    new.raw_app_meta_data := new.raw_app_meta_data - 'diary_password_reset';
    update public.profiles set must_change_password = false where id = new.id;
  end if;
  return new;
end
$$;

create trigger diary_sync_password_reset
before update of encrypted_password, raw_app_meta_data on auth.users
for each row execute function diary_private.sync_password_reset();

create or replace function diary_private.role_of_user() returns public.diary_role
language sql stable security definer set search_path = '' as $$
  select p.role from public.profiles p
  where p.id = auth.uid() and p.active and not p.must_change_password
$$;

commit;
