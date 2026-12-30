select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select fd1_0.last_day from flag_days fd1_0 where fd1_0.viewer=?
insert into flag_days (last_day,viewer) values (?,?)
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select fr1_0.flag,pf1_0.station,fr1_0.expires_day,fr1_0.opened_day from flag_receipts fr1_0 join people_flags pf1_0 on pf1_0.id=fr1_0.flag where fr1_0.viewer=? union all select fh1_0.flag,null,0,null from flag_hides fh1_0 where fh1_0.viewer=?
select c1_0.c0,s1_0.c0,c1_0.c1 from (select distinct pf1_0.station from people_flags pf1_0) s1_0(c0) join lateral (select pf2_0.id,pf2_0.author from people_flags pf2_0 where pf2_0.station=s1_0.c0 and pf2_0.moderation_hidden=false and pf2_0.author not in (?) and 1=1 order by pf2_0.station desc,pf2_0.id desc limit 32) c1_0(c0,c1) on true where 1=1
insert into flag_receipts(viewer,flag,day,slot,received_at,expires_day) select ?,pf1_0.id,?,?,?,? from people_flags pf1_0 where pf1_0.id=? and pf1_0.moderation_hidden=false
insert into flag_receipts(viewer,flag,day,slot,received_at,expires_day) select ?,pf1_0.id,?,?,?,? from people_flags pf1_0 where pf1_0.id=? and pf1_0.moderation_hidden=false
insert into flag_receipts(viewer,flag,day,slot,received_at,expires_day) select ?,pf1_0.id,?,?,?,? from people_flags pf1_0 where pf1_0.id=? and pf1_0.moderation_hidden=false
select fr1_0.flag,pf1_0.station,fr1_0.received_at from flag_receipts fr1_0 join people_flags pf1_0 on pf1_0.id=fr1_0.flag where fr1_0.viewer=? and fr1_0.hidden=false and fr1_0.opened_day is null and fr1_0.expires_day>? and pf1_0.moderation_hidden=false and 1=1
