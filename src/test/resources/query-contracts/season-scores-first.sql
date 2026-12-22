select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select dr1_0.device from device_records dr1_0 where dr1_0.device=? for update of dr1_0
select sc1_0.season_month,sc1_0.category,sc1_0.display_order from season_categories sc1_0 where sc1_0.season_month between ? and ? order by sc1_0.season_month desc,sc1_0.display_order
select mq1_0.id,mq1_0.amount,mq1_0.display_order,mq1_0.kind,mq1_0.note,mq1_0.season_month,mq1_0.target,mq1_0.title from quests mq1_0 where mq1_0.season_month between ? and ? order by mq1_0.season_month desc,mq1_0.display_order
select ms1_0.device,ms1_0.season_month,ms1_0.completed_count,ms1_0.day_distance,ms1_0.day_lines,ms1_0.distance,ms1_0.prefectures,ms1_0.stations,ms1_0.visible from monthly_scores ms1_0 where (ms1_0.device,ms1_0.season_month) in ((?,?))
select ats1_0.device,ats1_0.all_time_stations from all_time_scores ats1_0 where ats1_0.device=?
insert into monthly_scores (completed_count,day_distance,day_lines,distance,prefectures,stations,visible,device,season_month) values (?,?,?,?,?,?,?,?,?)
insert into all_time_scores (all_time_stations,device) values (?,?)
delete qc1_0 from quest_completions qc1_0 where qc1_0.device=? and qc1_0.season_month=?
insert into quest_completions (device,season_month,quest_id) values (?,?,?)
insert into quest_completions (device,season_month,quest_id) values (?,?,?)
insert into quest_completions (device,season_month,quest_id) values (?,?,?)
