select sr1_0.operator_id,sr1_0.timetables_fetched_at from odpt_station_imports sr1_0 where sr1_0.timetables_fetched_at is not null and (sr1_0.challenge=false or ?=true)
