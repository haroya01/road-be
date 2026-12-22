select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select fd1_0.last_day from flag_days fd1_0 where fd1_0.viewer=?
select fr1_0.slot,pf1_0.station from flag_receipts fr1_0 join people_flags pf1_0 on pf1_0.id=fr1_0.flag where fr1_0.viewer=? and fr1_0.day=?
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select fr1_0.flag,pf1_0.station,fr1_0.received_at from flag_receipts fr1_0 join people_flags pf1_0 on pf1_0.id=fr1_0.flag where fr1_0.viewer=? and fr1_0.hidden=false and fr1_0.opened_day is null and fr1_0.expires_day>? and pf1_0.moderation_hidden=false and 1=1
