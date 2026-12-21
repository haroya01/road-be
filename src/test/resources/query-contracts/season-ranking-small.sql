select d1_0.id,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select ms1_0.completed_count,count(*) from monthly_scores ms1_0 where ms1_0.season_month=? and ms1_0.visible=true and ms1_0.completed_count>0 and not exists(select 1 from ranking_exclusions re1_0 where re1_0.device=ms1_0.device) group by ms1_0.completed_count
