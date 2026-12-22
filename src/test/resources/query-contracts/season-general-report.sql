select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id,d1_0.mark from devices d1_0 where d1_0.mark in (?,?) order by d1_0.mark for share of d1_0
select ms1_0.distance from monthly_scores ms1_0 where ms1_0.season_month=? and ms1_0.distance>0 and not exists(select 1 from ranking_exclusions re1_0 where re1_0.device=ms1_0.device) order by ms1_0.distance desc,ms1_0.device limit ?
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select ms1_0.device,ms1_0.distance from monthly_scores ms1_0 where ms1_0.season_month=? and ms1_0.distance>0 and not exists(select 1 from ranking_exclusions re1_0 where re1_0.device=ms1_0.device) and ms1_0.distance>=? and ms1_0.visible and 1=1 order by ms1_0.distance desc,ms1_0.device limit ?
insert into ranking_reports(reporter,subject,season_month,category,score,reported_at) values (?,?,?,?,?,?) as excluded(reporter,subject,season_month,category,score,reported_at) on duplicate key update reporter=excluded.reporter
