begin;

alter table public.messages add column read_at timestamptz;
alter table public.group_messages add column read_at timestamptz;

create function public.mark_chat_read(target_id uuid, group_chat boolean)
returns void
language plpgsql
security definer
set search_path = ''
as $$
begin
  if auth.uid() is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;

  if group_chat then
    if not diary_private.reads_group(target_id) then
      raise exception 'Chat unavailable' using errcode = '42501';
    end if;
    update public.group_messages
    set read_at = now()
    where group_id = target_id and sender_id <> auth.uid() and read_at is null;
  else
    if not (diary_private.chat_member(target_id) or diary_private.is_admin()) then
      raise exception 'Chat unavailable' using errcode = '42501';
    end if;
    update public.messages
    set read_at = now()
    where conversation_id = target_id and sender_id <> auth.uid() and read_at is null;
  end if;
end
$$;

revoke all on function public.mark_chat_read(uuid, boolean) from public, anon;
grant execute on function public.mark_chat_read(uuid, boolean) to authenticated;

commit;
