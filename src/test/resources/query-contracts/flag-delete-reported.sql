select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select pf1_0.id from people_flags pf1_0 where pf1_0.id=? and pf1_0.author=? and pf1_0.moderation_hidden=false for update of pf1_0
select pf1_0.id,case when (exists(select 1 from flag_receipts fr1_0 where fr1_0.flag=pf1_0.id and fr1_0.reported_opened=true and fr1_0.opened_day is not null) or exists(select 1 from flag_hides fh1_0 where fh1_0.flag=pf1_0.id and fh1_0.reported=true)) then concat(pf1_0.title,?,pf1_0.body) else pf1_0.title end,fp1_0.object_key,(exists(select 1 from flag_receipts fr2_0 where fr2_0.flag=pf1_0.id and fr2_0.reported_opened=true and fr2_0.opened_day is not null) or exists(select 1 from flag_hides fh2_0 where fh2_0.flag=pf1_0.id and fh2_0.reported=true)) from people_flags pf1_0 left join flag_photos fp1_0 on fp1_0.flag=pf1_0.id where pf1_0.id=? order by pf1_0.id for update of pf1_0
select mc1_0.target,mc1_0.case_number from moderation_cases mc1_0 where mc1_0.kind=? and mc1_0.target in (?) order by mc1_0.case_number for update of mc1_0
update moderation_cases mc1_0 set version=(mc1_0.version+1) where mc1_0.case_number in (?)
insert into case_evidence(case_number,position,body,object_key,archived_at) values (?,?,?,?,?)
delete fr1_0 from flag_receipts fr1_0 where fr1_0.flag=?
delete fp1_0 from flag_photos fp1_0 where fp1_0.flag=?
delete pf1_0 from people_flags pf1_0 where pf1_0.id=?
