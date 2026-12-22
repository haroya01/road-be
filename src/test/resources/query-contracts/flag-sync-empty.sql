select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select pf1_0.id,pf1_0.station,pf1_0.title,fr1_0.expires_day,pf1_0.author,case when fr1_0.opened_day is not null then pf1_0.body end,pf1_0.photo_hash is not null from flag_receipts fr1_0 join people_flags pf1_0 on pf1_0.id=fr1_0.flag where fr1_0.viewer=? and fr1_0.hidden=false and (fr1_0.opened_day is not null or fr1_0.expires_day>?) and pf1_0.moderation_hidden=false and 1=1 order by fr1_0.day desc,fr1_0.flag desc
select d1_0.id,d1_0.nickname,d1_0.mark,d1_0.moderation_hidden from devices d1_0 where d1_0.id in (?,?)
select pf1_0.id,pf1_0.author,pf1_0.body,pf1_0.created_at,pf1_0.moderation_hidden,pf1_0.photo_hash,pf1_0.request_hash,pf1_0.station,pf1_0.title from people_flags pf1_0 where pf1_0.author=? and pf1_0.moderation_hidden=false order by pf1_0.id desc
select fr1_0.flag,fr1_0.opened_day,count(*) from people_flags pf1_0 join flag_receipts fr1_0 on fr1_0.flag=pf1_0.id where pf1_0.author=? and pf1_0.moderation_hidden=false and fr1_0.opened_day is not null group by fr1_0.flag,fr1_0.opened_day order by fr1_0.opened_day desc
