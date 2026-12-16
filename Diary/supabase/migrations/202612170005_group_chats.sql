begin;

alter table public.messages
  add column file_path text,
  add column file_name text,
  drop constraint if exists messages_body_check;
alter table public.messages add constraint diary_direct_message_content check (
  length(trim(body)) <= 4000
  and (length(trim(body)) > 0 or (file_path is not null and file_name is not null))
  and ((file_path is null and file_name is null) or
    (file_path is not null and file_name is not null and file_path = 'direct/' || conversation_id || '/' || sender_id || '/' || id and length(file_name) between 1 and 180))
);

create table public.group_messages (
  id uuid primary key default gen_random_uuid(),
  group_id uuid not null references public.groups(id) on delete cascade,
  sender_id uuid not null references public.profiles(id),
  body text not null default '',
  sent_at timestamptz not null default now(),
  file_path text,
  file_name text,
  constraint diary_group_message_content check (
    length(trim(body)) <= 4000
    and (length(trim(body)) > 0 or (file_path is not null and file_name is not null))
    and ((file_path is null and file_name is null) or
      (file_path is not null and file_name is not null and file_path = 'group/' || group_id || '/' || sender_id || '/' || id and length(file_name) between 1 and 180))
  )
);
create index group_messages_sender_idx on public.group_messages(sender_id);
create index group_messages_group_time_idx on public.group_messages(group_id,sent_at,id);
alter table public.group_messages enable row level security;
revoke all on public.group_messages from anon, authenticated;
grant select on public.group_messages to authenticated;
grant insert(id,group_id,sender_id,body,file_path,file_name) on public.group_messages to authenticated;
grant insert(file_path,file_name) on public.messages to authenticated;
create policy group_messages_read on public.group_messages for select to authenticated
using (diary_private.reads_group(group_id));
create policy group_messages_insert on public.group_messages for insert to authenticated
with check (sender_id = (select auth.uid()) and diary_private.reads_group(group_id));

insert into storage.buckets(id,name,public,file_size_limit,allowed_mime_types)
values ('diary-documents','diary-documents',false,8388608,array[
  'application/pdf','text/plain','image/jpeg','image/png',
  'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  'application/vnd.openxmlformats-officedocument.presentationml.presentation'
]) on conflict(id) do nothing;

create function diary_private.can_use_chat_file(path text, uploading boolean) returns boolean
language sql stable security definer set search_path = '' as $$
  select case when path ~ '^(direct|group)(/[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}){3}$' then
    (not uploading or split_part(path,'/',3) = auth.uid()::text)
    and case split_part(path,'/',1)
      when 'direct' then (not uploading and diary_private.is_admin()) or
        diary_private.chat_member(split_part(path,'/',2)::uuid)
      else diary_private.reads_group(split_part(path,'/',2)::uuid)
    end
  else false end
$$;

create or replace function diary_private.profile_visible(target uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select auth.uid() = target or diary_private.is_admin() or (
    diary_private.role_of_user() is not null and (
      exists (select 1 from public.conversations c where
        (c.teacher_id = target and c.other_id = auth.uid()) or
        (c.other_id = target and c.teacher_id = auth.uid()))
      or exists (select 1 from public.assignments a where a.teacher_id = target and diary_private.reads_group(a.group_id))
      or exists (select 1 from public.group_messages m where m.sender_id = target and diary_private.reads_group(m.group_id))
    )
  )
$$;

create policy diary_documents_read on storage.objects for select to authenticated using (
  bucket_id='diary-documents' and diary_private.can_use_chat_file(name,false)
);
create policy diary_documents_insert on storage.objects for insert to authenticated with check (
  bucket_id='diary-documents' and diary_private.can_use_chat_file(name,true)
);

alter publication supabase_realtime add table public.group_messages;

commit;
