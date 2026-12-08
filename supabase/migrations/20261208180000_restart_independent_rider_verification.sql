-- A Dojah session can fail before it sends a webhook. Let the rider explicitly
-- start a fresh session without deleting their account or accepting an old result.
create function public.restart_independent_rider_verification(p_phone text)
returns text language plpgsql security definer set search_path=pg_catalog,public,auth,extensions as $$
declare v_user uuid:=auth.uid();v_reference text;
begin
  if v_user is null or auth.role()<>'authenticated' or not exists(
    select 1 from auth.users u where u.id=v_user and u.email_confirmed_at is not null
      and u.raw_user_meta_data->>'account_kind'='independent_rider') then
    raise insufficient_privilege using message='Confirm your independent rider email first';
  end if;
  if p_phone !~ '^\+?[0-9]{10,15}$' then
    raise check_violation using message='Enter a valid phone number';
  end if;
  if exists(select 1 from public.company_riders where independent_user_id=v_user and status='approved') then
    raise unique_violation using message='Rider account is already active';
  end if;
  if exists(select 1 from public.independent_rider_verifications
      where user_id=v_user and status='pending' and created_at>now()-interval '30 seconds') then
    raise check_violation using message='Wait 30 seconds before starting again';
  end if;
  v_reference:='KWP-RIDER-'||extensions.gen_random_uuid()::text;
  insert into public.independent_rider_verifications(user_id,reference_id,phone)
    values(v_user,v_reference,p_phone)
    on conflict(user_id) do update set reference_id=excluded.reference_id,phone=excluded.phone,
      status='pending',failure_reason=null,created_at=now(),reviewed_at=null;
  return v_reference;
end $$;
revoke all on function public.restart_independent_rider_verification(text) from public,anon;
grant execute on function public.restart_independent_rider_verification(text) to authenticated;
