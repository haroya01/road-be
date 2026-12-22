delete ot1_0 from observed_tickets ot1_0 where ot1_0.ticket_hash=? and ot1_0.expires_on>?
insert into observed_runs(line,from_station,to_station,from_stop,to_stop,day_kind,band,grade,basis,seconds,seen) values (?,?,?,?,?,?,?,?,?,?,1) as excluded(line,from_station,to_station,from_stop,to_stop,day_kind,band,grade,basis,seconds,seen) on duplicate key update seen=(observed_runs.seen+1)
