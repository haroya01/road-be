select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select b1_0.blocked from blocks b1_0 where b1_0.blocker=? union all select b2_0.blocker from blocks b2_0 where b2_0.blocked=?
select fp1_0.object_key from flag_photos fp1_0 join people_flags pf1_0 on pf1_0.id=fp1_0.flag where fp1_0.flag=? and pf1_0.moderation_hidden=false and pf1_0.author not in (?) and not exists(select 1 from flag_receipts fr1_0 where fr1_0.flag=pf1_0.id and fr1_0.viewer=? and fr1_0.hidden=true) and not exists(select 1 from flag_hides fh1_0 where fh1_0.flag=pf1_0.id and fh1_0.viewer=?)
