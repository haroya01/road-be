select ok1_0.id,ok1_0.signs_from,ok1_0.public_key from observed_keys ok1_0 where ok1_0.id=? and ok1_0.signs_from>=?
insert into observed_spent(key_id,message_hash) values (?,?)
insert into observed_times(line,station,day_kind,toward,service_day,minute,grade,basis,seen) values (?,?,?,?,?,?,?,?,1) as excluded(line,station,day_kind,toward,service_day,minute,grade,basis,seen) on duplicate key update seen=(observed_times.seen+1)
