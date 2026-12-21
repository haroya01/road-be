select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select dr1_0.device from device_records dr1_0 where dr1_0.device=? for update of dr1_0
