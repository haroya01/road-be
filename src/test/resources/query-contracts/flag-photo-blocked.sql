select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select fp1_0.object_key from flag_photos fp1_0 join people_flags pf1_0 on pf1_0.id=fp1_0.flag where fp1_0.flag=? and pf1_0.moderation_hidden=false and pf1_0.author not in (?) and (pf1_0.author=? or exists(select 1 from flag_receipts fr1_0 where fr1_0.viewer=? and fr1_0.flag=fp1_0.flag and fr1_0.opened_day is not null and fr1_0.hidden=false))
