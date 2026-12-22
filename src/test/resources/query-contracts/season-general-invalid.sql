select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id,d1_0.mark from devices d1_0 where d1_0.mark in (?,?) order by d1_0.mark for share of d1_0
select ms1_0.stations from monthly_scores ms1_0 where ms1_0.season_month=? and ms1_0.stations>0 and not exists(select 1 from ranking_exclusions re1_0 where re1_0.device=ms1_0.device) order by ms1_0.stations desc,ms1_0.device limit ?
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select ms1_0.device,ms1_0.stations from monthly_scores ms1_0 where ms1_0.season_month=? and ms1_0.stations>0 and not exists(select 1 from ranking_exclusions re1_0 where re1_0.device=ms1_0.device) and ms1_0.stations>=? and ms1_0.visible and ms1_0.device not in (?) order by ms1_0.stations desc,ms1_0.device limit ?
select rr1_0.id from ranking_reports rr1_0 where rr1_0.reporter=? and rr1_0.subject=? and rr1_0.season_month=? and rr1_0.category=?
