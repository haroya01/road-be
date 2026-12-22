select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select dr1_0.revision from device_records dr1_0 where dr1_0.device=?
update device_records dr1_0 set ridden=cast(? as json),visited=cast(? as json),journeys=cast(? as json),updated_at=?,revision=(dr1_0.revision+1) where dr1_0.device=? and dr1_0.revision=? and dr1_0.updated_at<=?
