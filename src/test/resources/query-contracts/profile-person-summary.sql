select d1_0.id,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id,d1_0.nickname,d1_0.mark,d1_0.moderation_hidden from devices d1_0 where d1_0.mark=?
select b1_0.blocked from blocks b1_0 where b1_0.blocker=? and b1_0.blocked=?
select dr1_0.ridden,dr1_0.visited,dr1_0.journeys,dr1_0.updated_at from device_records dr1_0 where dr1_0.device=?
select qc1_0.season_month,qc1_0.quest_id,mq1_0.title from quest_completions qc1_0 join quests mq1_0 on mq1_0.id=qc1_0.quest_id and mq1_0.season_month=qc1_0.season_month join monthly_scores ms1_0 on ms1_0.device=qc1_0.device and ms1_0.season_month=qc1_0.season_month where qc1_0.device=? and qc1_0.season_month<? and ms1_0.visible=true and not exists(select 1 from ranking_exclusions re1_0 where re1_0.device=qc1_0.device) order by qc1_0.season_month desc,mq1_0.display_order
select we1_0.device,we1_0.event_id,we1_0.version,we1_0.featured,we1_0.participating,we1_0.stations,we1_0.winter_public from winter_entries we1_0 where (we1_0.device,we1_0.event_id,we1_0.version) in ((?,?,?))
select count(*),count(case when we1_0.stations>? then 1 end) from winter_entries we1_0 where we1_0.event_id=? and we1_0.version=? and we1_0.participating=true
select count(s1_0.id) from sightings s1_0 where s1_0.device_id=?
