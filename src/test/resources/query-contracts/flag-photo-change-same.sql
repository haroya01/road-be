select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select pf1_0.id,pf1_0.author,pf1_0.body,pf1_0.created_at,pf1_0.moderation_hidden,pf1_0.photo_hash,pf1_0.request_hash,pf1_0.sky_label,pf1_0.effect,pf1_0.night,pf1_0.intensity,pf1_0.credit,pf1_0.stamped,pf1_0.station,pf1_0.title,pf1_0.written_at from people_flags pf1_0 where pf1_0.id=? and pf1_0.author=? and pf1_0.moderation_hidden=false for update of pf1_0
select pf1_0.id from people_flags pf1_0 where pf1_0.id=? and (exists(select 1 from flag_receipts fr1_0 where fr1_0.flag=pf1_0.id and fr1_0.reported_opened=true and fr1_0.opened_day is not null) or exists(select 1 from flag_hides fh1_0 where fh1_0.flag=pf1_0.id and fh1_0.reported=true))
