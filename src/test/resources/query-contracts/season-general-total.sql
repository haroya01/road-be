select d1_0.id,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select ats1_0.all_time_stations from all_time_scores ats1_0 where ats1_0.all_time_stations>0 and not exists(select 1 from ranking_exclusions re1_0 where re1_0.device=ats1_0.device) order by ats1_0.all_time_stations desc,ats1_0.device limit ?
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select ats1_0.device,ats1_0.all_time_stations from all_time_scores ats1_0 where ats1_0.all_time_stations>0 and not exists(select 1 from ranking_exclusions re1_0 where re1_0.device=ats1_0.device) and ats1_0.all_time_stations>=? and exists(select 1 from monthly_scores ms1_0 where ms1_0.device=ats1_0.device and ms1_0.visible=true) and 1=1 order by ats1_0.all_time_stations desc,ats1_0.device limit ?
select d1_0.id,d1_0.nickname,d1_0.mark,d1_0.moderation_hidden from devices d1_0 where d1_0.id in (?)
select ats1_0.all_time_stations,exists(select 1 from monthly_scores ms1_0 where ms1_0.device=ats1_0.device and ms1_0.visible=true) from all_time_scores ats1_0 where ats1_0.all_time_stations>0 and ats1_0.device=?
select count(*),count(case when ats1_0.all_time_stations>? then 1 end) from all_time_scores ats1_0 where ats1_0.all_time_stations>0 and not exists(select 1 from ranking_exclusions re1_0 where re1_0.device=ats1_0.device)
select re1_0.device from ranking_exclusions re1_0 where re1_0.device=?
