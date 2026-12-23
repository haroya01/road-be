select sr1_0.operator_id,sr1_0.timetables_fetched_at from odpt_station_imports sr1_0 where sr1_0.timetables_fetched_at is not null and (sr1_0.challenge=false or ?=true)
select sd1_0.station_id,sd1_0.payload from odpt_station_info sd1_0 where sd1_0.code like ? escape '' and sd1_0.service_day in (?,?) order by sd1_0.code
select sd1_0.station_id,sd1_0.payload from odpt_station_info sd1_0 where sd1_0.code like ? escape '' and sd1_0.service_day in (?,?) order by sd1_0.code
select sd1_0.station_id,sd1_0.payload from odpt_station_info sd1_0 where sd1_0.code like ? escape '' and sd1_0.service_day in (?,?) order by sd1_0.code
