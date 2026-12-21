select d1_0.id,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select ms1_0.completed_count,count(*) from monthly_scores ms1_0 where ms1_0.season_month=? and ms1_0.visible=true and ms1_0.completed_count>0 and not exists(select 1 from ranking_exclusions re1_0 where re1_0.device=ms1_0.device) group by ms1_0.completed_count
select dr1_0.updated_at from device_records dr1_0 where dr1_0.device=?
select re1_0.device from ranking_exclusions re1_0 where re1_0.device=?
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select ms1_0.device,ms1_0.completed_count from monthly_scores ms1_0 where ms1_0.season_month=? and ms1_0.visible=true and ms1_0.completed_count>0 and not exists(select 1 from ranking_exclusions re1_0 where re1_0.device=ms1_0.device) and ms1_0.device not in (?,?,?) order by ms1_0.completed_count desc,ms1_0.device limit ?
select ms1_0.device,ms1_0.completed_count from monthly_scores ms1_0 where ms1_0.device=? and ms1_0.season_month=? and ms1_0.visible=true and ms1_0.completed_count>0
select ms1_0.device,ms1_0.completed_count from monthly_scores ms1_0 where ms1_0.season_month=? and ms1_0.visible=true and ms1_0.completed_count>0 and not exists(select 1 from ranking_exclusions re1_0 where re1_0.device=ms1_0.device) and ms1_0.device not in (?,?,?) and (ms1_0.completed_count>? or (ms1_0.completed_count=? and ms1_0.device<?)) order by ms1_0.completed_count,ms1_0.device desc limit ?
select ms1_0.device,ms1_0.completed_count from monthly_scores ms1_0 where ms1_0.season_month=? and ms1_0.visible=true and ms1_0.completed_count>0 and not exists(select 1 from ranking_exclusions re1_0 where re1_0.device=ms1_0.device) and ms1_0.device not in (?,?,?) and (ms1_0.completed_count<? or (ms1_0.completed_count=? and ms1_0.device>?)) order by ms1_0.completed_count desc,ms1_0.device limit ?
select d1_0.id,d1_0.nickname,d1_0.mark,d1_0.moderation_hidden from devices d1_0 where d1_0.id in (?,?,?,?,?,?,?,?)
