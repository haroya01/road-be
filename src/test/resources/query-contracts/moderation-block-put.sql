select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id,d1_0.mark from devices d1_0 where d1_0.mark in (?,?) order by d1_0.mark for share of d1_0
select b1_0.blocked from blocks b1_0 where b1_0.blocker=? and b1_0.blocked=?
insert into blocks (created_at,blocker,blocked) values (?,?,?)
