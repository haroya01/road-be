select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select fd1_0.last_day from flag_days fd1_0 where fd1_0.viewer=?
insert into flag_days (last_day,viewer) values (?,?)
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select fd1_0.last_day from flag_days fd1_0 where fd1_0.viewer=?
update flag_days fd1_0 set last_day=? where fd1_0.viewer=? and fd1_0.last_day<?
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select fr1_0.flag,pf1_0.station,fr1_0.expires_day,fr1_0.opened_day from flag_receipts fr1_0 join people_flags pf1_0 on pf1_0.id=fr1_0.flag where fr1_0.viewer=? union all select fh1_0.flag,null,0,null from flag_hides fh1_0 where fh1_0.viewer=?
select c1_0.c0,s1_0.c0,c1_0.c1 from (select distinct pf1_0.station from people_flags pf1_0) s1_0(c0) join lateral (select pf2_0.id,pf2_0.author from people_flags pf2_0 where pf2_0.station=s1_0.c0 and pf2_0.moderation_hidden=false and pf2_0.author not in (?) and pf2_0.id not in (?) order by pf2_0.station desc,pf2_0.id desc limit 32) c1_0(c0,c1) on true where s1_0.c0 not in (?)
insert into flag_receipts(viewer,flag,day,slot,received_at,expires_day) select ?,pf1_0.id,?,?,?,? from people_flags pf1_0 where pf1_0.id=? and pf1_0.moderation_hidden=false
insert into flag_receipts(viewer,flag,day,slot,received_at,expires_day) select ?,pf1_0.id,?,?,?,? from people_flags pf1_0 where pf1_0.id=? and pf1_0.moderation_hidden=false
insert into flag_receipts(viewer,flag,day,slot,received_at,expires_day) select ?,pf1_0.id,?,?,?,? from people_flags pf1_0 where pf1_0.id=? and pf1_0.moderation_hidden=false
select fr1_0.flag,pf1_0.station,fr1_0.received_at from flag_receipts fr1_0 join people_flags pf1_0 on pf1_0.id=fr1_0.flag where fr1_0.viewer=? and fr1_0.hidden=false and fr1_0.opened_day is null and fr1_0.expires_day>? and pf1_0.moderation_hidden=false and 1=1
update flag_receipts fr1_0 set opened_day=? where fr1_0.viewer=? and fr1_0.flag in (?) and fr1_0.hidden=false and fr1_0.opened_day is null and fr1_0.expires_day>? and exists(select * from (select 1 from people_flags pf1_0 where pf1_0.id=fr1_0.flag and pf1_0.moderation_hidden=false) _sub_)
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select pf1_0.id,pf1_0.station,pf1_0.title,fr1_0.expires_day,pf1_0.author,case when fr1_0.opened_day is not null then pf1_0.body end,pf1_0.photo_hash is not null from flag_receipts fr1_0 join people_flags pf1_0 on pf1_0.id=fr1_0.flag where fr1_0.viewer=? and fr1_0.hidden=false and (fr1_0.opened_day is not null or fr1_0.expires_day>?) and pf1_0.moderation_hidden=false and 1=1 order by fr1_0.day desc,fr1_0.flag desc
select d1_0.id,d1_0.nickname,d1_0.mark,d1_0.moderation_hidden from devices d1_0 where d1_0.id in (?,?)
select pf1_0.id,pf1_0.author,pf1_0.body,pf1_0.created_at,pf1_0.moderation_hidden,pf1_0.photo_hash,pf1_0.request_hash,pf1_0.sky_label,pf1_0.effect,pf1_0.night,pf1_0.intensity,pf1_0.credit,pf1_0.stamped,pf1_0.station,pf1_0.title,pf1_0.written_at from people_flags pf1_0 where pf1_0.author=? and pf1_0.moderation_hidden=false order by pf1_0.id desc
select fr1_0.flag,fr1_0.opened_day,count(*) from people_flags pf1_0 join flag_receipts fr1_0 on fr1_0.flag=pf1_0.id where pf1_0.author=? and pf1_0.moderation_hidden=false and fr1_0.opened_day is not null group by fr1_0.flag,fr1_0.opened_day order by fr1_0.opened_day desc
