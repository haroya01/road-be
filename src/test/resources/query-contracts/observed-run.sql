select ok1_0.id,ok1_0.signs_from,ok1_0.public_key from observed_keys ok1_0 where ok1_0.id=? and ok1_0.signs_from>=?
insert into observed_spent(key_id,message_hash) values (?,?)
insert into observed_runs(line,from_station,to_station,from_stop,to_stop,day_kind,band,grade,basis,seconds,seen) values (?,?,?,?,?,?,?,?,?,?,1) as excluded(line,from_station,to_station,from_stop,to_stop,day_kind,band,grade,basis,seconds,seen) on duplicate key update seen=(observed_runs.seen+1)
