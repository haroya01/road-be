delete ot1_0 from observed_tickets ot1_0 where ot1_0.ticket_hash=? and ot1_0.expires_on>?
insert into observed_times(line,station,day_kind,toward,service_day,minute,grade,basis,seen) values (?,?,?,?,?,?,?,?,1) as excluded(line,station,day_kind,toward,service_day,minute,grade,basis,seen) on duplicate key update seen=(observed_times.seen+1)
